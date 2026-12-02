package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness
import com.music.aria.data.catalog.metadata.discogs.*
import com.music.aria.data.providers.*
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Test

class A0DiscogsNativeEditionProofTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val tracks = listOf("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
    private val recordings = listOf("e614e432-ca77-41c1-82c1-4e3a24ebbb0c",
        "3e619ba2-34f0-4649-83d8-05483e2fabe5")
    private val link = DiscogsLink(DiscogsKind.RELEASE, 123)
    private val relation = DiscogsRelationResult.Linked(link)

    private fun policy(discogs: Boolean = true, mbIdentity: Boolean = true) =
        ProviderCapabilityPolicy(
            descriptors = listOf(
                ProviderDescriptor(BuiltInProviderKeys.DISCOGS,
                    setOf(ProviderCapability.EDITION_METADATA), ProviderReadiness.READY),
                ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                    setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.IDENTITY),
                    ProviderReadiness.READY),
            ),
            choices = mapOf(
                ProviderCapability.EDITION_METADATA to listOf(
                    ProviderChoice(BuiltInProviderKeys.DISCOGS, discogs, 0)),
                ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                    ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, true, 0)),
                ProviderCapability.IDENTITY to listOf(
                    ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, mbIdentity, 0)),
            ),
        )

    private fun session(gate: ProviderPolicyGate = ProviderPolicyGate(policy())) =
        checkNotNull(A0DiscogsNativeEditionProof.open(gate, "fixture") { true })

    private fun mb(multi: Boolean = false) = MusicBrainzCatalogReleaseDetail(
        release, group, "Fixture Album", "Fixture Artist", "BR", "2024-03-25",
        listOf(
            MusicBrainzCatalogTrack(tracks[0], recordings[0], "First", 1, 1, 120000,
                artistDisplay = "Fixture Artist"),
            MusicBrainzCatalogTrack(tracks[1], recordings[1], "Second", if (multi) 2 else 1,
                if (multi) 1 else 2, 130000, artistDisplay = "Guest"),
        ),
        hasCompleteTracklist = true, status = "Official", barcode = "8801234567890",
        artistCreditNames = listOf("Fixture Artist"), editionFormats = if (multi) listOf("CD","CD") else listOf("CD"),
        completeness = MusicBrainzReleaseJsonCompleteness(true,true,true),
    )

    private fun record(multi: Boolean = false, extra: String = "",
        type: String = "track", secondPosition: String = if (multi) "2-1" else "2"): DiscogsRecord {
        val firstPosition = if (multi) "1-1" else "1"
        return checkNotNull(DiscogsRecordParser.parse(link, """
            {"id":123,"title":"Fixture Album","artists":[{"id":321,"name":"Fixture Artist"}],
             "country":"Brazil","year":2024,
             "identifiers":[{"type":"Barcode","value":"8801234567890"}],
             "formats":[{"name":"CD","descriptions":["Album"]}],
             "tracklist":[
               {"type_":"$type","position":"$firstPosition","title":"First","duration":"2:00"},
               {"type_":"track","position":"$secondPosition","title":"Second","duration":"2:10",
                 "artists":[{"id":322,"name":"Guest"}]}$extra
             ]}
        """.trimIndent()))
    }

    @Test fun parsedDirectEditionHasLiteralPositionsNotInventedRecordingIds() {
        for (multi in listOf(false,true)) {
            val source = record(multi)
            assertEquals(DiscogsAcquisitionTrackObservation(2,2),source.acquisitionTrackObservation)
            val proof = checkNotNull(session().project(123,source,listOf(mb(multi)),true,relation))
            assertEquals("discogs:release:123",proof.source.key.releaseKey)
            assertEquals(listOf(
                "discogs:release:123:position:" + if(multi)"1-1" else "1",
                "discogs:release:123:position:" + if(multi)"2-1" else "2",
            ),proof.source.slots.map { it.key })
            assertEquals(tracks,proof.canonical.slots.map { it.trackMbid })
            assertEquals(recordings,proof.canonical.slots.map { it.recordingMbid })
            assertFalse(proof.authorizesTransfer)
            assertFalse(proof.authorizesPublication)
        }
    }

    @Test fun omittedRowsAndUninterpretedPositionsNeverBecomeCompleteProof() {
        val mb = mb()
        for (source in listOf(
            record(extra = """,{"type_":"heading","position":"","title":"Disc"}"""),
            record(extra = """,{"type_":"video","position":"Video","title":"Extra"}"""),
            record(extra = """,{"type_":"unknown","position":"3","title":"Extra"}"""),
            record(type = "index"),
            record(secondPosition = "A2"),
            record(secondPosition = "02"),
            record(secondPosition = "1"),
            record().copy(acquisitionTrackObservation = null),
            record().copy(nativeTracklistIncomplete = true),
            record().copy(formats = listOf("CD","Enhanced")),
            record().copy(formats = listOf("Vinyl","Album")),
            record().copy(barcodes = listOf("8801234567890","8801234567899")),
        )) assertNull(session().project(123,source,listOf(mb),true,relation))
    }

    @Test fun noDirectRelationOrContradictoryTrackFactsRefuseCertification() {
        val source = record()
        val mb = mb()
        fun reject(record: DiscogsRecord = source, candidates: List<MusicBrainzCatalogReleaseDetail> = listOf(mb),
            complete: Boolean = true, linked: DiscogsRelationResult = relation) =
            assertNull(session().project(123,record,candidates,complete,linked))
        reject(linked = DiscogsRelationResult.NoLink)
        reject(linked = DiscogsRelationResult.Ambiguous)
        reject(linked = DiscogsRelationResult.Linked(DiscogsLink(DiscogsKind.MASTER,123)))
        reject(linked = DiscogsRelationResult.Linked(DiscogsLink(DiscogsKind.RELEASE,456)))
        reject(complete = false)
        reject(candidates = listOf(mb,mb.copy(musicBrainzId = group)))
        reject(candidates = listOf(mb.copy(status = "Bootleg")))
        reject(candidates = listOf(mb.copy(barcode = "8801234567899")))
        reject(candidates = listOf(mb.copy(completeness = mb.completeness.copy(positionsExplicitUnique = false))))
        reject(candidates = listOf(mb.copy(tracks = listOf(mb.tracks[0],mb.tracks[1].copy(durationMs = 140000)))))
        reject(candidates = listOf(mb.copy(tracks = listOf(mb.tracks[0],mb.tracks[1].copy(artistDisplay = "Other")))))
        reject(candidates = listOf(mb.copy(tracks = listOf(mb.tracks[0],mb.tracks[1].copy(trackNumber = 3)))))
        reject(candidates = listOf(mb.copy(editionFormats = listOf("Vinyl"))))
        reject(record = source.copy(year = 2023))
    }

    @Test fun changedRecordingOrRevokedGrantPermanentlyInvalidatesSession() {
        val source = record()
        val mb = mb()
        val gate = ProviderPolicyGate(policy())
        val first = session(gate)
        assertNotNull(first.project(123,source,listOf(mb),true,relation))
        assertNotNull(first.project(123,source,listOf(mb.copy(tracks = mb.tracks.reversed())),true,relation))
        assertNull(first.project(123,source,listOf(mb.copy(tracks = listOf(
            mb.tracks[0],mb.tracks[1].copy(recordingMbid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc")
        ))),true,relation))
        assertNull(first.project(123,source,listOf(mb),true,relation))
        val second = session(gate)
        val job = Job()
        val unregister = second.cancelJobOnRevoke(job)
        assertNotNull(second.project(123,source,listOf(mb),true,relation))
        gate.replace(policy(discogs = false))
        assertTrue(job.isCancelled)
        gate.replace(policy())
        assertNull(second.project(123,source,listOf(mb),true,relation))
        unregister()
        assertNull(A0DiscogsNativeEditionProof.open(ProviderPolicyGate(policy(mbIdentity = false)),"fixture") { true })
    }
}
