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

// Interactive design fixture only. No accounts, policy writes, network or media.
internal enum class MusicPanel(val title: String, val glyph: ImageVector) {
    ROOT("Experiência musical", Icons.Rounded.LibraryMusic),
    CATALOG("Catálogo e descoberta", Icons.Rounded.Explore),
    ART("Capas e identidade", Icons.Rounded.Image),
    RADIO("Rádio e estações", Icons.Rounded.Radio),
    LYRICS("Letras", Icons.Rounded.GraphicEq),
    STATS("Estatísticas", Icons.Rounded.BarChart),
    LIBRARY("Biblioteca e reprodução", Icons.Rounded.Headphones),
    ADVANCED("Ajustes avançados", Icons.Rounded.Tune)
}

// Use the active Aria surface, including when the app overrides the system theme.
@Composable
private fun MusicPanel.iconColor(): Color {
    val dark=MaterialTheme.colorScheme.background.luminance()<0.5f
    return when(this) {
        MusicPanel.ROOT -> appleMusicKeyColor()
        MusicPanel.CATALOG -> if(dark) Color(0xFF64B5FF) else Color(0xFF0064BC)
        MusicPanel.ART -> if(dark) Color(0xFFC2A0FF) else Color(0xFF7743B7)
        MusicPanel.RADIO -> if(dark) Color(0xFFFF757D) else Color(0xFFC42F47)
        MusicPanel.LYRICS -> if(dark) Color(0xFF55D6C8) else Color(0xFF00766D)
        MusicPanel.STATS -> if(dark) Color(0xFF80D873) else Color(0xFF317525)
        MusicPanel.LIBRARY -> if(dark) Color(0xFFFF96C7) else Color(0xFFB82D73)
        MusicPanel.ADVANCED -> if(dark) Color(0xFFB4BDCC) else Color(0xFF596474)
    }
}

private enum class Choice(val label:String) {
    AUTO("Modo automático"), STATIONS("Estações de rádio"), DISCOVERY("Descobertas musicais"),
    RELEASES("Lançamentos e novidades"), CHARTS("Em alta e rankings"), LISTS("Playlists e curadoria"),
    PERSONAL("Recomendações pessoais"), PORTRAITS("Imagens de artistas"),
    CONTINUE("Continuar descobrindo"), FETCH("Busca automática"),
    SYNC("Preferir sincronizadas"), HISTORY("Histórico de escuta local"),
    BLUR("Desfoque de fundo"), WIFI("Somente Wi-Fi"), EXPORT("Exportar downloads"),
    STATS("Estatísticas pessoais"), LOCAL("Biblioteca local"), PREVIEW("Prévias de 30 segundos")
}

@Composable
private fun Option(choice:Choice, checked:Boolean, change:(Choice)->Unit,
    root:Boolean=false, nested:Boolean=false, tag:String=choice.name) {
    SettingsRow(
        title=choice.label, reserveIconSpace=false, icon=if(!root) null else when(choice) {
            Choice.AUTO -> Icons.Rounded.AutoAwesome
            Choice.STATIONS -> Icons.Rounded.Radio
            Choice.DISCOVERY -> Icons.Rounded.Explore
            else -> null
        },
        subtitleContent=if(root && choice==Choice.AUTO) {
            { Text(if(checked) "Melhor fonte para cada função" else "Prioridades personalizadas",
                style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onBackground.copy(alpha=0.76f)) }
        } else null,
        iconTint=when(choice) {
            Choice.STATIONS -> MusicPanel.RADIO.iconColor()
            Choice.DISCOVERY -> MusicPanel.CATALOG.iconColor()
            else -> appleMusicKeyColor()
        }, onClick={change(choice)},
        modifier=Modifier.padding(start=if(nested) TEXT_INSET-ROW_INSET else 0.dp).testTag(tag).semantics {
            role=Role.Switch
            toggleableState=ToggleableState(checked)
        },
        trailing={ Switch(checked=checked,onCheckedChange=null,colors=appleSettingsSwitchColors()) }
    )
}

