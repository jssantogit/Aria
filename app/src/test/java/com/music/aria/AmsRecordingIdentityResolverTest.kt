package com.music.aria.data.catalog.metadata

import org.junit.Assert.*
import org.junit.Test

class AmsRecordingIdentityResolverTest {
    private val mbid = "11111111-1111-4111-8111-111111111111"
    private val claim = AmsRecordingIdentityClaim("USABC2600001", "Song", "Artist", 180000)
    private val row = """{"id":"$mbid","title":"Song","video":false,"length":180100,
        "isrcs":["USABC2600001"],"artist-credit":[{"name":"Artist",
        "artist":{"id":"22222222-2222-4222-8222-222222222222"}}]}"""
    private fun response(rows: String = row, count: Int = 1, offset: Int = 0) =
        """{"count":$count,"offset":$offset,"recordings":[$rows]}"""

    @Test fun exactIsrcCreditAndDurationAcceptUniqueRecording() {
        assertEquals(mbid, verifiedAmsRecordingMbid(claim, response()))
        assertEquals(mbid, verifiedAmsRecordingMbid(claim.copy(isrc = "usabc2600001"), response()))
    }

    @Test fun incompleteOrAmbiguousResultNeverCertifiesIdentity() {
        assertNull(verifiedAmsRecordingMbid(claim, response(count = 2)))
        assertNull(verifiedAmsRecordingMbid(claim, response(rows = "$row,$row", count = 2)))
        assertNull(verifiedAmsRecordingMbid(claim, response(offset = 1)))
        assertNull(verifiedAmsRecordingMbid(claim, "{}"))
    }

    @Test fun conflictingRecordingFactsCannotBeOverriddenByIsrc() {
        assertNull(verifiedAmsRecordingMbid(claim.copy(title = "Other"), response()))
        assertNull(verifiedAmsRecordingMbid(claim.copy(artist = "Other"), response()))
        assertNull(verifiedAmsRecordingMbid(claim.copy(durationMs = 190000), response()))
        assertNull(verifiedAmsRecordingMbid(claim, response(row.replace("USABC2600001", "USABC2600002"))))
        assertNull(verifiedAmsRecordingMbid(claim, response(row.replace("false", "true"))))
        assertNull(verifiedAmsRecordingMbid(claim.copy(isrc = "invalid"), response()))
    }
}
