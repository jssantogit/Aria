package com.music.aria.download

import org.junit.Assert.*
import org.junit.Test

class A4CurrentLocalAssetProofTest {
    @Test fun historicalOrUnverifiedUriDoesNotClaimCurrentPlayableAsset() {
        var opened=false
        assertFalse(A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
            "local-mediastore","content://media/external/audio/media/42") { opened })
        assertFalse(opened)
    }

    @Test fun currentReadableMediaStoreAudioIsEligibleToBlockDuplicate() {
        assertTrue(A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
            "local-mediastore","content://media/external/audio/media/42") { true })
    }

    @Test fun nonLibraryOrNonMediaStoreEvidenceCannotBlock() {
        assertFalse(A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
            "verified-provider:apple_music_web",
            "content://media/external/audio/media/42") { true })
        assertFalse(A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
            "local-mediastore","content://saf.example/document/42") { true })
        assertFalse(A4CurrentLocalAssetProof.isPlayableMediaStoreAsset(
            "local-mediastore","file:///storage/Music/song.flac") { true })
    }
}
