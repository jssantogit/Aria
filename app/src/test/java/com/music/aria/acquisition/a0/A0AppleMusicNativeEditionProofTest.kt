package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.metadata.MusicBrainzCatalogReleaseDetail
import com.music.aria.data.catalog.metadata.MusicBrainzCatalogTrack
import com.music.aria.data.catalog.metadata.MusicBrainzReleaseJsonCompleteness
import com.music.aria.data.catalog.provider.applemusicweb.*
import com.music.aria.data.providers.BuiltInProviderKeys
import com.music.aria.data.providers.ProviderCapability
import com.music.aria.data.providers.ProviderCapabilityPolicy
import com.music.aria.data.providers.ProviderChoice
import com.music.aria.data.providers.ProviderDescriptor
import com.music.aria.data.providers.ProviderPolicyGate
import com.music.aria.data.providers.ProviderReadiness
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class A0AppleMusicNativeEditionProofTest {
    private val release = "541adf5a-48d4-4f7b-a7bb-afd3cea5af27"
    private val group = "529f87a1-1081-48a4-8ee1-3c08de229858"
    private val trackA = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val trackB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val recA = "e614e432-ca77-41c1-82c1-4e3a24ebbb0c"
    private val recB = "3e619ba2-34f0-4649-83d8-05483e2fabe5"

    private fun policy(apple: Boolean = true, identity: Boolean = true,
        mbEditorial: Boolean = true) = ProviderCapabilityPolicy(
        descriptors = listOf(
            ProviderDescriptor(BuiltInProviderKeys.APPLE_MUSIC_WEB,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY), ProviderReadiness.READY),
            ProviderDescriptor(BuiltInProviderKeys.MUSICBRAINZ,
                setOf(ProviderCapability.EDITORIAL_DISCOGRAPHY, ProviderCapability.IDENTITY),
                ProviderReadiness.READY),
        ),
        choices = mapOf(
            ProviderCapability.EDITORIAL_DISCOGRAPHY to listOf(
                ProviderChoice(BuiltInProviderKeys.APPLE_MUSIC_WEB, apple, 0),
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, mbEditorial, 1)),
            ProviderCapability.IDENTITY to listOf(
                ProviderChoice(BuiltInProviderKeys.MUSICBRAINZ, identity, 0)),
        ),
    )

    private fun session(gate: ProviderPolicyGate = ProviderPolicyGate(policy())) =
        checkNotNull(A0AppleMusicNativeEditionProof.open(gate, "native-fixture") { true })

    private fun mb() = MusicBrainzCatalogReleaseDetail(
        musicBrainzId = release, groupMbid = group, title = "Fixture Album",
        artistDisplay = "Fixture Artist", country = "KR", releaseDate = "2024-03-25",
        tracks = listOf(
            MusicBrainzCatalogTrack(trackA, recA, "First", 1, 1, 120_000,
                artistDisplay = "Fixture Artist"),
            MusicBrainzCatalogTrack(trackB, recB, "Second", 2, 1, 130_000,
                artistDisplay = "Fixture Artist"),
        ),
        hasCompleteTracklist = true, status = "Official", barcode = "8801234567890",
        artistCreditNames = listOf("Fixture Artist"),
        completeness = MusicBrainzReleaseJsonCompleteness(true, true, true),
    )

    private fun song(id: String, title: String, disc: Int, duration: Long) =
        """{"id":"$id","type":"songs","attributes":{"name":"$title",
            "artistName":"Fixture Artist","albumId":"101","discNumber":$disc,
            "trackNumber":1,"durationInMillis":$duration}}"""

    private suspend fun lookup(
        extraRow: Boolean = false,
        explicitCount: Boolean = true,
    ): AppleMusicWebOutcome<AppleMusicWebAlbum> {
        val first = song("801", "First", 1, 120000)
        val second = song("802", "Second", 2, 130000)
        val extra = if (extraRow) """,{"id":"999","type":"unknown"}""" else ""
        val count = if (explicitCount) ""","trackCount":2""" else ""
        var calls = 0
        val catalog = AppleMusicWebCatalog(AppleMusicWebTransport { cap, path, _ ->
            assertEquals(ProviderCapability.EDITORIAL_DISCOGRAPHY, cap)
            calls++
            when (path) {
                "/v1/catalog/br/albums/101" ->
                    """{"data":[{"id":"101","type":"albums","attributes":{
                        "name":"Fixture Album - EP","artistName":"Fixture Artist",
                        "upc":"8801234567890","releaseDate":"2024-03-25"$count},
                        "relationships":{"tracks":{"data":[$first],
                        "next":"/v1/catalog/br/albums/101/tracks?offset=1"}}}]}"""
                "/v1/catalog/br/albums/101/tracks" -> """{"data":[$second$extra]}"""
                else -> error("Unexpected native path")
            }
        })
        val result = catalog.albumOutcome("101", "br")
        assertEquals(2, calls)
        return result
    }

    @Test fun nativeIdentityDoesNotRequireMusicBrainzOrBarcode() = runBlocking {
        val disabledMb=ProviderPolicyGate(policy(identity=false,mbEditorial=false))
        val complete=lookup() as AppleMusicWebOutcome.Complete
        val native=checkNotNull(A0AppleMusicSourceEditionProof.open(disabledMb) { true })
        val withoutBarcode=AppleMusicWebOutcome.Complete(complete.value.copy(
            identity=complete.value.identity.copy(upc=null)))
        val edition=checkNotNull(native.project("br","101",withoutBarcode))
        assertEquals("apple_music_web:br:album:101",edition.key)
        assertEquals(listOf("apple_music_web:br:song:801","apple_music_web:br:song:802"),
            edition.slots.map { it.key })
        assertEquals(listOf(1 to 1,2 to 1),edition.slots.map { it.disc to it.track })
        assertNull(edition.upc)
        assertNotNull(native.project("br","101",withoutBarcode))
        // A native snapshot must never pretend that an MB crosswalk exists.
        assertNull(A0AppleMusicNativeEditionProof.open(disabledMb,"crosswalk") { true })
    }

    @Test fun nativeEditionBuildsExactQueueWithoutMbidsOrLegacyHints() = runBlocking {
        val gate=ProviderPolicyGate(policy(identity=false,mbEditorial=false))
        val source=checkNotNull(A0AppleMusicSourceEditionProof.open(gate) { true })
        val edition=checkNotNull(source.project("br","101",lookup()))
        val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot()
        val entries=checkNotNull(com.music.aria.download.SoulseekBatchPlan.fromNativeEdition(edition,quality))
        val admission=com.music.aria.download.SoulseekAutoQueueAdmission
        assertEquals("Fixture Album",entries.first().album)
        assertEquals(2,entries.size)
        assertTrue(entries.all { it.prepared==null && it.sourceIdentity==null && it.nativeSlot!=null })
        assertTrue(admission.allows(entries,true,true,true,true))
        assertTrue(admission.allowsNativeEditionRoute(edition.key,1L,entries))
        assertFalse(admission.allowsNativeEditionRoute(null,1L,entries))
        assertFalse(admission.allowsNativeEditionRoute("apple_music_web:br:album:102",1L,entries))
        assertFalse(admission.allowsNativeEditionRoute(edition.key,1L,entries.reversed()))
        assertFalse(admission.allowsNativeEditionRoute(edition.key,1L,entries.take(1)))
        assertFalse(entries.first().copy(query="Different Artist - Different Song").canonicalMetadataMatches())
        assertFalse(entries.first().copy(nativeSlot=null).canonicalMetadataMatches())
        val slot=entries.first().toA3AutomaticSlot("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
        assertNull(slot.canonicalTarget)
        assertEquals(edition.key,slot.nativeTarget?.albumKey)
        assertEquals(edition.slots.first().key,slot.nativeTarget?.slotKey)
    }

    @Test fun nativeIdentityStillRejectsPartialChangedOrRevokedMembership() = runBlocking {
        val gate=ProviderPolicyGate(policy(identity=false,mbEditorial=false))
        val complete=lookup() as AppleMusicWebOutcome.Complete
        fun fresh()=checkNotNull(A0AppleMusicSourceEditionProof.open(gate) { true })
        assertNull(fresh().project("br","101",AppleMusicWebOutcome.Complete(
            complete.value.copy(nativeTrackObservation=null))))
        val native=fresh()
        assertNotNull(native.project("br","101",complete))
        val changed=AppleMusicWebOutcome.Complete(complete.value.copy(tracks=
            listOf(complete.value.tracks[0],complete.value.tracks[1].copy(durationMillis=135000L))))
        assertNull(native.project("br","101",changed))
        assertNull(native.project("br","101",complete))
        val revoked=fresh()
        gate.replace(policy(apple=false,identity=false,mbEditorial=false))
        gate.replace(policy(identity=false,mbEditorial=false))
        assertNull(revoked.project("br","101",complete))
    }

    @Test fun realNativePaginationProducesScopedAppleMusicProof() = runBlocking {
        val outcome = lookup() as AppleMusicWebOutcome.Complete
        val raw = checkNotNull(outcome.value.nativeTrackObservation)
        assertEquals(AppleMusicWebAlbumTrackObservation(2, 2, 2, true), raw)
        val proof = checkNotNull(session().project("br", "101", outcome, listOf(mb()), true))
        assertEquals("apple_music_web:br:album:101", proof.source.key.releaseKey)
        assertEquals(listOf("apple_music_web:br:song:801", "apple_music_web:br:song:802"),
            proof.source.slots.map { it.key })
        assertEquals(listOf(trackA, trackB), proof.canonical.slots.map { it.trackMbid })
        assertEquals(listOf(recA, recB), proof.canonical.slots.map { it.recordingMbid })
        assertFalse(proof.authorizesTransfer)
        assertFalse(proof.authorizesPublication)
    }

    @Test fun ignoredUnknownNativeRowAndMissingExplicitCountCannotCertify() = runBlocking {
        val filtered = lookup(extraRow = true) as AppleMusicWebOutcome.Complete
        assertEquals(2, filtered.value.tracks.size)
        assertEquals(3, filtered.value.nativeTrackObservation?.rawRows)
        assertNull(session().project("br", "101", filtered, listOf(mb()), true))
        val missingCount = lookup(explicitCount = false)
        assertNull(session().project("br", "101", missingCount, listOf(mb()), true))
    }

    @Test fun nativeAlbumAndCanonicalSlotContradictionsFailClosed() = runBlocking {
        val complete = lookup() as AppleMusicWebOutcome.Complete
        val album = complete.value
        val mb = mb()
        fun reject(value: AppleMusicWebAlbum = album,
            candidates: List<MusicBrainzCatalogReleaseDetail> = listOf(mb),
            all: Boolean = true) {
            assertNull(session().project("br", "101",
                AppleMusicWebOutcome.Complete(value), candidates, all))
        }
        reject(album.copy(nativeTrackObservation = null))
        reject(album.copy(possiblyTruncated = true))
        reject(album.copy(identity = album.identity.copy(upc = null)))
        reject(album.copy(tracks = listOf(album.tracks[0],
            album.tracks[1].copy(kind = AppleMusicWebKind.MUSIC_VIDEO))))
        reject(album.copy(tracks = listOf(album.tracks[0],
            album.tracks[1].copy(albumId = "909"))))
        reject(album.copy(tracks = listOf(album.tracks[0],
            album.tracks[1].copy(discNumber = 1))))
        reject(album.copy(tracks = listOf(album.tracks[0],
            album.tracks[1].copy(storefront = "us"))))
        reject(album.copy(tracks = listOf(album.tracks[0],
            album.tracks[1].copy(durationMillis = null))))
        reject(candidates = listOf(mb.copy(barcode = "8801234567899")))
        reject(candidates = listOf(mb.copy(completeness =
            mb.completeness.copy(positionsExplicitUnique = false))))
        reject(candidates = listOf(mb.copy(tracks = listOf(mb.tracks[0],
            mb.tracks[1].copy(durationMs = 140_000)))))
        reject(candidates = listOf(mb.copy(tracks = listOf(mb.tracks[0],
            mb.tracks[1].copy(artistDisplay = "Different Artist")))))
        reject(candidates = listOf(mb, mb.copy(
            musicBrainzId = "271b31f8-8ab6-483c-97d9-8f0fabb2d4f4")))
        reject(all = false)
        assertNull(session().project("us", "101", complete, listOf(mb), true))
    }

    @Test fun completeBarcodeCandidatesResolveOnlyUniqueFullTracklistOrDirectAlbumLink() = runBlocking {
        val outcome=lookup()
        val correct=mb()
        val competing=correct.copy(musicBrainzId="271b31f8-8ab6-483c-97d9-8f0fabb2d4f4")
        val different=competing.copy(tracks=listOf(
            competing.tracks[0].copy(title="Different song"),competing.tracks[1]))
        val unique=checkNotNull(session().project("br","101",outcome,listOf(different,correct),true))
        assertEquals(release,unique.canonical.releaseMbid)
        assertNull(session().project("br","101",outcome,listOf(competing,correct),true))
        val direct=correct.copy(linkedAppleAlbumIds=listOf(101L))
        val linked=checkNotNull(session().project("br","101",outcome,listOf(competing,direct),true))
        assertEquals(release,linked.canonical.releaseMbid)
        assertNull(session().project("br","101",outcome,
            listOf(competing.copy(linkedAppleAlbumIds=listOf(101L)),direct),true))
        assertNull(session().project("br","101",outcome,
            listOf(different.copy(linkedAppleAlbumIds=listOf(101L)),correct),true))
        assertNull(session().project("br","101",outcome,
            listOf(competing.copy(hasCompleteTracklist=false),direct),true))
        assertNull(session().project("br","101",outcome,listOf(different,correct),false))
    }

    @Test fun retainedProofRejectsChangedTrackAndRevokedIndependentGrant() = runBlocking {
        val outcome = lookup()
        val mb = mb()
        val gate = ProviderPolicyGate(policy())
        val first = session(gate)
        assertNotNull(first.project("br", "101", outcome, listOf(mb), true))
        assertNotNull(first.project("br", "101", outcome,
            listOf(mb.copy(tracks = mb.tracks.reversed())), true))
        assertNull(first.project("br", "101", outcome, listOf(mb.copy(tracks = listOf(
            mb.tracks[0].copy(trackMbid = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"),
            mb.tracks[1],
        ))), true))
        assertNull(first.project("br", "101", outcome, listOf(mb), true))
        val second = session(gate)
        val job = Job()
        val unregister = second.cancelJobOnRevoke(job)
        assertNotNull(second.project("br", "101", outcome, listOf(mb), true))
        gate.replace(policy(mbEditorial = false))
        assertTrue(job.isCancelled)
        gate.replace(policy())
        assertNull(second.project("br", "101", outcome, listOf(mb), true))
        unregister()
        assertNull(A0AppleMusicNativeEditionProof.open(
            ProviderPolicyGate(policy(apple = false)), "g") { true })
        assertNull(A0AppleMusicNativeEditionProof.open(
            ProviderPolicyGate(policy(identity = false)), "g") { true })
    }
}
