package com.music.aria.diagnostics

import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.CircularProgressIndicator
import kotlinx.coroutines.CancellationException
import java.io.File
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.settings.ThemeMode
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.components.PAGE_GUTTER
import com.music.aria.ui.screens.SettingsGroupSurface
import com.music.aria.ui.screens.SettingsRow
import com.music.aria.ui.screens.PlaylistWizardPrimaryAction
import com.music.aria.ui.screens.PlaylistWizardSecondaryAction
import com.music.aria.ui.components.ArtworkPageBackButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/** Native Diagnostics page, shared by the in-app Settings route and dev Activity. */
@Composable
internal fun DiagnosticsPanel(
    onBack: () -> Unit,
    embedded: Boolean = false,
) {
    var status by remember { mutableStateOf(Diagnostics.captureStatus()) }
    var mode by remember { mutableStateOf(Diagnostics.diagnosticMode()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var exportPhase by remember { mutableStateOf<String?>(null) }
    var pendingDocumentPath by rememberSaveable { mutableStateOf<String?>(null) }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val path = pendingDocumentPath
        pendingDocumentPath = null
        if (uri == null || path == null) {
            busy = false
            exportPhase = null
            message = "Salvamento cancelado. As Logs foram preservadas."
        } else {
            busy = true
            exportPhase = "Salvando ZIP…"
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { DiagnosticsShare.copyToDocument(context.applicationContext, File(path), uri) }
                    message = "ZIP salvo: " + File(path).name
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = "Não foi possível salvar o ZIP. As Logs foram preservadas." }
                finally { busy = false; exportPhase = null }
            }
        }
    }

    fun export(save: Boolean) {
        if (busy || pendingDocumentPath != null) return
        busy = true
        message = null
        exportPhase = "Preparando relatório ZIP…"
        scope.launch {
            try {
                val report = withContext(Dispatchers.IO) { Diagnostics.createExport() }
                if (!save) {
                    exportPhase = "Abrindo compartilhamento…"
                    context.startActivity(Intent.createChooser(DiagnosticsShare.createIntent(context, report), "Compartilhar Logs do Aria"))
                    message = "Relatório preparado. Você também pode salvar o ZIP em Downloads."
                } else if (Build.VERSION.SDK_INT >= 29) {
                    exportPhase = "Salvando em Downloads/Aria…"
                    withContext(Dispatchers.IO) { DiagnosticsShare.saveToDownloads(context.applicationContext, report) }
                    message = "ZIP salvo em Downloads/Aria: " + report.name
                } else {
                    pendingDocumentPath = report.absolutePath
                    documentPicker.launch(report.name)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pendingDocumentPath = null
                message = "Não foi possível exportar. As Logs foram preservadas. Tente novamente ou escolha a outra opção."
            } finally {
                busy = pendingDocumentPath != null
                exportPhase = null
                status = Diagnostics.captureStatus()
            }
        }
    }

    fun refresh() {
        status = Diagnostics.captureStatus()
        mode = Diagnostics.diagnosticMode()
    }

    fun runControl(successMessage: String, block: () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { block() }
            }
            result.onSuccess { message = successMessage }
                .onFailure { error ->
                    message = error.message ?: "Não foi possível executar a operação."
                }
            refresh()
            busy = false
        }
    }

    val remainingMinutes = if (status.active) {
        ceil(status.remainingMillis / 60_000.0).toInt().coerceAtLeast(1)
    } else 0

    Column(
        modifier = Modifier.fillMaxSize()
            // The global Settings top bar owns Back in embedded mode.
            // Reserve space below its floating button, then show our page
            // heading rather than leaving an empty 148dp block.
            .then(if (embedded) Modifier.padding(top = 80.dp) else Modifier.statusBarsPadding())
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PAGE_GUTTER, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        DiagnosticsPanelHeader(embedded = embedded, onBack = onBack)
        SettingsGroupSurface {
            SettingsRow(
                title = if (status.active) "Captura em andamento" else "Captura parada",
                subtitle = if (status.active) "Tempo restante: cerca de $remainingMinutes min"
                    else "Nenhuma captura em andamento",
                reserveIconSpace = false,
            )
        }
        Text(
            "Inicie a captura, reproduza o problema e compartilhe o relatório. A coleta termina automaticamente após seis horas.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // A native Settings row replaces the Material3 controls and technical
        // text. Verbose mode remains available without cluttering the screen.
        SettingsGroupSurface {
            SettingsRow(
                title = if (mode == DiagnosticMode.STANDARD)
                    "Modo de diagnóstico · Padrão" else "Modo de diagnóstico · Detalhado",
                subtitle = if (mode == DiagnosticMode.STANDARD)
                    "Eventos estruturados e avisos importantes"
                else "Inclui eventos detalhados para investigação",
                reserveIconSpace = false,
                enabled = !busy && pendingDocumentPath == null,
                onClick = {
                    val target = if (mode == DiagnosticMode.STANDARD) {
                        DiagnosticMode.VERBOSE
                    } else DiagnosticMode.STANDARD
                    runControl("Modo de diagnóstico alterado") {
                        check(Diagnostics.setDiagnosticMode(target)) {
                            "Não foi possível salvar o modo"
                        }
                    }
                },
            )
        }
        PlaylistWizardPrimaryAction(
            label = if (status.active) "Parar captura" else "Iniciar captura · 6h",
            enabled = !busy && pendingDocumentPath == null,
            onClick = {
                if (status.active) runControl("Captura parada") {
                    Diagnostics.stopCapture()
                } else runControl("Captura iniciada") {
                    check(Diagnostics.startCapture().active) {
                        "Não foi possível iniciar a captura"
                    }
                }
            },
        )
        PlaylistWizardSecondaryAction(
            label = "Limpar eventos",
            enabled = !busy && pendingDocumentPath == null,
            onClick = {
                runControl("Eventos limpos; estado da captura preservado") {
                    Diagnostics.clear()
                }
            },
        )
        PlaylistWizardSecondaryAction(
            label = "Compartilhar relatório",
            enabled = !busy && pendingDocumentPath == null,
            onClick = { export(save = false) },
        )
        PlaylistWizardSecondaryAction(
            label = if (Build.VERSION.SDK_INT >= 29) "Salvar ZIP em Downloads" else "Salvar ZIP…",
            enabled = !busy && pendingDocumentPath == null,
            onClick = { export(save = true) },
        )
        exportPhase?.let { phase ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(modifier = Modifier.width(24.dp))
                Text(phase, style = MaterialTheme.typography.bodyMedium)
            }
        }
        message?.let { result ->
            Text(
                result,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Incident triage, retained crashes, restart capture, and detailed
        // traces are intentionally absent from this UI, not from diagnostics.
        // Diagnostics.createExport() still serializes the full evidence.
    }
}

/** Embedded Settings uses the parent's floating Back, but still owns a title.
 * The standalone dev Activity renders its own Back beside the same title. */
@Composable
internal fun DiagnosticsPanelHeader(embedded: Boolean, onBack: () -> Unit) {
    if (embedded) {
        Text(
            "Logs",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.testTag("diagnostics-page-title"),
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ArtworkPageBackButton(onClick = onBack, hazeState = null)
            Spacer(Modifier.width(16.dp))
            Text(
                "Logs",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.testTag("diagnostics-page-title"),
            )
        }
    }
}
