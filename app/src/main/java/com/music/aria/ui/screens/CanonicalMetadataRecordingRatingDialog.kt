package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.produceState
import androidx.room.withTransaction
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.ui.components.NativeAlertHost
import com.music.aria.ui.components.NativeStatusAlert
import com.music.aria.playback.AmsPreviewRoute
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.listening.RecordingRatingDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Policy callbacks can inspect the application-thread MediaController.
 * Keep persistence on IO, but evaluate every admission on its owner thread. */
internal suspend fun writeMetadataRatingAfterAdmission(
    isCurrent: () -> Boolean,
    persistLabel: () -> Boolean,
    writeRating: suspend () -> Unit,
    admissionDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
): Boolean = withContext(Dispatchers.IO) {
    if (!withContext(admissionDispatcher) { isCurrent() }) return@withContext false
    if (!persistLabel()) return@withContext false
    if (!withContext(admissionDispatcher) { isCurrent() }) return@withContext false
    writeRating()
    true
}

/** One native first-party recording rating editor for trusted MusicBrainz
 * metadata, including recordings without an audio asset. No play capability
 * follows from recording a preference. */
@Composable
internal fun CanonicalMetadataRecordingRatingDialog(recordingId: String, onDismiss: () -> Unit) =
    CanonicalMetadataRecordingRatingDialog(recordingId,onDismiss,null)

