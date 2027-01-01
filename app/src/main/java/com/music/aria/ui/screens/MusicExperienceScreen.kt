package com.music.aria.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.providers.*
import com.music.aria.data.providers.ProviderCapability.*
import com.music.aria.data.settings.AppSettings
import com.music.aria.data.sources.SourceConfig
import com.music.aria.ui.theme.appleMusicKeyColor
import kotlinx.coroutines.launch

private val priorityLabels=linkedMapOf(
    CATALOG_SEARCH to "Busca", EDITORIAL_DISCOGRAPHY to "Discografia",
    RELEASE_ARTWORK to "Capas", ARTIST_ARTWORK to "Retratos",
    COMMUNITY_DISCOVERY to "Descoberta", CHART_MOST_PLAYED to "Rankings",
    CHART_SALES to "Vendas", LYRICS_LOOKUP to "Letras",
    AUDIO_PLAYBACK to "Reprodução", EXTENSION_PLAYBACK to "Extensões", DOWNLOAD to "Downloads"
)

@Composable
internal fun MusicExperienceScreen(
    contentPadding:PaddingValues, onBack:()->Unit,
    onEditSource:(SourceConfig)->Unit,onEditWebDav:()->Unit,onEditSmb:()->Unit,
    onConfirmJioSaavn:()->Unit, initial:MusicPanel, onSettings:(SettingsSection,MusicPanel)->Unit
) {
    val session=ProviderRuntime.sessionOrNull()
    val state=session?.state?.collectAsStateWithLifecycle()?.value
    if(session==null || state==null || state.status==ProviderSessionStatus.BOOTING ||
        state.status==ProviderSessionStatus.STORAGE_ERROR) {
        Surface(color=MaterialTheme.colorScheme.background,contentColor=MaterialTheme.colorScheme.onBackground,
            modifier=Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().statusBarsPadding()){
                MusicExperienceHeader(MusicPanel.ROOT.title,onBack)
                if(state?.status==ProviderSessionStatus.BOOTING) CircularProgressIndicator()
                else Text("Não foi possível ler as preferências.",Modifier.padding(20.dp),
                    color=MaterialTheme.colorScheme.onBackground)
            }
        }
        return
    }
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val synced by AppSettings.syncedLyrics.collectAsStateWithLifecycle()
    val autoplay by AppSettings.autoplay.collectAsStateWithLifecycle()
    val local=ProviderKey("local","mediastore")
    val apple=BuiltInProviderKeys.APPLE_MUSIC_WEB
    fun opted(cap:ProviderCapability,key:ProviderKey)=state.configured[cap].orEmpty().any{it.key==key && it.enabled}
    val inventory=ProviderCapabilityRegistry.visibleInventory(ProviderRuntime.inventoryForSettings())
    fun ordered(cap:ProviderCapability):List<ProviderInventoryEntry>{
        val available=inventory.filter{it.capability==cap && it.supportsReordering &&
            it.readiness!=ProviderReadiness.NOT_IMPLEMENTED}.associateBy{it.key}
        return state.configured[cap].orEmpty().filter{it.enabled}.sortedBy{it.order}.mapNotNull{available[it.key]}
    }
    val routes=priorityLabels.filterKeys{ordered(it).size>1}
    val features=MusicFeature.entries.associateBy{MusicChoice.valueOf(it.name)}
    val available=features.keys.toMutableSet().apply {
        if(state.configured[PERSONAL_RECOMMENDATIONS].orEmpty().none{it.enabled})remove(MusicChoice.PERSONAL)
        addAll(listOf(MusicChoice.CONTINUE,MusicChoice.SYNC,MusicChoice.LOCAL,MusicChoice.PREVIEW))
    }
    val selected=available.filterTo(mutableSetOf()){ c ->
        when(c) {
            MusicChoice.SYNC -> synced
            MusicChoice.CONTINUE -> autoplay
            MusicChoice.LOCAL -> opted(PERSONAL_LIBRARY,local)
            MusicChoice.PREVIEW -> opted(AUDIO_PLAYBACK,apple)
            else -> features.getValue(c) !in state.disabledMusicFeatures
        }
    }
    var saving by remember { mutableStateOf(false) }
    fun save(action:suspend ()->Boolean) {
        if(saving)return
        saving=true
        scope.launch {
            try {
                if(!action())Toast.makeText(context,"Não foi possível salvar a alteração.",Toast.LENGTH_SHORT).show()
            } finally { saving=false }
        }
    }
    val flip:(MusicChoice)->Unit={ c ->
        val enable=c !in selected
        when(c) {
            MusicChoice.SYNC -> AppSettings.setSyncedLyrics(enable)
            MusicChoice.CONTINUE -> AppSettings.setAutoplay(enable)
            MusicChoice.LOCAL -> save { session.updateChoice(PERSONAL_LIBRARY,local,enable) }
            MusicChoice.PREVIEW -> save { session.updateChoice(AUDIO_PLAYBACK,apple,enable) }
            else -> save { session.setFeature(features.getValue(c),enable) }
        }
    }
    MusicExperienceContent(initial,selected,flip,onBack,available,routes.values.toList(),
        padding=contentPadding,onNavigate={ label ->
            val target=when(label){
                "Aparência das letras" -> SettingsSection.LYRICS to MusicPanel.LYRICS
                "Opções de download" -> SettingsSection.DOWNLOADS to MusicPanel.LIBRARY
                "Preferências de reprodução" -> SettingsSection.PLAYBACK to MusicPanel.LIBRARY
                "Scrobbling" -> SettingsSection.ACCOUNT to MusicPanel.STATS
                else -> null
            }
            if(target!=null)onSettings(target.first,target.second)
            target!=null
        }) { label,back ->
        val capability=priorityLabels.entries.firstOrNull{it.value==label}?.key
        if(capability!=null) {
            val rows=ordered(capability)
            Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
                .padding(bottom=contentPadding.calculateBottomPadding()+24.dp)){
                MusicExperienceHeader(label,back)
                if(rows.size<2 || MusicChoice.AUTO in selected) {
                    Text("Não há prioridades para ajustar.",Modifier.padding(20.dp))
                } else SettingsGroup(topSpacing=10.dp,footer="Toque em uma fonte para movê-la ao topo.") {
                    rows.forEachIndexed{i,row->
                        if(i>0)HorizontalDivider(Modifier.padding(start=ROW_INSET),thickness=0.5.dp)
                        SettingsRow(title=row.displayName,reserveIconSpace=false,enabled=!saving,
                            onClick={save {
                                session.prioritize(capability,row.key).also { committed ->
                                    if(committed) publishCompatibility(capability)
                                }
                            }},
                            trailing={Text((i+1).toString()+"º",color=appleMusicKeyColor())})
                    }
                }
            }
        } else {
            val tab=when(label){
                "Servidores próprios" -> ProviderSettingsTab.AUDIO_AND_EXTENSIONS
                "Fontes de download" -> ProviderSettingsTab.DOWNLOADS
                else -> ProviderSettingsTab.CATALOG
            }
            ProvidersScreen(contentPadding,back,onEditSource,onEditWebDav,onEditSmb,onConfirmJioSaavn,
                initialTab=tab,indexAccount=label=="Aria Index",experiencePage=label)
        }
    }
}
