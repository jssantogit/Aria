package com.music.aria

import com.music.aria.ui.*
import com.music.aria.ui.screens.*
import com.music.aria.data.model.UiState
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AriaStaticSearchUiTest{
    @Test fun foldedTitlePreservesLettersMarksNumbersAndSymbols(){
        assertEquals("newjeans get up",ariaStaticKeyFromFolded("  newjeans — get up! "))
        assertEquals("straße β 𝄞 2",ariaStaticKeyFromFolded("straße β / 𝄞: 2"))
        assertEquals("é e\u0301",ariaStaticKeyFromFolded("é—e\u0301"))
        assertEquals("",ariaStaticKeyFromFolded("!!!"))
    }
    @Test fun lookupMetadataNeverGrantsPlaybackAndNativeEvidenceWins(){
        val id="49204a7a-ed85-407a-828f-6fd46f1d8126"
        val recording=buildJsonObject{
            put("identity",buildJsonObject{put("namespace","musicbrainz_recording");put("id",id)})
            put("title","Get Up");put("credit","NewJeans");put("is_video",false);put("duration_ms",36000)
            put("credited_artist_ids",buildJsonArray{add(JsonPrimitive(id))})
        }
        val indexed=ariaStaticSearchRow("title",recording)!!
        assertFalse(indexed.hasCatalogedAsset);assertFalse(indexed.hasVerifiedLocalAsset)
        assertEquals(listOf(id),indexed.artistCreditMbids)
        val native=indexed.copy(hasCatalogedAsset=true,artworkUri="verified")
        val result=ariaStaticMergeSearch(UiState.Success(listOf(native)),listOf(indexed)) as UiState.Success<List<CanonicalCatalogSearchRow>>
        assertEquals(listOf(native),result.data)
        assertNull(ariaStaticSearchRow("title",JsonObject(recording+("is_video" to JsonPrimitive(true)))))
    }
}
