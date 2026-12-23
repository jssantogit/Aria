package com.music.aria.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylist
import com.music.aria.data.catalog.metadata.ListenBrainzPublicPlaylistClient
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraph
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogGraphResult
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Typed online identity, not a fake Song/videoId or provider audio asset. */
internal data class CatalogSearchPlaylistTarget(
    val kind: CanonicalSearchKind?,
    val id: String,
    val title: String,
    val artist: String,
)

internal fun planCatalogMetadataCollectionMembers(
    existing: List<String>,
    labels: List<CatalogMetadataRecordingLabel>,
): List<String>? {
    if (labels.isEmpty() || labels.size > 500 ||
        labels.any { !validCatalogMetadataRecordingLabel(it) }) return null
    var result = existing
    for (label in labels.distinctBy(CatalogMetadataRecordingLabel::recordingId)) {
        result = planMetadataOnlyPlaylistMembers(result, label.recordingId) ?: return null
    }
    return result
}

private sealed interface MetadataCollectionLoad {
    data object Loading : MetadataCollectionLoad
    data class Ready(
        val labels: List<CatalogMetadataRecordingLabel>,
        val skipped: Int = 0,
    ) : MetadataCollectionLoad
    data class Error(val message: String) : MetadataCollectionLoad
}

/**
 * One native picker for recording, edition and public-playlist search results.
 * Albums load an exact MusicBrainz edition. ReleaseGroups with multiple
 * editions require an explicit choice, never a guessed "representative".
 * A ListenBrainz list imports only entries carrying genuine Recording MBIDs.
 */
@Composable
internal fun CanonicalSearchMetadataPlaylistPicker(target: CatalogSearchPlaylistTarget,onDismiss: () -> Unit) =
    CanonicalSearchMetadataPlaylistPicker(target,onDismiss,null)

@Composable
internal fun CanonicalSearchMetadataPlaylistPicker(
    target: CatalogSearchPlaylistTarget,
    onDismiss: () -> Unit,
    loadSourceLabels: (suspend () -> List<CatalogMetadataRecordingLabel>?)?,
    isCurrent: () -> Boolean = { true },
) = CanonicalMetadataPlaylistPicker(target, onDismiss, loadSourceLabels, isCurrent)

