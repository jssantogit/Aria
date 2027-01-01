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
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import com.music.aria.ui.components.ArtworkPageBackButton
import com.music.aria.ui.components.NativeSettingsSwitchIndicator
import com.music.aria.ui.components.NativeVisualMetrics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.music.aria.ui.theme.AriaTheme
import com.music.aria.ui.theme.appleMusicKeyColor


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

internal enum class MusicChoice(val label:String) {
    AUTO("Modo automático"), STATIONS("Estações de rádio"), DISCOVERY("Descobertas musicais"),
    RELEASES("Lançamentos e novidades"), CHARTS("Em alta e rankings"), LISTS("Playlists e curadoria"),
    PERSONAL("Recomendações pessoais"), PORTRAITS("Imagens de artistas"),
    CONTINUE("Tocar similares após a fila"), FETCH("Busca automática"),
    SYNC("Letras sincronizadas"), HISTORY("Histórico de escuta local"),
    BLUR("Desfoque de fundo"), WIFI("Somente Wi-Fi"), EXPORT("Exportar downloads"),
    STATS("Estatísticas pessoais"), LOCAL("Biblioteca local"), PREVIEW("Prévias de 30 segundos")
}

@Composable
internal fun MusicOption(choice:MusicChoice, checked:Boolean, change:(MusicChoice)->Unit,
    root:Boolean=false, nested:Boolean=false, tag:String=choice.name) {
    SettingsRow(
        title=choice.label, reserveIconSpace=false,
        minHeight=NativeVisualMetrics.settingsRowHeight,
        subtitleContent=if(root && choice==MusicChoice.AUTO) {
            { Text(if(checked) "Melhor fonte para cada função" else "Prioridades personalizadas",
                style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onBackground.copy(alpha=0.76f)) }
        } else null,
        onClick={change(choice)},
        modifier=Modifier.padding(start=if(nested) NativeVisualMetrics.settingsContentInset else 0.dp).testTag(tag).semantics {
            role=Role.Switch
            toggleableState=ToggleableState(checked)
        },
        trailing={ NativeSettingsSwitchIndicator(checked=checked) }
    )
}