@Composable
internal fun CanonicalMetadataRecordingRatingDialog(
    recordingId: String,
    onDismiss: () -> Unit,
    sourceLabel: CatalogMetadataRecordingLabel?,
    isCurrent: () -> Boolean = { true },
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    artworkUrl: String? = null,
    hazeState: dev.chrisbanes.haze.HazeState? = null,
    verifyAmsAssociation: (suspend () -> AmsRecordingEditProof?)? = null,
) {
    val latestCurrent by rememberUpdatedState(isCurrent)
    if (!isLocalMetadataRecordingId(recordingId) ||
        (com.music.aria.ui.amsSongStorefront(recordingId) != null &&
            (sourceLabel == null || sourceLabel.recordingId != recordingId || !validCatalogMetadataRecordingLabel(sourceLabel)))) return
    val context = LocalContext.current.applicationContext
    val listening = remember(context) { ListeningEventDatabase.get(context) }
    val dao = remember(listening) { listening.recordingRatingDao() }
    val current by remember(dao, recordingId) { dao.observeCurrent(recordingId) }
        .collectAsState(initial = null)
    var saving by remember(recordingId) { mutableStateOf(false) }
    var denied by remember(recordingId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    CanonicalRecordingFeedbackPanel(
        rating = current?.ratingValue,
        title = "Avaliar faixa",
        anchorBounds = anchorBounds,
        artworkUrl = artworkUrl,
        hazeState = hazeState,
        saving = saving,
        denied = denied,
        onDismiss = { if (!saving) onDismiss() },
        onSave = { value ->
            if (!saving && latestCurrent()) {
                saving = true
                denied = false
                scope.launch {
                    val ok = try {
                        if (!isLocalMetadataRecordingId(recordingId) ||
                            (value != 0.0 && !isValidCanonicalEntityRating(value))) false
                        else writeMetadataRatingAfterAdmission(
                            isCurrent = { latestCurrent() },
                            persistLabel = {
                                value == 0.0 || sourceLabel == null ||
                                    CatalogMetadataRecordingLabelRepository.get(context).rememberLabel(sourceLabel)
                            },
                            writeRating = {
                                val now = System.currentTimeMillis()
                                suspend fun writeDecision() {
                                    if (value == 0.0) dao.clearRating(recordingId, now)
                                    else dao.setRating(recordingId, value, now)
                                }
                                if (verifyAmsAssociation == null) writeDecision()
                                else {
                                    // Catalog resolution is outside the Listening lock.
                                    val proof = checkNotNull(verifyAmsAssociation())
                                    listening.withTransaction {
                                        // Only this small owner check belongs in the same
                                        // transaction as the mutation; no Catalog lock here.
                                        check(proof.currentOwner(dao) == recordingId)
                                        check(withContext(Dispatchers.Main.immediate) { latestCurrent() })
                                        writeDecision()
                                    }
                                }
                                if (value != 0.0) {
                                    try {
                                        retainMetadataForRatedAmsSong(context, recordingId)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        // The native rating already committed; optional cached
                                        // metadata cannot turn this explicit write into a failure.
                                    }
                                }
                            },
                        )
                    } catch (cancelled: CancellationException) { throw cancelled }
                      catch (failure: Exception) {
                          android.util.Log.w("MetadataRating", "write failed: " + failure.javaClass.simpleName)
                          false
                      }
                    saving = false
                    if (ok) onDismiss() else denied = true
                }
            }
        },
    )
}


/** The scoped editor may become canonical only for an independently verified
 * association with an existing native decision. Never route on normalized text. */
internal fun amsRecordingRatingEditOwner(
    scopeId: String, verifiedCanonicalId: String?, explicitIds: Set<String>,
): String? {
    if (AmsPreviewRoute.fromScopedId(scopeId) == null) return null
    val owner = verifiedCanonicalId?.takeIf { it in explicitIds } ?: scopeId
    return owner.takeIf(::isLocalMetadataRecordingId)
}

internal data class AmsRecordingEditProof(val scopeId: String, val verifiedCanonicalId: String?) {
    suspend fun currentOwner(dao: RecordingRatingDao): String? {
        val explicit = verifiedCanonicalId?.let { dao.explicitRatingIdsFor(listOf(it)).toSet() }.orEmpty()
        return amsRecordingRatingEditOwner(scopeId, verifiedCanonicalId, explicit)
    }
}

private suspend fun verifyAmsRecordingRatingAssociation(
    context: android.content.Context,
    label: CatalogMetadataRecordingLabel,
    reference: CatalogLibraryTrackReference,
): AmsRecordingEditProof? = withContext(Dispatchers.IO) {
    if (reference.providerKey != "apple_music_web" || reference.externalId != label.recordingId ||
        !validCatalogMetadataRecordingLabel(label)) return@withContext null
    val catalog = CanonicalCatalogDatabase.get(context)
    val proof = CatalogLibraryLocalIdentityRepository(catalog).resolveAmsRatingEvidence(listOf(reference)).single()
    AmsRecordingEditProof(label.recordingId, proof.recordingId)
}

/** Uses the existing metadata action and native storage, with the exact
 * admitted route checked at save. Verification never grants playback access. */
@Composable
internal fun AmsCatalogRecordingRatingDialog(
    label: CatalogMetadataRecordingLabel,
    reference: CatalogLibraryTrackReference,
    onDismiss: () -> Unit,
    isCurrent: () -> Boolean,
    anchorBounds: androidx.compose.ui.unit.IntRect? = null,
    artworkUrl: String? = null,
    hazeState: dev.chrisbanes.haze.HazeState? = null,
) {
    val context = LocalContext.current.applicationContext
    val target by produceState<Result<String?>?>(null, label, reference) {
        value = try {
            val proof = verifyAmsRecordingRatingAssociation(context, label, reference)
            val owner = proof?.currentOwner(ListeningEventDatabase.get(context).recordingRatingDao())
            Result.success(owner)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    val owner = target?.getOrNull()
    if (owner == null) {
        NativeAlertHost(onDismiss = onDismiss) {
            NativeStatusAlert(
                hazeState = hazeState, title = "Avaliar faixa",
                description = "Não foi possível confirmar onde esta avaliação deve ser editada.",
                loading = target == null, dismissLabel = "Fechar", onDismiss = onDismiss,
            )
        }
    } else CanonicalMetadataRecordingRatingDialog(
        recordingId = owner,
        onDismiss = onDismiss,
        sourceLabel = label.takeIf { it.recordingId == owner },
        isCurrent = isCurrent,
        anchorBounds = anchorBounds,
        artworkUrl = artworkUrl,
        hazeState = hazeState,
        verifyAmsAssociation = { verifyAmsRecordingRatingAssociation(context, label, reference) },
    )
}
