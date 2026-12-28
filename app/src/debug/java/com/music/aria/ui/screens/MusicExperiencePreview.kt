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
    ADVANCED("Provedores e ajustes avançados", Icons.Rounded.Tune)
}

private enum class Choice(val label:String) {
    AUTO("Modo automático"), STATIONS("Estações de rádio"), DISCOVERY("Descobertas musicais"),
    RELEASES("Lançamentos e novidades"), CHARTS("Em alta e rankings"), LISTS("Playlists e curadoria"),
    PERSONAL("Recomendações pessoais"), PORTRAITS("Imagens de artistas"),
    CONTINUE("Continuar descobrindo"), FETCH("Consultar letras automaticamente"),
    SYNC("Preferir sincronizadas"), HISTORY("Histórico de escuta local"),
    STATS("Estatísticas pessoais"), LOCAL("Biblioteca local"), PREVIEW("Prévias de 30 segundos")
}

@Composable
private fun Option(choice:Choice, checked:Boolean, change:(Choice)->Unit) {
    SettingsRow(
        title=choice.label, icon=when(choice) {
            Choice.AUTO -> Icons.Rounded.AutoAwesome
            Choice.STATIONS -> Icons.Rounded.Radio
            Choice.DISCOVERY -> Icons.Rounded.Explore
            else -> null
        },
        subtitle=if(choice==Choice.AUTO) {
            if(checked) "Melhor fonte para cada função" else "Prioridades personalizadas"
        } else null,
        iconTint=appleMusicKeyColor(), onClick={change(choice)},
        modifier=Modifier.testTag(choice.name).semantics {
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
    val flip:(Choice)->Unit={ c -> selected=if(c in selected) selected-c else selected+c }
    val back:()->Unit={ if(page==MusicPanel.ROOT) exit() else page=MusicPanel.ROOT }
    BackHandler(enabled=page!=MusicPanel.ROOT,onBack=back)
    val rootScroll=rememberScrollState()
    Surface(color=MaterialTheme.colorScheme.background,modifier=Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(horizontal=20.dp)) {
                Column {
                    ProviderHeader(title=page.title,editing=false,saving=false,onBack=back,
                        onOrganize={},showOrganize=false,onConnections={},onCancel={},onDone={})
                }
            }
            key(page) {
                val scroll=if(page==MusicPanel.ROOT) rootScroll else rememberScrollState()
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom=36.dp)) {
                    @Composable fun choices(header:String?,vararg options:Choice) {
                        SettingsGroup(header=header,topSpacing=10.dp) {
                            options.forEachIndexed { i,c ->
                                if(i>0) RowDivider()
                                Option(c,c in selected,flip)
                            }
                        }
                    }
                    @Composable fun destination(p:MusicPanel) {
                        SettingsRow(title=p.title,icon=p.glyph,iconTint=appleMusicKeyColor(),
                            modifier=Modifier.testTag("open-"+p.name),onClick={page=p})
                    }
                    // Context only. No simulated success or dummy actions for external pages.
                    @Composable fun note(title:String,detail:String) {
                        SettingsRow(title=title,subtitle=detail,reserveIconSpace=false)
                    }
                    when(page) {
                        MusicPanel.ROOT -> {
                            choices(null,Choice.AUTO)
                            choices("Acesso rápido",Choice.STATIONS,Choice.DISCOVERY)
                            SettingsGroup(header="Sua experiência") {
                                MusicPanel.entries.filter { it!=MusicPanel.ROOT && it!=MusicPanel.ADVANCED }
                                    .forEachIndexed { i,p -> if(i>0) RowDivider(); destination(p) }
                            }
                            SettingsGroup(header="Avançado") { destination(MusicPanel.ADVANCED) }
                        }
                        MusicPanel.CATALOG -> choices("Conteúdo",Choice.RELEASES,Choice.CHARTS,
                            Choice.LISTS,Choice.DISCOVERY,Choice.PERSONAL)
                        MusicPanel.ART -> choices("Identidade",Choice.PORTRAITS)
                        MusicPanel.RADIO -> choices("Estações musicais",Choice.STATIONS,Choice.CONTINUE)
                        MusicPanel.LYRICS -> {
                            choices("Consulta",Choice.FETCH,Choice.SYNC)
                            SettingsGroup(header="Aparência") { note("Aparência das letras","Disponível em Ajustes → Letras.") }
                        }
                        MusicPanel.STATS -> {
                            choices("Neste dispositivo",Choice.HISTORY,Choice.STATS)
                            SettingsGroup(header="Contas") { note("Scrobbling","Requer uma conta conectada e autorização de envio.") }
                        }
                        MusicPanel.LIBRARY -> {
                            SettingsGroup(header="Biblioteca") {
                                Option(Choice.LOCAL,Choice.LOCAL in selected,flip)
                                RowDivider()
                                note("Servidores próprios","Configure uma conexão para acessar sua biblioteca remota.")
                            }
                            SettingsGroup(header="Reprodução") {
                                note("Preferência de reprodução",if(Choice.AUTO in selected)
                                    "Arquivo local, servidor próprio e outras fontes autorizadas, nessa ordem."
                                    else "Ordem personalizada nos ajustes avançados.")
                                RowDivider()
                                Option(Choice.PREVIEW,Choice.PREVIEW in selected,flip)
                                RowDivider()
                                SettingsRow(title="Reprodução via streaming",subtitle="Indisponível",
                                    enabled=false,reserveIconSpace=false)
                            }
                            SettingsGroup(header="Downloads") {
                                note("Fontes de download","Somente mediante solicitação e com uma fonte autorizada.")
                                RowDivider()
                                note("Opções de download","Qualidade, Wi-Fi, destino e exportação em Ajustes → Downloads.")
                            }
                        }
                        MusicPanel.ADVANCED -> {
                            SettingsGroup(header="Conexões") {
                                note("Aria Index","Identidades e catálogo musical")
                                RowDivider()
                                note("Gerenciar provedores","Contas, conexões e permissões por função")
                            }
                            SettingsGroup(header="Prioridade por função") {
                                Option(Choice.AUTO,Choice.AUTO in selected,flip)
                                listOf("Busca","Discografia","Capas","Descoberta","Letras","Rankings","Reprodução","Downloads")
                                    .forEach { label ->
                                        RowDivider()
                                        note(label,if(label=="Downloads") "Escolha explícita" else
                                            if(Choice.AUTO in selected) "Automática" else "Personalizada")
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
}