/** Shared metadata-only destination picker and persistence pipeline. */
@Composable
internal fun CanonicalMetadataPlaylistPicker(
    target: CatalogSearchPlaylistTarget,
    onDismiss: () -> Unit,
    loadSourceLabels: (suspend () -> List<CatalogMetadataRecordingLabel>?)? = null,
    isCurrent: () -> Boolean = { true },
) {
    val latestCurrent by rememberUpdatedState(isCurrent)
    val app = LocalContext.current.applicationContext
    val repository = rememberCanonicalPlaylistRepository(app)
    val labelRepository = remember(app) { CatalogMetadataRecordingLabelRepository.get(app) }
    val graph = remember { MusicBrainzCatalogGraph() }
    val publicClient = remember { ListenBrainzPublicPlaylistClient() }
    val scope = rememberCoroutineScope()
    val playlists by rememberCanonicalSavedPlaylists(repository)
    val editions by produceState<List<MusicBrainzReleaseHit>?>(
        initialValue = null, key1 = target,
    ) {
        if (target.kind != CanonicalSearchKind.RELEASE_GROUP) return@produceState
        value = try {
            withContext(Dispatchers.IO) {
                (graph.browseGroupReleases(target.id, limit = 50) as?
                    MusicBrainzCatalogGraphResult.Success)?.value?.items
                    ?.filter { it.musicBrainzId.isNotBlank() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { null }
    }
    var chosenEdition by remember(target) { mutableStateOf<String?>(null) }
    val editionId = when (target.kind) {
        CanonicalSearchKind.RELEASE_GROUP -> chosenEdition
            ?: editions?.singleOrNull()?.musicBrainzId
        CanonicalSearchKind.RELEASE -> target.id
        else -> null
    }
    val resolved by produceState<MetadataCollectionLoad>(
        initialValue = MetadataCollectionLoad.Loading,
        key1 = target, key2 = editionId,
    ) {
        value = try {
            if (loadSourceLabels != null) {
                val labels = if (latestCurrent()) loadSourceLabels() else null
                if (!latestCurrent() || labels.isNullOrEmpty() || labels.size > 500 || labels.any { !validCatalogMetadataRecordingLabel(it) })
                    MetadataCollectionLoad.Error("A lista desta coleção ainda não foi verificada integralmente.")
                else MetadataCollectionLoad.Ready(labels)
            } else when (target.kind) {
                CanonicalSearchKind.RECORDING -> {
                    val row = CatalogMetadataRecordingLabel(
                        target.id, target.title.trim(), target.artist.trim(),
                    )
                    if (validCatalogMetadataRecordingLabel(row))
                        MetadataCollectionLoad.Ready(listOf(row))
                    else MetadataCollectionLoad.Error("Esta gravação não possui identidade e créditos completos.")
                }
                CanonicalSearchKind.RELEASE, CanonicalSearchKind.RELEASE_GROUP -> {
                    if (editionId == null) MetadataCollectionLoad.Loading
                    else withContext(Dispatchers.IO) {
                        when (val result = graph.lookupRelease(editionId)) {
                            is MusicBrainzCatalogGraphResult.Failure ->
                                MetadataCollectionLoad.Error("Não foi possível consultar esta edição.")
                            is MusicBrainzCatalogGraphResult.Success -> {
                                val details = result.value
                                val proof = details.completeness
                                if (!proof.countsExplicitAndExact || !proof.offsetsValid ||
                                    !proof.positionsExplicitUnique || details.tracks.isEmpty() ||
                                    details.tracks.size > 500
                                ) MetadataCollectionLoad.Error(
                                    "A lista desta edição ainda não foi verificada integralmente.",
                                )
                                else {
                                    val labels = details.tracks.map { track ->
                                        CatalogMetadataRecordingLabel(
                                            track.recordingMbid, track.title.trim(),
                                            (track.artistDisplay ?: details.artistDisplay).orEmpty().trim(),
                                        )
                                    }
                                    if (labels.any { !validCatalogMetadataRecordingLabel(it) })
                                        MetadataCollectionLoad.Error(
                                            "Esta edição tem gravações sem identificação suficiente.",
                                        )
                                    else MetadataCollectionLoad.Ready(labels)
                                }
                            }
                        }
                    }
                }
                null -> withContext(Dispatchers.IO) {
                    val selected = ListenBrainzPublicPlaylist(
                        target.id, target.title, target.artist, null,
                    )
                    val response = publicClient.detail(selected)
                        ?: return@withContext MetadataCollectionLoad.Error(
                            "Não foi possível consultar as faixas da playlist pública.",
                        )
                    val verified = response.tracks.mapNotNull { item ->
                        val id = item.recordingMbid ?: return@mapNotNull null
                        CatalogMetadataRecordingLabel(id, item.title.trim(), item.artist.trim())
                            .takeIf(::validCatalogMetadataRecordingLabel)
                    }
                    if (verified.isEmpty() || verified.size > 500)
                        MetadataCollectionLoad.Error(
                            "Nenhuma lista completa de gravações identificadas está disponível.",
                        )
                    else MetadataCollectionLoad.Ready(
                        verified, response.tracks.size - verified.size,
                    )
                }
                CanonicalSearchKind.ARTIST -> MetadataCollectionLoad.Error(
                    "Selecione um álbum ou uma faixa para adicionar à playlist.",
                )
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) {
              MetadataCollectionLoad.Error("Não foi possível consultar esta coleção.")
          }
    }
    var creatingLabels by remember(target) {
        mutableStateOf<List<CatalogMetadataRecordingLabel>?>(null)
    }
    var searching by remember(target, editionId) { mutableStateOf("") }
    var selectedId by remember(target, editionId) { mutableStateOf<String?>(null) }
    var saving by remember(target) { mutableStateOf(false) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    val pendingCreation = creatingLabels
    if (pendingCreation != null) {
        CanonicalMetadataNewPlaylistEditor(
            labels = pendingCreation,
            onDismiss = { creatingLabels = null },
            onSaved = onDismiss,
            isCurrent = { latestCurrent() },
        )
        return
    }
    PlaylistWizardSheetChrome(
        title = "Adicionar à playlist",
        onClose = onDismiss,
        canClose = !saving,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (target.kind == CanonicalSearchKind.RECORDING && target.artist.isNotBlank())
                    "${target.title} · ${target.artist}" else target.title,
                style = MaterialTheme.typography.titleMedium,
            )
            val loadedEditions = editions
            if (target.kind == CanonicalSearchKind.RELEASE_GROUP &&
                chosenEdition == null && loadedEditions != null && loadedEditions.size > 1) {
                Text("Escolha a edição cujas faixas deseja adicionar.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                    items(loadedEditions, key = { it.musicBrainzId }) { edition ->
                        SettingsRow(
                            title = edition.title,
                            subtitle = listOfNotNull(edition.country, edition.releaseDate)
                                .joinToString(" · ").ifBlank { "Edição MusicBrainz" },
                            onClick = { chosenEdition = edition.musicBrainzId },
                        )
                    }
                }
            } else if (target.kind == CanonicalSearchKind.RELEASE_GROUP &&
                loadedEditions != null && loadedEditions.isEmpty()) {
                Text("Nenhuma edição verificada encontrada para este álbum.")
            } else when (val state = resolved) {
                MetadataCollectionLoad.Loading -> NativeLoadingSpinner()
                is MetadataCollectionLoad.Error -> Text(state.message,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                is MetadataCollectionLoad.Ready -> {
                    Text(
                        "${state.labels.size} gravações identificadas · " +
                            "sem garantia de áudio disponível",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (state.skipped > 0) Text(
                        "${state.skipped} faixas sem Recording MBID não serão importadas.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CanonicalPlaylistDestinationRows(
                        playlists = playlists,
                        search = searching,
                        onSearch = { searching = it },
                        selectedId = selectedId,
                        onSelect = { selectedId = it; error = null },
                        onCreate = { if (latestCurrent()) creatingLabels = state.labels },
                        busy = saving,
                    )
                    PlaylistWizardPrimaryAction(
                        label = if (saving) "Salvando…" else "Adicionar",
                        enabled = !saving && canonicalPlaylistDestinationAvailable(playlists, selectedId),
                        onClick = {
                            val destination = selectedId
                            if (!saving && destination != null &&
                                canonicalPlaylistDestinationAvailable(playlists, destination) && latestCurrent()
                            ) {
                                saving = true
                                error = null
                                scope.launch {
                                    try {
                                        val added = withContext(Dispatchers.IO) {
                                            check(latestCurrent())
                                            val actual = repository.list()
                                                .firstOrNull { it.id == destination }
                                                ?: kotlin.error("Playlist removida")
                                            val planned = planCatalogMetadataCollectionMembers(
                                                actual.recordingIds, state.labels,
                                            ) ?: kotlin.error("Identidade inválida")
                                            val changed = planned.size - actual.recordingIds.size
                                            // Persist display-only labels FIRST. The
                                            // user's playlist must never gain an MBID
                                            // that would later appear as an anonymous
                                            // playable Song if this write fails.
                                            if (!labelRepository.rememberLabels(state.labels))
                                                kotlin.error("Falha ao guardar rótulos")
                                            check(latestCurrent())
                                            if (changed > 0)
                                                repository.save(actual.copy(recordingIds = planned))
                                            changed
                                        }
                                        Toast.makeText(app, when {
                                            added == 1 -> "Faixa adicionada à playlist"
                                            added > 1 -> "$added faixas adicionadas à playlist"
                                            state.labels.size == 1 -> "A faixa já consta nesta playlist"
                                            else -> "Estas faixas já estão na playlist"
                                        },
                                            Toast.LENGTH_SHORT).show()
                                        onDismiss()
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                      catch (_: Exception) {
                                          error = "Não foi possível adicionar as faixas."
                                      } finally { saving = false }
                                }
                            }
                        },
                    )
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