@Preview(widthDp=393,heightDp=852)
@Composable
private fun PreviewMusicExperience() {
    AriaTheme(darkTheme=true) { MusicExperiencePreview() }
}

@Composable
internal fun MusicExperiencePreview(initial:MusicPanel=MusicPanel.ROOT, exit:()->Unit={}) {
    var page by rememberSaveable { mutableStateOf(initial) }
    var selected by remember { mutableStateOf(setOf(Choice.AUTO,Choice.STATIONS,Choice.DISCOVERY,
        Choice.RELEASES,Choice.CHARTS,Choice.LISTS,Choice.PORTRAITS,Choice.FETCH,Choice.SYNC,Choice.LOCAL)) }
    val priorities=remember { mutableStateMapOf<String,List<String>>() }
    val flip:(Choice)->Unit={ c ->
        if(c==Choice.AUTO && c !in selected) priorities.clear()
        selected=if(c in selected) selected-c else selected+c }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    val isInline=page==MusicPanel.ART || page==MusicPanel.RADIO
    val home=page==MusicPanel.ROOT || isInline
    val back:()->Unit={
        when {
            detail!=null -> detail=null
            page!=MusicPanel.ROOT -> page=MusicPanel.ROOT
            else -> exit()
        }
    }
    BackHandler(enabled=page!=MusicPanel.ROOT || detail!=null,onBack=back)
    val rootScroll=rememberScrollState()
    val parentScroll=key(page) { rememberScrollState() }
    Surface(color=MaterialTheme.colorScheme.background,modifier=Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(horizontal=GROUP_INSET+4.dp)) {
                ProviderHeader(title=detail ?: if(home) MusicPanel.ROOT.title else page.title,
                    editing=false,saving=false,onBack=back,onOrganize={},showOrganize=false,
                    onConnections={},onCancel={},onDone={})
            }
            key(if(home) MusicPanel.ROOT else page, detail) {
                val scroll=when {
                    detail!=null -> rememberScrollState()
                    home -> rootScroll
                    else -> parentScroll
                }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom=32.dp)) {
                    @Composable fun line() {
                        HorizontalDivider(Modifier.padding(start=ROW_INSET),thickness=0.5.dp,
                            color=MaterialTheme.colorScheme.outline)
                    }
                    @Composable fun choices(header:String?,vararg options:Choice) {
                        SettingsGroup(header=header,topSpacing=10.dp) {
                            options.forEachIndexed { i,c ->
                                if(i>0) { if(home) RowDivider() else line() }
                                Option(c,c in selected,flip,root=home,
                                    tag=if(home) "quick-"+c.name else c.name)
                            }
                        }
                    }
                    @Composable fun link(label:String) {
                        SettingsRow(title=label,reserveIconSpace=false,onClick={detail=label})
                    }
                    @Composable fun status(label:String,state:String) {
                        SettingsRow(title=label,reserveIconSpace=false,
                            trailing={ Text(state,style=MaterialTheme.typography.bodyMedium,
                                color=MaterialTheme.colorScheme.onBackground.copy(alpha=0.76f)) })
                    }
                    @Composable fun destination(p:MusicPanel) {
                        val expand=p==MusicPanel.ART || p==MusicPanel.RADIO
                        SettingsRow(title=p.title,icon=p.glyph,iconTint=p.iconColor(),
                            modifier=Modifier.testTag("open-"+p.name).semantics {
                                if(expand) stateDescription=if(page==p) "Expandido" else "Recolhido"
                            },
                            onClick={
                                page=if(page==p) MusicPanel.ROOT else p
                            },
                            trailing={
                                if(expand) Icon(if(page==p) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                    contentDescription=null,tint=MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier=Modifier.size(20.dp))
                                else Chevron()
                            })
                        if(expand && page==p) {
                            val items=if(p==MusicPanel.ART) listOf(Choice.PORTRAITS)
                                else listOf(Choice.STATIONS,Choice.CONTINUE)
                            items.forEach { c ->
                                RowDivider()
                                Option(c,c in selected,flip,nested=true)
                            }
                        }
                    }
                    when(val target=detail) {
                        "Aparência das letras" -> choices(null,Choice.BLUR)
                        "Opções de download" -> {
                            SettingsGroup(topSpacing=10.dp) {
                                status("Qualidade","Padrão")
                                line()
                                Option(Choice.WIFI,Choice.WIFI in selected,flip)
                                line()
                                status("Destino","Dispositivo")
                                line()
                                Option(Choice.EXPORT,Choice.EXPORT in selected,flip)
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
                        "Prioridade de reprodução" -> SettingsGroup(topSpacing=10.dp) {
                            (priorities["Reprodução"] ?: listOf("Arquivo local","Servidor próprio","Fontes autorizadas")).forEachIndexed { i,label ->
                                if(i>0) line()
                                status(label,(i+1).toString()+"º")
                            }
                        }
                        null -> when(page) {
                            MusicPanel.ROOT, MusicPanel.ART, MusicPanel.RADIO -> {
                                choices(null,Choice.AUTO)
                                choices("Acesso rápido",Choice.STATIONS,Choice.DISCOVERY)
                                SettingsGroup(header="Sua experiência") {
                                    MusicPanel.entries.filter { it!=MusicPanel.ROOT && it!=MusicPanel.ADVANCED }
                                        .forEachIndexed { i,p -> if(i>0) RowDivider(); destination(p) }
                                }
                                SettingsGroup(topSpacing=20.dp) { destination(MusicPanel.ADVANCED) }
                            }
                            MusicPanel.CATALOG -> {
                                choices(null,Choice.RELEASES,Choice.CHARTS,Choice.LISTS)
                                choices("Descoberta",Choice.DISCOVERY,Choice.PERSONAL)
                            }
                            MusicPanel.LYRICS -> {
                                choices(null,Choice.FETCH,Choice.SYNC)
                                SettingsGroup(topSpacing=20.dp) { link("Aparência das letras") }
                            }
                            MusicPanel.STATS -> {
                                choices(null,Choice.HISTORY,Choice.STATS)
                                SettingsGroup(header="Contas",footer="Conecte uma conta para enviar seu histórico.") {
                                    status("Scrobbling","Inativo")
                                }
                            }
                            MusicPanel.LIBRARY -> {
                                SettingsGroup(header="Biblioteca") {
                                    Option(Choice.LOCAL,Choice.LOCAL in selected,flip)
                                    line()
                                    link("Servidores próprios")
                                }
                                SettingsGroup(header="Reprodução") {
                                    link("Prioridade de reprodução")
                                    line()
                                    Option(Choice.PREVIEW,Choice.PREVIEW in selected,flip)
                                    line()
                                    status("Streaming","Indisponível")
                                }
                                SettingsGroup(header="Downloads") {
                                    link("Fontes de download")
                                    line()
                                    link("Opções de download")
                                }
                            }
                            MusicPanel.ADVANCED -> {
                                SettingsGroup(header="Conexões") {
                                    link("Aria Index")
                                    line()
                                    link("Gerenciar provedores")
                                }
                                SettingsGroup(header="Prioridade por função",
                                    footer=if(Choice.AUTO in selected) "O Aria escolhe a melhor fonte para cada função." else null) {
                                    Option(Choice.AUTO,Choice.AUTO in selected,flip)
                                    if(Choice.AUTO !in selected) {
                                        listOf("Busca","Discografia","Capas","Descoberta","Letras","Rankings","Reprodução","Downloads")
                                            .forEach { label ->
                                                line()
                                                SettingsRow(title=label,reserveIconSpace=false,onClick={detail=label})
                                            }
                                    }
                                }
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
    }
}
