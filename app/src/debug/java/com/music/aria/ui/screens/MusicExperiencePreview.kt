package com.music.aria.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.music.aria.ui.components.appleSettingsSwitchColors
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.theme.appleMusicKeyColor

@Preview(widthDp=393,heightDp=852)
@Composable
private fun PreviewMusicExperience() {
    AriaTheme(darkTheme=true) { MusicExperiencePreview() }
}

@Composable
internal fun MusicExperiencePreview(initial:MusicPanel=MusicPanel.ROOT, exit:()->Unit={}) {
    var selected by remember { mutableStateOf(setOf(MusicChoice.AUTO,MusicChoice.STATIONS,MusicChoice.DISCOVERY,
        MusicChoice.RELEASES,MusicChoice.CHARTS,MusicChoice.LISTS,MusicChoice.PORTRAITS,MusicChoice.FETCH,MusicChoice.SYNC,MusicChoice.LOCAL)) }
    val priorities=remember { mutableStateMapOf<String,List<String>>() }
    val flip:(MusicChoice)->Unit={ c ->
        if(c==MusicChoice.AUTO && c !in selected) priorities.clear()
        selected=if(c in selected) selected-c else selected+c }
    MusicExperienceContent(initial,selected,flip,exit,MusicChoice.entries.toSet(),
        listOf("Busca","Discografia","Capas","Descoberta","Letras","Rankings","Reprodução","Downloads")) { target,back ->
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(horizontal=GROUP_INSET+4.dp)) {
                ProviderHeader(title=target,editing=false,saving=false,onBack=back,onOrganize={},
                    showOrganize=false,onConnections={},onCancel={},onDone={})
            }
            @Composable fun line() { HorizontalDivider(Modifier.padding(start=ROW_INSET)) }
            @Composable fun status(label:String,state:String) {
                SettingsRow(title=label,reserveIconSpace=false,trailing={Text(state)})
            }
            @Composable fun choices(header:String?,c:MusicChoice) {
                SettingsGroup(header=header){MusicOption(c,c in selected,flip)}
            }
            when(target){
                "Scrobbling" -> SettingsGroup{ status("Conta","Desconectada") }
                        "Aparência das letras" -> choices(null,MusicChoice.BLUR)
                        "Opções de download" -> {
                            SettingsGroup(topSpacing=10.dp) {
                                status("Qualidade","Padrão")
                                line()
                                MusicOption(MusicChoice.WIFI,MusicChoice.WIFI in selected,flip)
                                line()
                                status("Destino","Dispositivo")
                                line()
                                MusicOption(MusicChoice.EXPORT,MusicChoice.EXPORT in selected,flip)
                            }
                        }
                        "Servidores próprios" -> SettingsGroup(topSpacing=10.dp) {
                            status("WebDAV","Sem conexão")
                            line()
                            status("SMB","Sem conexão")
                            line()
                            status("Navidrome","Sem conexão")
                        }
                        "Fontes de download" -> SettingsGroup(topSpacing=10.dp) {
                            status("Soulseek","Sem conta")
                            line()
                            status("Extensões","Nenhuma")
                        }
                        "Aria Index" -> SettingsGroup(topSpacing=10.dp) {
                            status("Conexão","Desconectado")
                            line()
                            status("Sincronização","Indisponível")
                        }
                        "Gerenciar provedores" -> SettingsGroup(topSpacing=10.dp) {
                            listOf("Apple Music","Spotify","YouTube Music","Last.fm","ListenBrainz").forEachIndexed { i,name ->
                                if(i>0) line()
                                status(name,"Sem conexão")
                            }
                        }
                        "Preferências de reprodução" -> SettingsGroup(topSpacing=10.dp) {
                            (priorities["Reprodução"] ?: listOf("Arquivo local","Servidor próprio","Fontes autorizadas")).forEachIndexed { i,label ->
                                if(i>0) line()
                                status(label,(i+1).toString()+"º")
                            }
                        }
                        else -> {
                            val defaults=when(target) {
                                "Descoberta" -> listOf("Spotify","Apple Music","YouTube Music","Last.fm")
                                "Capas" -> listOf("Apple Music","Spotify","YouTube Music","Cover Art Archive","iTunes")
                                "Reprodução" -> listOf("Arquivo local","Servidor próprio","Fontes autorizadas")
                                "Downloads" -> listOf("Soulseek","Extensões")
                                "Letras" -> listOf("Sincronizadas","Simples")
                                "Rankings" -> listOf("Reproduções","Vendas")
                                else -> listOf("Apple Music","Spotify","YouTube Music")
                            }
                            val order=priorities[target] ?: defaults
                            SettingsGroup(topSpacing=10.dp,footer="Toque em uma opção para movê-la ao topo.") {
                                order.forEachIndexed { i,label ->
                                    if(i>0) line()
                                    SettingsRow(title=label,reserveIconSpace=false,
                                        onClick={priorities[target]=listOf(label)+(order-label)},
                                        trailing={ Text((i+1).toString()+"º",color=appleMusicKeyColor()) })
                                }
                            }
                        }
            }
        }
    }
}
