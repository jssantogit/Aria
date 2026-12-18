package com.music.aria.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.music.aria.data.catalog.AmsSmartPlaylistCatalog
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderReadLease
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.stats.RatingsBackupFormat
import com.music.aria.data.stats.SymfoniumCatalogRatingEvidence.PlaylistHint
import com.music.aria.ui.AppleMusicWebNativeCatalogSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_ARCHIVE_BYTES = 32 * 1024 * 1024

private suspend fun readAmsSongArchiveHints(context: Context, file: Uri): List<PlaylistHint> =
    withContext(Dispatchers.IO) {
        val stream = context.contentResolver.openInputStream(file) ?: error("Archive unavailable")
        val text = stream.use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            while (true) {
                ensureActive()
                val count = input.read(chunk)
                if (count == -1) break
                require(buffer.size() + count <= MAX_ARCHIVE_BYTES)
                buffer.write(chunk, 0, count)
            }
            buffer.toByteArray().decodeToString()
        }
        RatingsBackupFormat.symfoniumPlaylistHints(text)
    }

/** Only this explicit UI may read a backup for release search. No persistent
 * URI/grant/job, no store writes to ratings, no scan when opening a playlist. */
@Composable
internal fun AmsSmartPlaylistArchiveControls() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val session = remember(context) { AppleMusicWebNativeCatalogSession(context) }
    var hints by remember { mutableStateOf<List<PlaylistHint>>(emptyList()) }
    var confirmed by remember { mutableStateOf(false) }
    var askConsent by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(0) }
    var admitted by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }

    val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
        if (file == null || busy) return@rememberLauncherForActivityResult
        busy = true
        confirmed = false
        hints = emptyList()
        offset = 0
        admitted = 0
        message = null
        work = scope.launch {
            try {
                hints = readAmsSongArchiveHints(context, file)
                if (hints.isEmpty()) message = "Nenhum lançamento com evidência suficiente neste arquivo."
                else askConsent = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Não foi possível ler esse backup do Symfonium."
            } finally {
                busy = false
            }
        }
    }
    fun runBatch() {
        if (!confirmed || busy || offset >= hints.size) return
        val owner = ProviderRuntime.gateOrNull()
        val lease = ProviderReadLease.acquire(owner, listOf(
            ProviderCapability.CATALOG_SEARCH to BuiltInProviderKeys.APPLE_MUSIC_WEB,
            ProviderCapability.EDITORIAL_DISCOGRAPHY to BuiltInProviderKeys.APPLE_MUSIC_WEB,
        ))
        if (lease == null) {
            message = amsSmartPlaylistUnavailableText(AmsSmartPlaylistUnavailable.SOURCE)
            return
        }
        busy = true
        message = null
        work = scope.launch {
            fun current() = lease.isCurrent() && ProviderRuntime.gateOrNull() === owner
            try {
                // The child subscription may be cancelled by a revoked lease.
                // Neither cancellation nor transient error advances the offset.
                val result = coroutineScope {
                    val proven = mutableListOf<com.music.aria.data.catalog.provider.applemusicweb.AppleMusicWebAlbum>()
                    val checked = hydrateAmsPlaylistArchiveBatch(
                        hints, offset, AMS_SMART_PLAYLIST_STOREFRONT, confirmedReleaseSearch = true,
                        current = ::current, onRevoked = lease::cancelJobOnRevoke,
                        search = { term, limit -> session.smartPlaylistHintSearch(AMS_SMART_PLAYLIST_STOREFRONT, term, limit) },
                        album = { id -> session.smartPlaylistHintAlbum(AMS_SMART_PLAYLIST_STOREFRONT, id) },
                        remember = { album ->
                            AmsSmartPlaylistCatalog.get(context).remember(album, ::current)
                            proven += album
                        },
                    )
                    if (proven.isNotEmpty() && current()) promoteAmsPreparedRatings(context, proven, ::current)
                    checked
                }
                currentCoroutineContext().ensureActive()
                if (current() && result.routeCurrent) {
                    offset += result.examined
                    admitted += result.admitted
                } else message = "A consulta ao catálogo foi interrompida."
            } catch (cancelled: CancellationException) {
                if (!current()) message = "A consulta ao catálogo foi interrompida."
                throw cancelled
            } catch (_: Exception) {
                message = "Não foi possível verificar este lote; tente novamente."
            } finally {
                busy = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(AMS_SMART_PLAYLIST_COVERAGE + " Limite: 1.000 resultados.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (offset > 0) Text(
            "Lançamentos consultados: $offset de ${hints.size}. Confirmados nesta sessão: $admitted.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (message != null) Text(message.orEmpty(), style = MaterialTheme.typography.bodySmall)
        if (busy) {
            TextButton(onClick = { work?.cancel() }) { Text("Cancelar verificação") }
        } else {
            if (confirmed && offset < hints.size) {
                val next = minOf(AMS_ARCHIVE_RELEASE_BATCH, hints.size - offset)
                TextButton(onClick = ::runBatch) { Text("Consultar próximos lançamentos ($next)") }
            }
            TextButton(onClick = { select.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                Text("Identificar lançamentos de um backup Symfonium")
            }
        }
    }
    if (askConsent) AlertDialog(
        onDismissRequest = { askConsent = false; hints = emptyList() },
        title = { Text("Consultar o Apple Music?") },
        text = { Text("Para identificar as faixas, o Aria envia apenas os nomes do artista e do lançamento ao Apple Music, em lotes de até 4. O arquivo, os caminhos, os títulos das faixas e as notas não são enviados. Nenhuma avaliação é reimportada.") },
        confirmButton = {
            TextButton(onClick = { askConsent = false; confirmed = true; runBatch() }) {
                Text("Consultar primeiro lote")
            }
        },
        dismissButton = {
            TextButton(onClick = { askConsent = false; hints = emptyList() }) { Text("Cancelar") }
        },
    )
}
