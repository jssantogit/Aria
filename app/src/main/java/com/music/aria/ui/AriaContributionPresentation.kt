package com.music.aria.ui

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.aria.data.model.SearchFilter
import com.music.aria.data.providers.ProviderRuntime
import com.music.aria.data.catalog.metadata.VerifiedReferenceGroup
import com.music.aria.data.providers.CatalogSearchKind
import com.music.aria.data.settings.AppSettings
import com.music.aria.ui.screens.NativeCatalogSearchSupplement
import com.music.aria.ui.screens.NativeCatalogSearchUiRow
import kotlinx.coroutines.flow.collect

internal data class AriaContributionPresentation(
    val supplement:NativeCatalogSearchSupplement?,
    val detail:AriaContributionUiSession.DetailView?,
    val artistProof:VerifiedReferenceGroup?=null,
)

/** Collect independently of the legacy search priority. A real committed
 * search is the only trigger, and returned metadata is consumed by the
 * existing catalog list. Preserve the user's durable capability choices. */
@Composable internal fun collectAriaContributionPresentation(
    session:AriaContributionUiSession,active:Boolean,query:String,filter:SearchFilter,committed:Boolean,
    editorialSurface:String?=null,
):AriaContributionPresentation {
    val policy=ProviderRuntime.state?.collectAsStateWithLifecycle()?.value
    val state by session.search.collectAsStateWithLifecycle()
    val detail by session.detail.collectAsStateWithLifecycle()
    var credentialEpoch by remember{mutableIntStateOf(0)}
    LaunchedEffect(session){
        AppSettings.spotifySpdcToken.collect {
            // The token stays inside the existing account infrastructure.
            // Any account replacement invalidates native cached snapshots.
            ProviderRuntime.authorityOrNull()?.refreshCatalogAccountReadiness()
            session.clear();credentialEpoch++
        }
    }
    LaunchedEffect(active,query,filter,committed,policy,credentialEpoch,editorialSurface){
        if(active&&committed){
            val kinds=when(filter){
                SearchFilter.ALL->CatalogSearchKind.entries.toSet()
                SearchFilter.ARTISTS->setOf(CatalogSearchKind.ARTIST)
                SearchFilter.ALBUMS->setOf(CatalogSearchKind.ALBUM)
                SearchFilter.SONGS->setOf(CatalogSearchKind.TRACK)
                SearchFilter.PLAYLISTS->if(ariaOwnArtistIntent(query)!=null)setOf(CatalogSearchKind.ARTIST)else emptySet()
                else->emptySet()
            }
            session.start(if(filter==SearchFilter.PLAYLISTS)ariaOwnArtistIntent(query).orEmpty()else query,kinds)
        }else session.leaveSearch(editorialSurface)
    }
    val supplement=if(active&&committed&&query.isNotBlank()&&filter!=SearchFilter.PLAYLISTS){
        val matching=state.query==query.trim()
        val visible=if(matching)session.visibleVerifiedRows()else emptyList()
        NativeCatalogSearchSupplement(
            rows=visible.take(state.visibleLimit).mapNotNull{r->
                session.cardKey(r)?.let{key->NativeCatalogSearchUiRow(key,r.title,
                    if(r.identity.kind==CatalogSearchKind.ARTIST)"Artista" else r.subtitle.orEmpty(),
                    r.artworkUrl,r.identity.kind==CatalogSearchKind.ARTIST,
                    cover={modifier-> VerifiedSearchCover(r,modifier) })}
            },hasMore=matching&&state.hasMore,loading=!matching||state.loading,onOpen=session::open,onLoadMore=session::more,
        )
    }else null
    val artistProof=if(active&&committed&&filter in setOf(SearchFilter.ALL,SearchFilter.PLAYLISTS)&&!state.loading)
        ariaOwnArtistIntent(query)?.let(session::exactVerifiedArtist) else null
    return AriaContributionPresentation(supplement,detail?.takeIf{d->
        if(d.origin==null)active&&committed else !active&&d.origin==editorialSurface
    },artistProof)
}