/** Explicit surface ink is required even on standalone routes/previews. */
@Composable
internal fun MusicExperienceHeader(title: String, onBack: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min=NativeVisualMetrics.settingsHeaderHeight)
            .padding(horizontal=NativeVisualMetrics.pageInset),
    ) {
        Box(Modifier.align(Alignment.CenterStart)) {
            ArtworkPageBackButton(onClick=onBack,hazeState=null)
        }
        Text(
            text=title,
            style=MaterialTheme.typography.titleMedium,
            color=MaterialTheme.colorScheme.onBackground,
            modifier=Modifier.align(Alignment.Center).padding(horizontal=48.dp)
                .testTag("music-experience-header-title"),
            maxLines=1,overflow=TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MusicExperienceContent(
    initial:MusicPanel, selected:Set<MusicChoice>, flip:(MusicChoice)->Unit, exit:()->Unit,
    available:Set<MusicChoice>, priorities:List<String>,
    padding:PaddingValues=PaddingValues(0.dp),
    onNavigate:(String)->Boolean={false},
    child:@Composable (String,()->Unit)->Unit
) {
    var page by rememberSaveable { mutableStateOf(initial) }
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
    if(detail!=null) {
        Surface(
            color=MaterialTheme.colorScheme.background,
            contentColor=MaterialTheme.colorScheme.onBackground,
            modifier=Modifier.fillMaxSize(),
        ) { child(checkNotNull(detail),back) }
        return
    }
    Surface(color=MaterialTheme.colorScheme.background,contentColor=MaterialTheme.colorScheme.onBackground,modifier=Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            MusicExperienceHeader(if(home) MusicPanel.ROOT.title else page.title, back)
            key(if(home) MusicPanel.ROOT else page, detail) {
                val scroll=when {
                    detail!=null -> rememberScrollState()
                    home -> rootScroll
                    else -> parentScroll
                }
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom=padding.calculateBottomPadding()+32.dp)) {
                    @Composable fun line() {
                        HorizontalDivider(Modifier.padding(start=NativeVisualMetrics.settingsContentInset),thickness=NativeVisualMetrics.separatorThickness,
                            color=MaterialTheme.colorScheme.outline)
                    }
                    @Composable fun choices(header:String?,vararg options:MusicChoice) {
                        SettingsGroup(header=header,topSpacing=10.dp) {
                            options.filter{it in available}.forEachIndexed { i,c ->
                                if(i>0) line()
                                MusicOption(c,c in selected,flip,root=home,
                                    tag=if(home) "quick-"+c.name else c.name)
                            }
                        }
                    }
                    @Composable fun link(label:String) {
                        SettingsRow(title=label,reserveIconSpace=false,minHeight=NativeVisualMetrics.settingsRowHeight,onClick={if(!onNavigate(label))detail=label})
                    }
                    @Composable fun status(label:String,state:String) {
                        SettingsRow(title=label,reserveIconSpace=false,minHeight=NativeVisualMetrics.settingsRowHeight,
                            trailing={ Text(state,style=MaterialTheme.typography.bodyMedium,
                                color=MaterialTheme.colorScheme.onBackground.copy(alpha=0.76f)) })
                    }
                    @Composable fun destination(p:MusicPanel) {
                        val expand=p==MusicPanel.ART || p==MusicPanel.RADIO
                        SettingsRow(title=p.title,reserveIconSpace=false,minHeight=NativeVisualMetrics.settingsRowHeight,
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
                            val items=if(p==MusicPanel.ART) listOf(MusicChoice.PORTRAITS)
                                else listOf(MusicChoice.STATIONS,MusicChoice.CONTINUE)
                            items.filter{it in available}.forEach { c ->
                                line()
                                MusicOption(c,c in selected,flip,nested=true)
                            }
                        }
                    }
                        when(page) {
                            MusicPanel.ROOT, MusicPanel.ART, MusicPanel.RADIO -> {
                                choices(null,MusicChoice.AUTO)
                                choices("Acesso rápido",MusicChoice.STATIONS,MusicChoice.DISCOVERY)
                                SettingsGroup(header="Sua experiência") {
                                    MusicPanel.entries.filter { it!=MusicPanel.ROOT && it!=MusicPanel.ADVANCED }
                                        .forEachIndexed { i,p -> if(i>0) line(); destination(p) }
                                }
                                SettingsGroup(topSpacing=20.dp) { destination(MusicPanel.ADVANCED) }
                            }
                            MusicPanel.CATALOG -> {
                                choices(null,MusicChoice.RELEASES,MusicChoice.CHARTS,MusicChoice.LISTS)
                                choices("Descoberta",MusicChoice.DISCOVERY,MusicChoice.PERSONAL)
                            }
                            MusicPanel.LYRICS -> {
                                choices(null,MusicChoice.FETCH,MusicChoice.SYNC)
                                SettingsGroup(topSpacing=20.dp) { link("Aparência das letras") }
                            }
                            MusicPanel.STATS -> {
                                if(MusicChoice.HISTORY in available) choices(null,MusicChoice.HISTORY,MusicChoice.STATS)
                                SettingsGroup(header="Contas") {
                                    link("Scrobbling")
                                }
                            }
                            MusicPanel.LIBRARY -> {
                                SettingsGroup(header="Biblioteca") {
                                    MusicOption(MusicChoice.LOCAL,MusicChoice.LOCAL in selected,flip)
                                    line()
                                    link("Servidores próprios")
                                }
                                SettingsGroup(header="Reprodução") {
                                    link("Preferências de reprodução")
                                    line()
                                    MusicOption(MusicChoice.PREVIEW,MusicChoice.PREVIEW in selected,flip)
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
                                    footer=if(MusicChoice.AUTO in selected) "O Aria escolhe a melhor fonte para cada função." else null) {
                                    MusicOption(MusicChoice.AUTO,MusicChoice.AUTO in selected,flip)
                                    if(MusicChoice.AUTO !in selected) {
                                        priorities
                                            .forEach { label ->
                                                line()
                                                SettingsRow(title=label,reserveIconSpace=false,onClick={if(!onNavigate(label))detail=label})
                                            }
                                    }
                                }
                            }
                        }
                }
            }
        }
    }
}
