package com.music.aria
import com.music.aria.data.catalog.metadata.AriaPagedCatalogPage
import com.music.aria.data.catalog.metadata.AriaPagedCursor
import com.music.aria.data.model.*
import com.music.aria.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
class AriaPagedGenreUiTest{
    private fun row(id:String,title:String)=buildJsonObject{put("id",id);put("title",title);put("credit","Artist");put("duration_ms",12345);put("evidence","joint_snapshot_candidate")}
    @Test fun pagesPreserveProviderCardsAndDedup(){
        val route="genre:11111111-1111-1111-1111-111111111111:tracks"
        val first=AriaPagedCatalogPage(listOf(row("11111111-1111-1111-1111-111111111111","Indexed")),2,AriaPagedCursor("v",route,1))
        val module=appendAriaPagedModule(null,route,"tracks",first)!!
        val base=HomeShelf("Músicas do estilo",listOf(ShelfItem("Native","Artist",null,null,"apple_music_web:br:song:1")),catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        val merged=ariaPagedGenreShelves(listOf(base),listOf(module)).single()
        assertEquals(listOf("Native","Indexed"),merged.items.map{it.title})
        assertEquals(ARIA_PAGED_MODULE_PREFIX+"group:tracks",merged.moreBrowseId)
        val second=AriaPagedCatalogPage(listOf(row("22222222-2222-2222-2222-222222222222","Next")),2,null)
        assertEquals(2,appendAriaPagedModule(module,route,"tracks",second)!!.rows.size)
        assertNull(appendAriaPagedModule(module,route,"tracks",first.copy(next=null)))
    }
    @Test fun immutableModuleReusesCardsAndRetainsExactActionIdentity(){
        val route="genre/example/tracks"
        val first=AriaPagedCatalogPage(listOf(row("11111111-1111-1111-1111-111111111111","Indexed")),2,AriaPagedCursor("v",route,1))
        val module=appendAriaPagedModule(null,route,"tracks",first)!!
        assertSame(module.cards,module.cards)
        val card=module.cards.single()
        val original=module.rows.single()
        assertEquals(original,module.canonicalRow(card))
        assertNull(module.canonicalRow(card.copy(title="Different")))
        assertTrue(module.contains(original))
        assertFalse(module.contains(original.copy(title="Different")))
        assertNull(appendAriaPagedModule(module,route,"tracks",first.copy(next=null)))
        val second=AriaPagedCatalogPage(listOf(row("22222222-2222-2222-2222-222222222222","Next")),2,null)
        assertEquals(listOf("Indexed","Next"),appendAriaPagedModule(module,route,"tracks",second)!!.cards.map{it.title})
    }
    @Test fun deduplicationCannotExhaustAVisiblePageWhileSourceCursorRemains(){
        assertTrue(ariaGenreRequiresFetch(5,40,true))
        assertTrue(ariaGenreRequiresFetch(39,40,true))
        assertFalse(ariaGenreRequiresFetch(40,40,true))
        assertFalse(ariaGenreRequiresFetch(5,40,false))
    }
    @Test fun twentyVisibleItemsWhileTransportRetainsFifty(){
        val route="genre:11111111-1111-1111-1111-111111111111:tracks"
        val first=AriaPagedCatalogPage((1..50).map{row(java.util.UUID(0,it.toLong()).toString(),"Index $it")},55,AriaPagedCursor("v",route,1))
        val m=appendAriaPagedModule(null,route,"tracks",first)!!
        assertEquals(50,m.rows.size)
        assertEquals(20,ariaPagedGenreShelves(emptyList(),listOf(m)).single().items.size)
        val second=m.copy(visibleLimit=ariaAdvanceVisibleLimit(m.visibleLimit))
        assertEquals(40,ariaPagedGenreShelves(emptyList(),listOf(second)).single().items.size)
        val tail=AriaPagedCatalogPage((51..55).map{row(java.util.UUID(0,it.toLong()).toString(),"Index $it")},55,null)
        val end=appendAriaPagedModule(second,route,"tracks",tail)!!.copy(visibleLimit=ariaAdvanceVisibleLimit(second.visibleLimit))
        assertEquals(55,ariaPagedGenreShelves(emptyList(),listOf(end)).single().items.size)
        assertFalse(ariaPagedGenreHasMore(emptyList(),end))
        val native=HomeShelf("Músicas do estilo",(1..80).map{ShelfItem("Native $it","Artist",null,null,"apple_music_web:br:song:$it")},catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        assertTrue(ariaPagedGenreHasMore(listOf(native),end))
        assertEquals(60,ariaPagedGenreShelves(listOf(native),listOf(end)).single().items.size)
    }
    @Test fun contextualAndNativeTitleCandidatesAreNotDirectMembership(){
        val route="genre/example/related_releases"
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val source=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Context");put("credit","Artist");put("evidence","official_tagged_release_context")
        }
        val m=appendAriaPagedModule(null,route,"related_releases",AriaPagedCatalogPage(listOf(source),1,null))!!
        val shelf=ariaPagedGenreShelves(emptyList(),listOf(m)).single()
        assertEquals(CatalogShelfRole.GENRE_DISCOVERY,shelf.catalogRole)
        assertEquals("",shelf.subtitle)
        assertNull(ariaPagedCatalogRow("related_artists",source))
        val native=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","discogs_artist_title_key");put("artist_id","42");put("title_key","same title")})
            put("title","Same title");put("credit","Artist");put("representative_release",100L)
            put("evidence","native_title_key_context_not_recording_identity");put("possible_mb_recording",id)
        }
        val nm=appendAriaPagedModule(null,"genre/example/discogs_titles","discogs_titles",AriaPagedCatalogPage(listOf(native),1,null))!!
        assertTrue(nm.rows.isEmpty())
        val item=nm.nativeRows.single()
        assertEquals(100L,item.release!!.releaseId)
        assertTrue(item.card.browseId!!.startsWith(ARIA_NATIVE_GENRE_PREFIX))
        assertNull(item.card.videoId)
        assertEquals(CatalogShelfRole.GENRE_DISCOVERY,ariaPagedGenreShelves(emptyList(),listOf(nm)).single().catalogRole)
        assertNull(ariaNativeGenreItem("discogs_titles",source))
    }
    @Test fun globalCatalogIsIndependentOfGenreTaxonomy(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val row=buildJsonObject{put("identity",buildJsonObject{put("namespace","musicbrainz_release");put("id",id)});put("title","Official edition");put("group_mbid",id)}
        val m=appendAriaPagedModule(null,"catalog/official_editions","official_editions",AriaPagedCatalogPage(listOf(row),1,null))!!
        assertEquals(com.music.aria.ui.screens.CanonicalSearchKind.RELEASE,m.rows.single().kind)
        assertEquals(id,m.rows.single().coverGroupMbid)
        assertEquals("Edições",ariaPagedGenreShelves(emptyList(),listOf(m)).single().title)
        assertFalse(ariaGlobalCatalogGenre.rootEligible)
        assertEquals(ARIA_GLOBAL_CATALOG_TILE,ariaGlobalCatalogCard.browseId)
        val native=buildJsonObject{put("identity",buildJsonObject{put("namespace","discogs_artist");put("id","99")});put("title","Native artist");put("evidence","native_source_entity")}
        val artist=ariaNativeGenreItem("discogs_artists",native)!!
        assertEquals(99L,artist.artist!!.artistId);assertNull(artist.release);assertNull(artist.card.videoId)
    }
    @Test fun neutralMacroOrderAndOriginalRolePreserved(){
        fun shelf(title:String,role:CatalogShelfRole,id:String)=HomeShelf(title,listOf(ShelfItem(title,"",null,null,id)),catalogRole=role)
        val community=shelf("Last.fm · Em alta",CatalogShelfRole.GENRE_COMMUNITY_SONGS,"catalog:recording:ranked")
        val base=listOf(community,shelf("Discogs · Álbuns",CatalogShelfRole.GENRE_ALBUMS,"album"),shelf("Apple Music Lançamentos",CatalogShelfRole.GENRE_RELEASES,"recent"),shelf("Artistas que amamos",CatalogShelfRole.GENRE_FEATURED_ARTISTS,"artist"),shelf("Playlists",CatalogShelfRole.GENRE_PLAYLISTS,"playlist"),shelf("Essenciais",CatalogShelfRole.GENRE_ESSENTIAL_ALBUMS,"essential"),shelf("Singles",CatalogShelfRole.GENRE_SINGLES_EPS,"single"))
        val first=AriaPagedCatalogPage(listOf(row("11111111-1111-1111-1111-111111111111","Song")),1,null)
        val direct=appendAriaPagedModule(null,"genre/example/tracks","tracks",first)!!
        val context=appendAriaPagedModule(null,"genre/example/related_artists","related_artists",first.copy(rows=listOf(JsonObject(row("22222222-2222-2222-2222-222222222222","Related")+("evidence" to JsonPrimitive("solo_artist_discography_context"))))))!!
        val display=ariaPagedGenreShelves(base,listOf(direct,context))
        assertEquals(listOf("Lançamentos","Artistas","Álbuns","Singles e EPs","Essenciais","Playlists","Faixas","Para descobrir"),display.map{it.title})
        assertEquals(community,ariaGenreOriginalShelf(base,display[6],community.items.single()))
        assertEquals(CatalogShelfRole.GENRE_COMMUNITY_SONGS,ariaGenreNativePagingRole(base,display[6].catalogRole!!,setOf(CatalogShelfRole.GENRE_COMMUNITY_SONGS)))
        assertFalse(display.any{it.title.contains("Discogs")||it.title.contains("Apple Music")})
    }
    @Test fun allComplementaryStreamsShareOneNeutralShelfAndOneVisibleWindow(){
        val a=JsonObject(row("11111111-1111-1111-1111-111111111111","Related")+("evidence" to JsonPrimitive("official_tagged_release_context")))
        val b=JsonObject(row("22222222-2222-2222-2222-222222222222","Related artist")+("evidence" to JsonPrimitive("solo_artist_discography_context")))
        val native=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","discogs_artist_title_key");put("artist_id","42");put("title_key","same")})
            put("title","Native title");put("representative_release",100L);put("evidence","native_title_key_context_not_recording_identity")
        }
        val modules=listOf(
            appendAriaPagedModule(null,"genre/example/related_releases","related_releases",AriaPagedCatalogPage(listOf(a),1,null))!!,
            appendAriaPagedModule(null,"genre/example/related_artists","related_artists",AriaPagedCatalogPage(listOf(b),1,null))!!,
            appendAriaPagedModule(null,"genre/example/discogs_titles","discogs_titles",AriaPagedCatalogPage(listOf(native),1,null))!!,
        )
        val shelf=ariaPagedGenreShelves(emptyList(),modules).single()
        assertEquals("Para descobrir",shelf.title);assertEquals(3,shelf.items.size)
        val nativeOnly=HomeShelf("Lançamentos",List(55){ShelfItem("Release $it","",null,null,"release:$it")},catalogRole=CatalogShelfRole.GENRE_RELEASES)
        assertEquals(20,ariaPagedGenreShelves(listOf(nativeOnly),emptyList()).single().items.size)
        assertEquals(40,ariaPagedGenreShelves(listOf(nativeOnly),emptyList(),mapOf("launch" to 40)).single().items.size)
    }
    @Test fun mixedSourceContinuationRetainsPublishedPrefixAndStableShelfRole(){
        val route="genre/example/tracks"
        val first=AriaPagedCatalogPage((1..50).map{row(java.util.UUID(0,it.toLong()).toString(),"Index $it")},50,null)
        val module=appendAriaPagedModule(null,route,"tracks",first)!!
        val shared=ariaPagedShelfCard(module.rows.first())
        fun native(n:Int)=HomeShelf("Native tracks",listOf(shared)+
            (2..n).map{ShelfItem("Index 1","Artist",null,null,"apple_music_web:br:song:$it")},
            catalogRole=CatalogShelfRole.GENRE_COMMUNITY_SONGS)
        val base=ariaPagedGenreShelves(listOf(native(2)),emptyList()).single()
        val initial=ariaPagedGenreShelves(listOf(native(2)),listOf(module)).single()
        assertEquals(base.catalogRole,initial.catalogRole)
        assertEquals(20,initial.items.size)
        val prefix=ariaGenreVisiblePrefix(listOf(initial))
        val expanded=ariaPagedGenreShelves(listOf(native(22)),listOf(module),mapOf("tracks" to 40),prefix).single()
        assertEquals(initial.items.map{it.browseId},expanded.items.take(20).map{it.browseId})
        assertEquals(40,expanded.items.size)
        assertEquals(40,expanded.items.map{it.browseId}.distinct().size)
        assertEquals(1,expanded.items.count{it.browseId==shared.browseId})
        assertTrue(expanded.items.count{it.title=="Index 1"}>1)
        // A new screen/generation gets a fresh weave and no old cursor order.
        val fresh=ariaPagedGenreShelves(listOf(native(22)),listOf(module)).single()
        assertNotEquals(initial.items.map{it.browseId},fresh.items.map{it.browseId})
        // Removed native items are not kept by the prefix.
        val removed=ariaPagedGenreShelves(emptyList(),listOf(module),visiblePrefix=prefix).single()
        assertTrue(removed.items.none{it.browseId?.startsWith("apple_music_web:")==true})
    }
    @Test fun sparseSubgenreDoesNotInventLaunches(){
        val m=appendAriaPagedModule(null,"genre/example/albums","albums",
            AriaPagedCatalogPage(listOf(row("11111111-1111-1111-1111-111111111111","Known album")),1,null))!!
        val relationships=HomeShelf("Subgêneros",listOf(ShelfItem("Child","",null,null,"child")),catalogRole=CatalogShelfRole.GENRE_RELATIONS)
        val sparse=ariaPagedGenreShelves(listOf(relationships),listOf(m))
        assertEquals(listOf("Álbuns","Subgêneros"),sparse.map{it.title})
        val confirmed=HomeShelf("Novos",listOf(ShelfItem("Confirmed release","",null,null,"release:1")),catalogRole=CatalogShelfRole.GENRE_RELEASES)
        assertEquals(listOf("Lançamentos","Álbuns","Subgêneros"),ariaPagedGenreShelves(listOf(relationships,confirmed),listOf(m)).map{it.title})
    }
    @Test fun editorialTypesRemainIndependentAndNoVideoOrUntypedShelfLeaks(){
        fun s(title:String,role:CatalogShelfRole,id:String)=HomeShelf(title,listOf(ShelfItem(title,"",null,null,id)),catalogRole=role)
        val shelves=listOf(
            s("Outros lançamentos",CatalogShelfRole.GENRE_OTHER_RELEASES,"unknown"),
            s("Vídeos",CatalogShelfRole.GENRE_INDEX_VIDEOS,"video"),
            s("Em breve",CatalogShelfRole.GENRE_COMING_SOON,"future"),
            s("Lançamentos",CatalogShelfRole.GENRE_RELEASES,"recent"),
            s("Música ao vivo",CatalogShelfRole.GENRE_LIVE_ALBUMS,"live"),
            s("Álbuns",CatalogShelfRole.GENRE_ALBUMS,"album"),
            s("Sucessos por ano",CatalogShelfRole.GENRE_YEAR_HITS,"apple_music_web:br:playlist:pl.123"),
            s("Setlists",CatalogShelfRole.GENRE_SETLISTS,"apple_music_web:br:playlist:pl.456"),
            s("Faixas em destaque",CatalogShelfRole.GENRE_FEATURED_SONGS,"apple_music_web:br:song:123"),
            s("Estações",CatalogShelfRole.GENRE_STATIONS,"apple_music_web:br:station:ra.123"),
            s("Subgêneros",CatalogShelfRole.GENRE_RELATIONS,"subgenre"))
        val display=ariaPagedGenreShelves(shelves,emptyList())
        assertEquals(listOf("Lançamentos","Álbuns","Playlists","Estações","Faixas","Ao vivo","Em breve","Subgêneros"),display.map{it.title})
        assertEquals(2,display.single{it.title=="Playlists"}.items.size)
        assertEquals(CatalogShelfRole.GENRE_YEAR_HITS,ariaGenreNativePagingRole(shelves,CatalogShelfRole.GENRE_PLAYLISTS,setOf(CatalogShelfRole.GENRE_YEAR_HITS)))
    }

    @Test fun editorialReleaseFormsRequireIdentityEvidenceAndKeepIndependentShelves(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        fun release(kind:String,ns:String="musicbrainz_release_group")=buildJsonObject{
            put("identity",buildJsonObject{put("namespace",ns);put("id",id)})
            put("title","Example");put("editorial_form",kind);put("first_year",2026);put("first_month",12);put("first_day",15)
        }
        val kinds=listOf("launches","editorial_albums","editorial_singles_eps","compilations","live","remixes","reissues")
        val rows=kinds.map{kind->
            val row=release(kind,if(kind=="reissues")"musicbrainz_release" else "musicbrainz_release_group")
            appendAriaPagedModule(null,"genre/example/"+kind,kind,AriaPagedCatalogPage(listOf(row),1,null))!!
        }
        assertEquals(listOf("Lançamentos","Álbuns","Singles e EPs","Coletâneas","Ao vivo","Remixes","Reedições"),ariaPagedGenreShelves(emptyList(),rows).map{it.title})
        assertEquals("2026-12-15",rows.first().rows.single().releaseDate)
        assertEquals(com.music.aria.ui.screens.CanonicalSearchKind.RELEASE,rows.last().rows.single().kind)
        assertNull(ariaPagedCatalogRow("reissues",release("reissues")))
        assertNull(ariaPagedCatalogRow("live",release("remixes")))
        assertNull(ariaPagedCatalogRow("launches",JsonObject(release("launches").filterKeys{it!="first_day"})))
    }

    @Test fun artistPlaylistsStayReachableAndNativeDuplicatesUseUniqueCount(){
        val cards=(1..25).map{ShelfItem("Artist $it: essenciais","",null,null,"apple_music_web:br:playlist:pl.$it")}
        val base=listOf(HomeShelf("Playlists de artistas",cards,catalogRole=CatalogShelfRole.GENRE_ARTIST_PLAYLISTS),
            HomeShelf("Sucessos por ano",cards,catalogRole=CatalogShelfRole.GENRE_YEAR_HITS))
        val shown=ariaPagedGenreShelves(base,emptyList())
        assertEquals(listOf("Playlists"),shown.map{it.title})
        assertEquals(25,ariaGenreNativeUniqueCount(base,CatalogShelfRole.GENRE_PLAYLISTS))
        assertTrue(ariaGenreRequiresFetch(ariaGenreNativeUniqueCount(base,CatalogShelfRole.GENRE_PLAYLISTS),40,true))
    }
    @Test fun discoveryIgnoresOnlyVisibleOverlapAndKeepsCommittedPrefix(){
        val cards=(1..50).map{ShelfItem("Song $it","Artist",null,null,"apple_music_web:br:song:$it")}
        val base=listOf(HomeShelf("Faixas",cards,catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS),
            HomeShelf("Para descobrir",cards,catalogRole=CatalogShelfRole.GENRE_DISCOVERY))
        val first=ariaPagedGenreShelves(base,emptyList())
        val discover=first.single{it.catalogRole==CatalogShelfRole.GENRE_DISCOVERY}
        assertEquals(cards.subList(20,40),discover.items)
        val later=ariaPagedGenreShelves(base,emptyList(),mapOf("tracks" to 40),ariaGenreVisiblePrefix(first))
        assertEquals(discover.items,later.single{it.catalogRole==CatalogShelfRole.GENRE_DISCOVERY}.items)
    }
    @Test fun launchAndUpcomingUseActualDatesBeforeSourceOrder(){
        val old=ShelfItem("Old","Artist",null,null,"album:1",catalogReleaseDate="2026-12-01")
        val latest=old.copy(title="New",browseId="album:2",catalogReleaseDate="2026-12-26")
        val later=old.copy(title="Later",browseId="album:3",catalogReleaseDate="2027-02-10")
        val soon=old.copy(title="Soon",browseId="album:4",catalogReleaseDate="2027-01-10")
        val result=ariaPagedGenreShelves(listOf(HomeShelf("Lançamentos",listOf(old,latest),catalogRole=CatalogShelfRole.GENRE_RELEASES),
            HomeShelf("Em breve",listOf(later,soon),catalogRole=CatalogShelfRole.GENRE_COMING_SOON)),emptyList())
        assertEquals(listOf(latest,old),result[0].items)
        assertEquals(listOf(soon,later),result[1].items)
    }
    @Test fun compactSignedHintRejectsForeignSubjectAndWrongEditionWithoutDroppingRow(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val other="49204a7a-ed85-407a-828f-6fd46f1d8127"
        fun track(subject:String)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Track");put("credit","Artist")
            put("artwork_identity_hint",buildJsonObject{
                put("scope","source_identity_hint_v1");put("namespace","musicbrainz_recording");put("id",subject)
                put("isrcs",JsonArray(listOf(JsonPrimitive("USABC2612345"))))
            })
        }
        val card=ariaPagedShelfCard(ariaPagedCatalogRow("tracks",track(id))!!)
        assertEquals(listOf("USABC2612345"),card.catalogArtworkIdentityHint!!.isrcs)
        assertNull(ariaPagedCatalogRow("tracks",track(other))!!.artworkIdentityHint)
        val release=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_release");put("id",id)})
            put("title","Album");put("credit","Artist")
            put("artwork_identity_hint",buildJsonObject{
                put("scope","source_identity_hint_v1");put("namespace","musicbrainz_release");put("id",id)
                put("editions",JsonArray(listOf(buildJsonObject{
                    put("edition_id",other);put("gtin","00036000291452");put("title","Other edition");put("credit","Artist")
                })))
            })
        }
        assertNull(ariaPagedCatalogRow("official_editions",release)!!.artworkIdentityHint)
    }
    @Test fun initialReadsPrioritizeEditorialLaunchesAndArtistsWithoutLosingKinds(){
        val editorial=ariaGenreInitialKinds(global=false,editorial=true)
        assertEquals(listOf("launches","artists","editorial_albums"),editorial.take(3))
        assertEquals(12,editorial.distinct().size)
        assertTrue(editorial.containsAll(listOf("tracks","related_artists","reissues","compilations","live","remixes")))
        assertEquals("artists",ariaGenreInitialKinds(global=false,editorial=false).first())
        assertEquals(listOf("artists","release_groups"),ariaGenreInitialKinds(global=true,editorial=false).take(2))
    }
    @Test fun discogsNativeFormatsRequirePositiveEvidenceAndStaySeparateFromMbid(){
        fun row(form:String,positive:Boolean)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","discogs_release");put("id","123")})
            put("title","Same album");put("evidence","native_release_context");put("editorial_form",form)
            if(positive)put("format_evidence","discogs_explicit_format_description")
        }
        val admitted=ariaNativeGenreItem("discogs_reissues",row("discogs_reissues",true))!!
        assertEquals(123L,admitted.release!!.releaseId)
        assertNull(ariaNativeGenreItem("discogs_reissues",row("discogs_compilations",true)))
        assertNull(ariaNativeGenreItem("discogs_reissues",row("discogs_reissues",false)))
        assertFalse(ariaGenreInitialKinds(false,true,false).contains("discogs_reissues"))
        assertTrue(ariaGenreInitialKinds(false,true,true).contains("discogs_reissues"))
        assertFalse(ariaGenreInitialKinds(true,true,true).contains("discogs_reissues"))
    }
    @Test fun recordingDuplicateNeedsUniqueSignedCodeExactVersionAndCurrentNativeUrl(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val mb=ShelfItem("Example","Artist",null,null,"catalog:RECORDING:$id",recordingDurationMs=90_000,
            catalogArtworkIdentityHint=CatalogArtworkIdentityHint("musicbrainz_recording",id,isrcs=listOf("USABC2612345")))
        val native=ShelfItem("Example","Artist",null,null,"apple_music_web:br:song:123",
            appleStoreUrl="https://music.apple.com/br/album/album/456?i=123",recordingDurationMs=90_500,recordingIsrc="USABC2612345")
        assertEquals(listOf(native),ariaDeduplicateProvenRecordings(listOf(mb,native)))
        assertEquals(listOf(mb),ariaDeduplicateProvenRecordings(listOf(mb,native),listOf(mb.browseId!!)))
        assertEquals(2,ariaDeduplicateProvenRecordings(listOf(mb,native.copy(title="Example (Live)"))).size)
        assertEquals(2,ariaDeduplicateProvenRecordings(listOf(mb,native.copy(recordingDurationMs=150_000))).size)
        assertEquals(2,ariaDeduplicateProvenRecordings(listOf(mb,native.copy(appleStoreUrl=null))).size)
        assertEquals(2,ariaDeduplicateProvenRecordings(listOf(mb.copy(catalogArtworkIdentityHint=null),native)).size)
        val other=native.copy(browseId="apple_music_web:br:song:124",appleStoreUrl="https://music.apple.com/br/album/album/456?i=124")
        assertEquals(3,ariaDeduplicateProvenRecordings(listOf(mb,native,other)).size)
    }
    @Test fun recordingAlbumArtworkNeedsExactSignedOccurrenceAndNeverChangesAction(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val edition="49204a7a-ed85-407a-828f-6fd46f1d8127"
        fun track(subject:String,credit:String,proof:String,withIsrc:Boolean=false)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Track");put("credit","Artist")
            put("artwork_identity_hint",buildJsonObject{
                put("scope","source_identity_hint_v1");put("namespace","musicbrainz_recording");put("id",id)
                if(withIsrc)put("isrcs",JsonArray(listOf(JsonPrimitive("USABC2612345"))))
                put("recording_album",buildJsonObject{
                    put("recording_id",subject);put("evidence",proof)
                    put("edition_id",edition);put("gtin","00036000291452");put("title","Exact Album");put("credit",credit)
                })
            })
        }
        val positive="official_track_in_unique_gtin_edition_same_credit"
        fun card(subject:String,credit:String,proof:String,withIsrc:Boolean=false)=
            ariaPagedShelfCard(ariaPagedCatalogRow("tracks",track(subject,credit,proof,withIsrc))!!)
        val admitted=card(id,"Artist",positive)
        assertEquals("catalog:RECORDING:$id",admitted.browseId)
        assertEquals(edition,admitted.recordingArtworkReleaseMbid)
        assertNull(readAriaEmbeddedArtworkEvidence(admitted))
        val album=readAriaEmbeddedRecordingAlbumEvidence(admitted)!!
        assertEquals("Exact Album",album.title)
        assertEquals(setOf("00036000291452"),album.barcodes)
        assertEquals(emptySet<String>(),album.isrcs)
        assertTrue(album.signedStrong)
        assertNull(readAriaEmbeddedRecordingAlbumEvidence(card(edition,"Artist",positive)))
        assertNull(readAriaEmbeddedRecordingAlbumEvidence(card(id,"Other Artist",positive)))
        assertNull(card(id,"Other Artist",positive).recordingArtworkReleaseMbid)
        assertNull(readAriaEmbeddedRecordingAlbumEvidence(card(id,"Artist","inferred")))
        val validIsrc=card(edition,"Artist",positive,true)
        assertNotNull(readAriaEmbeddedArtworkEvidence(validIsrc))
        assertNull(validIsrc.recordingArtworkReleaseMbid)
        assertNull(ariaPagedCatalogRow("videos",track(id,"Artist",positive))!!.artworkIdentityHint)
    }
    @Test fun caaRecordingCandidateOnlyNominatesExactEditionForLiveVerification(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val edition="49204a7a-ed85-407a-828f-6fd46f1d8127"
        val albumEdition="49204a7a-ed85-407a-828f-6fd46f1d8128"
        val proof="official_recording_occurrence_caa_front_type_candidate"
        fun raw(subject:String,credit:String,evidence:String)=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Track");put("credit","Artist")
            put("artwork_identity_hint",buildJsonObject{
                put("scope","source_identity_hint_v1");put("namespace","musicbrainz_recording");put("id",id)
                put("recording_caa",buildJsonObject{
                    put("recording_id",subject);put("evidence",evidence);put("edition_id",edition);put("credit",credit)
                })
                put("recording_album",buildJsonObject{
                    put("recording_id",id);put("evidence","official_track_in_unique_gtin_edition_same_credit")
                    put("edition_id",albumEdition);put("gtin","00036000291452");put("title","Album");put("credit","Artist")
                })
            })
        }
        fun card(subject:String,credit:String,evidence:String)=ariaPagedShelfCard(ariaPagedCatalogRow("tracks",raw(subject,credit,evidence))!!)
        val exact=card(id,"Artist",proof)
        assertEquals("catalog:RECORDING:$id",exact.browseId)
        assertEquals(edition,exact.recordingArtworkReleaseMbid)
        assertNull(exact.thumbnailUrl)
        assertEquals(setOf("00036000291452"),readAriaEmbeddedRecordingAlbumEvidence(exact)!!.barcodes)
        assertEquals(albumEdition,card(edition,"Artist",proof).recordingArtworkReleaseMbid)
        assertEquals(albumEdition,card(id,"Wrong credit",proof).recordingArtworkReleaseMbid)
        assertEquals(albumEdition,card(id,"Artist","guessed").recordingArtworkReleaseMbid)
    }
    @Test fun approvedOrderingAndUnactionableRowsDoNotCreateSections(){
        val invalid=HomeShelf("Artistas",listOf(ShelfItem("No action","Artist",null,null,null)),catalogRole=CatalogShelfRole.GENRE_FEATURED_ARTISTS)
        val valid=HomeShelf("Faixas",listOf(ShelfItem("Track","Artist",null,null,"apple_music_web:br:song:1")),catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        assertEquals(listOf("Faixas"),ariaPagedGenreShelves(listOf(invalid,valid),emptyList()).map{it.title})
    }

    @Test fun subgenreNavigationStaysLastAndDeduplicatesOnlyCurrentExactRoutes(){
        val child=ShelfItem("Child","",null,null,"catalog:GENRE:child")
        val sibling=child.copy(browseId="catalog:GENRE:sibling")
        val a=HomeShelf("Subgêneros",listOf(child,child.copy(browseId=null)),catalogRole=CatalogShelfRole.GENRE_RELATIONS)
        val b=a.copy(items=listOf(child.copy(title="Alias"),sibling))
        val tracks=HomeShelf("Faixas",listOf(ShelfItem("Track","",null,null,"apple_music_web:br:song:1")),
            catalogRole=CatalogShelfRole.GENRE_STYLE_SONGS)
        val combined=ariaPagedGenreShelves(listOf(a,tracks,b,a),emptyList())
        assertEquals("Faixas",combined.first().title)
        assertEquals(listOf(child,sibling),combined.drop(1).flatMap{it.items})
        val switched=ariaPagedGenreShelves(listOf(b),emptyList())
        assertEquals(b.items,switched.single().items)
        assertTrue(ariaPagedGenreShelves(listOf(a.copy(items=listOf(child.copy(browseId=" ")))),emptyList()).isEmpty())
    }
}
