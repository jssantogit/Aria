package com.music.aria.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Credentials live at the provider / account level, never on a capability.
 *
 * A single DiscogsSearchTokenVault entry is consulted by whichever implemented
 * Discogs adapters need it, while capability enablement stays independent.
 * ListenBrainz keeps its existing account preference and credential lifecycle;
 * Last.fm and Soulseek retain their dedicated account authentication.
 */
@Composable
internal fun ProviderConnectionsCredentials(
    showDiscogs: Boolean,
    showListenBrainz: Boolean,
    showLastFm: Boolean,
    showSoulseek: Boolean,
    discogsConfigured: Boolean,
    listenBrainzConfigured: Boolean,
    // Display-only hints. Never populate the editable fields with saved tokens.
    discogsSavedHint: String? = null,
    listenBrainzSavedHint: String? = null,
    discogsToken: String,
    listenBrainzToken: String,
    saving: Boolean,
    onDiscogsTokenChange: (String) -> Unit,
    onListenBrainzTokenChange: (String) -> Unit,
    onSaveDiscogsToken: () -> Unit,
    onSaveListenBrainzToken: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenSoulseek: () -> Unit,
    showAriaIndex: Boolean = false,
    ariaIndexConnected: Boolean = false,
    onOpenAriaIndex: () -> Unit = {},
) {
    if (!showDiscogs && !showListenBrainz && !showLastFm && !showSoulseek && !showAriaIndex) return

    Column(
        modifier = Modifier.fillMaxWidth()
            .testTag("providers-connections-credentials"),
    ) {
        SettingsGroupSurface {
            var rowShown = false
            if (showDiscogs) {
                SettingsRow(
                    icon = Icons.Rounded.Key,
                    title = "Discogs",
                    subtitle = if (discogsConfigured) {
                        "Token configurado"
                    } else {
                        "Token pessoal"
                    },
                    minHeight = 60.dp,
                )
                NativeProviderSecretField(
                    value = discogsToken,
                    onValueChange = onDiscogsTokenChange,
                    enabled = !saving,
                    savedHint = discogsSavedHint,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
                NativeProviderCredentialSaveAction(
                    enabled = !saving && discogsToken.isNotBlank(),
                    onClick = onSaveDiscogsToken,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
                )
                rowShown = true
            }
            if (showListenBrainz) {
                if (rowShown) RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.Cloud,
                    title = "ListenBrainz",
                    subtitle = if (listenBrainzConfigured) {
                        "Token configurado"
                    } else {
                        "Token pessoal"
                    },
                    minHeight = 60.dp,
                )
                NativeProviderSecretField(
                    value = listenBrainzToken,
                    onValueChange = onListenBrainzTokenChange,
                    enabled = !saving,
                    savedHint = listenBrainzSavedHint,
                    providerId = "listenbrainz",
                    providerLabel = "ListenBrainz",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
                NativeProviderCredentialSaveAction(
                    enabled = !saving && listenBrainzToken.isNotBlank(),
                    onClick = onSaveListenBrainzToken,
                    providerId = "listenbrainz",
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
                )
                rowShown = true
            }
            if (showLastFm) {
                if (rowShown) RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.Lock,
                    title = "Last.fm",
                    subtitle = "Autenticação e scrobbling",
                    onClick = onOpenAccounts,
                    minHeight = 60.dp,
                    modifier = Modifier.testTag("providers-connections-lastfm"),
                )
                rowShown = true
            }
            if (showSoulseek) {
                if (rowShown) RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.Settings,
                    title = "Soulseek",
                    subtitle = "Autenticação da conta",
                    onClick = onOpenSoulseek,
                    minHeight = 60.dp,
                    modifier = Modifier.testTag("providers-connections-soulseek"),
                )
                rowShown = true
            }
            if (showAriaIndex) {
                if (rowShown) RowDivider()
                SettingsRow(
                    icon = Icons.Rounded.Cloud,
                    title = "Aria Index",
                    subtitle = if (ariaIndexConnected) "Conectado" else "Acesso ao catálogo",
                    onClick = onOpenAriaIndex,
                    minHeight = 60.dp,
                    modifier = Modifier.testTag("providers-connections-aria-index"),
                )
            }
        }
        Spacer(Modifier.height(20.dp))
    }
}
