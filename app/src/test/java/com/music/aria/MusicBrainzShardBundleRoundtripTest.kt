package com.music.aria

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*
import com.music.aria.ui.musicBrainzShardGenreDiscoveryRows
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Properties

/**
 * Dedicated CI only. Never print raw recordings, artist IDs, payloads or hashes.
 * Bundle and signing key are ephemeral, not packaged as Android resources.
 */
class MusicBrainzShardBundleRoundtripTest {
    private fun bounded(path: Path, max: Int): ByteArray {
        val size=Files.size(path)
        require(size in 1..max.toLong()) { "invalid proof file size" }
        return Files.readAllBytes(path).also { require(it.size.toLong()==size) }
    }

    private fun readMusicBrainzIndexFile(
        source: MusicBrainzIndexPackageSource,
        name: String,
        max: Int,
    ): ByteArray = requireNotNull(source.open(name)).use { input ->
        input.readBytes().also { require(it.size in 1..max) { "invalid packed entry size" } }
    }

    @Test fun everySignedBundleEntryMatchesProducerAggregate() = kotlinx.coroutines.runBlocking {
        val location=System.getenv("ARIA_MB_SHARD_BUNDLE_DIR")
        assumeTrue(!location.isNullOrBlank())
        val directory=Path.of(requireNotNull(location))
        val expected=Properties().apply {
            Files.newBufferedReader(directory.resolve("expected.properties"), Charsets.UTF_8).use { load(it) }
        }
        fun number(name:String)=requireNotNull(expected.getProperty(name)).toInt()
        val snapshot=requireNotNull(expected.getProperty("snapshot")).toLong()
        val count=number("entries")
        val requiredCount=requireNotNull(System.getenv("ARIA_MB_SHARD_BUNDLE_COUNT")).toInt()
        assertEquals(requiredCount,count)
        val live=System.getenv("ARIA_MB_SHARD_LOOKUP_LIVE")=="1"
        val now=if(live) System.currentTimeMillis()/1000L else snapshot+60
        val manifest=bounded(directory.resolve("manifest.bin"),MusicBrainzCompactManifestVerifier.MAX_BYTES)
        val signature=bounded(directory.resolve("signature.der"),80)
        val publicKey=KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(bounded(directory.resolve("public.der"),1024)),
        )
        val payloads=(0 until count).map { index ->
            bounded(directory.resolve("shard-$index.bin"),MusicBrainzCompactShardReader.MAX_BYTES)
        }
        val storage=Files.createTempDirectory(directory,"floor-")
        try {
            val store=MusicBrainzManifestFloorStore(storage,publicKey)
            val denied=store.admitBundle(manifest,signature,payloads,now,604800,true){false}
            assertEquals("authorization denial must fail before integrity admission",
                MusicBrainzManifestBundleAdmission.ManifestRejected(MusicBrainzManifestRejection.NOT_AUTHORIZED),
                denied)
            var authorizationChecks=0
            var authorizationDenied=0
            val capability=ProviderCapability.CATALOG_SEARCH
            val provider=BuiltInProviderKeys.MUSICBRAINZ
            val gate=ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors=listOf(ProviderDescriptor(provider,setOf(capability),ProviderReadiness.READY)),
                choices=mapOf(capability to listOf(ProviderChoice(provider,true,0))),
            ))
            val ticket=requireNotNull(gate.open(capability,provider))
            val deniedGate=ProviderPolicyGate(ProviderCapabilityPolicy(
                descriptors=listOf(ProviderDescriptor(provider,setOf(capability),ProviderReadiness.READY)),
                choices=mapOf(capability to listOf(ProviderChoice(provider,false,0))),
            ))
            assertNull("disabled provider choice must deny before dispatch",
                deniedGate.open(capability,provider))
            val authorizedNow = {
                authorizationChecks++
                // Only provider policy here: the durable floor is checked outside its lock.
                val allowed=gate.accept(ticket)
                if(!allowed) authorizationDenied++
                allowed
            }
            val liveAdapter=if(live) MusicBrainzShardLookupAdapter(MusicBrainzClient(admission={gate})) else null
            val admitted=store.admitBundle(manifest,signature,payloads,now,604800,true,authorizedNow)
            assertTrue("manifest bundle admission failed",admitted is MusicBrainzManifestBundleAdmission.Available)
            val bundle=(admitted as MusicBrainzManifestBundleAdmission.Available)
            val verified=bundle.manifest
            assertEquals(count,verified.entries.size)
            assertEquals(count,bundle.shards.size)
            assertEquals("each entry must have a unique canonical genre and target",count,
                verified.entries.map { it.descriptor.genreMbid to it.descriptor.target }.toSet().size)
            if(live) {
                assertEquals("each real entry must have a unique exact tag",count,
                    verified.entries.map { it.descriptor.exactTag }.toSet().size)
                assertEquals("each real entry must have a unique canonical genre MBID",count,
                    verified.entries.map { it.descriptor.genreMbid }.toSet().size)
            }
            assertEquals("producer snapshot must bind the signed manifest",snapshot,verified.floor.snapshotEpochSeconds)
            assertTrue("every shard must carry the manifest snapshot",
                verified.entries.all { it.descriptor.snapshotEpochSeconds==snapshot })
            println("MB_ROUNDTRIP_INTEGRITY entries=$count shards=${bundle.shards.size} signature_verified=true digests_verified=true")
            val packedLocation=System.getenv("ARIA_MB_PACKED_PROOF")
            val packedSource=packedLocation?.takeIf { it.isNotBlank() }?.let {
                val path=Path.of(it)
                assertEquals(count, MusicBrainzPackedIndex.count(path.fileName.toString()))
                requireNotNull(MusicBrainzPackedIndex.parse(bounded(path,MusicBrainzPackedIndex.MAX_BYTES),count))
            }
            if (packedSource != null) {
                assertArrayEquals(manifest, readMusicBrainzIndexFile(packedSource,"manifest.bin",MusicBrainzCompactManifestVerifier.MAX_BYTES))
                assertArrayEquals(signature, readMusicBrainzIndexFile(packedSource,"signature.der",80))
                payloads.forEachIndexed { index, payload ->
                    assertArrayEquals(payload,readMusicBrainzIndexFile(packedSource,"shard-$index.bin",payload.size))
                }
                assertNull(packedSource.open("shard-$count.bin"))
            }
            val durableStorage=Files.createTempDirectory(directory,"durable-")
            try {
                val durableStore=MusicBrainzDurableBundleStore(durableStorage,publicKey)
                if (packedSource != null) {
                    val installed = MusicBrainzIndexPackageProvisioner(
                        durableStore,publicKey,packedSource,expectedGeneration=verified.floor.generation,
                        expectedEntries=count,allowFallback=false,
                    ).currentManifest(now,604800,authorizedNow)
                    assertEquals("packed transport must install the same authenticated generation",verified.floor,installed?.floor)
                    println("MB_ROUNDTRIP_PACKED entries=$count payload_matches=true")
                } else {
                    val installed=durableStore.install(
                        manifest,signature,payloads,now,604800,
                        allowInitialEnrollment=true,isAuthorized=authorizedNow,
                    )
                    assertTrue("production durable bundle installation must succeed",
                        installed is MusicBrainzManifestBundleAdmission.Available)
                }
                val reopenedStore=MusicBrainzDurableBundleStore(durableStorage,publicKey)
                val persisted=reopenedStore.readCurrent(now,604800,authorizedNow)
                assertTrue("production durable bundle must reauthenticate after reopening storage",
                    persisted is MusicBrainzManifestBundleAdmission.Available)
                val durableBundle=persisted as MusicBrainzManifestBundleAdmission.Available
                assertEquals(verified.floor,reopenedStore.currentFloor())
                assertEquals(count,durableBundle.shards.size)
                assertEquals(verified.entries.map { it.descriptor },durableBundle.manifest.entries.map { it.descriptor })
                println("MB_ROUNDTRIP_DURABLE entries=$count persisted=true reauthenticated=true")
            } finally {
                durableStorage.toFile().deleteRecursively()
            }
            var total=0
            val liveTags = if(live) {
                val configured = System.getenv("ARIA_MB_SHARD_LIVE_TAGS")
                val configuredTags = configured?.takeIf { it.isNotBlank() }
                    ?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }
                if (configuredTags != null) {
                    assertEquals("live sample tags must be unique",configuredTags.size,configuredTags.toSet().size)
                }
                val selected = configuredTags?.toSet()
                    ?: verified.entries.map { it.descriptor.exactTag }.toSet()
                assertTrue("live sample must be nonempty and bounded",selected.isNotEmpty() && selected.size<=count)
                assertTrue("live sample must exist in the signed bundle",
                    verified.entries.map { it.descriptor.exactTag }.toSet().containsAll(selected))
                selected
            } else emptySet()
            val diversityTags = if(live) {
                val configured=System.getenv("ARIA_MB_SHARD_DIVERSITY_TAGS")
                val selected=configured?.takeIf { it.isNotBlank() }
                    ?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()
                val raw=configured?.takeIf { it.isNotBlank() }?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }
                if(raw!=null) assertEquals("diversity sample tags must be unique",raw.size,raw.toSet().size)
                assertTrue("diversity sample must be a subset of the live sample",liveTags.containsAll(selected))
                selected
            } else emptySet()
            var liveAttempts=0
            var liveAccepted=0
            var liveUnavailable=0
            var liveRejected=0
            var liveChangedVotes=0
            var liveIdentityRejected=0
            var liveEvidenceRejected=0
            var liveTagMissing=0
            var liveNotAudioRecording=0
            var liveNoOfficialRelease=0
            var genresLiveVerified=0
            var projectionFailures=0
            var diversityAttempts=0
            var diversityAccepted=0
            var diversityUnavailable=0
            var diversityRejected=0
            var diversityIdentityRejected=0
            var diversityEvidenceRejected=0
            var diversityTagMissing=0
            var diversityNotAudioRecording=0
            var diversityNoOfficialRelease=0
            var diversityGenresVerified=0
            var diversityFloorReached=0
            var diversityReleaseGroupProofs=0
            var diversityDistinctReleaseGroups=0
            var diversityDistinctAlbumGroups=0
            var diversityProjectionFailures=0
            verified.entries.forEachIndexed { index, entry ->
                val d=entry.descriptor
                val prefix="entry.$index."
                val bytes=payloads[index]
                assertEquals(number(prefix+"bytes"),bytes.size)
                assertEquals(number(prefix+"target"),d.target)
                val shard=bundle.shards[index].shard
                assertEquals(number(prefix+"eligible"),shard.eligibleAssociations)
                assertEquals(number(prefix+"rows"),shard.candidates.size)
                assertEquals(number(prefix+"cutoff"),shard.cutoffVotes ?: 0)
                assertEquals(number(prefix+"above"),shard.strictlyAboveCutoff)
                assertEquals(number(prefix+"tied"),shard.tiedAtCutoff)
                total+=shard.candidates.size
            }
            assertTrue(store.isCurrent(verified.floor))
            println("MB_ROUNDTRIP_READER entries=$count rows=$total")
            if(live) {
                val liveEntries=verified.entries.withIndex()
                    .filter { it.value.descriptor.exactTag in liveTags }
                assertEquals("all requested live sample tags must be present",liveTags.size,liveEntries.size)
                liveEntries.forEachIndexed { liveIndex, indexedEntry ->
                    val index=indexedEntry.index
                    val entry=indexedEntry.value
                    val d=entry.descriptor
                    val bytes=payloads[index]
                    val shard=bundle.shards[index].shard
                    val identityRejectedBefore=liveIdentityRejected
                    val evidenceRejectedBefore=liveEvidenceRejected
                    val tagMissingBefore=liveTagMissing
                    val notAudioBefore=liveNotAudioRecording
                    val noReleaseBefore=liveNoOfficialRelease
                    val session=resolveMusicBrainzSignedShard(
                        store,manifest,signature,bytes,d.genreMbid,d.exactTag,d.target,
                        limit=1,maxLookups=24,maxAgeSeconds=604800,clock={System.currentTimeMillis()/1000L},
                        allowInitialEnrollment=false,
                        isAuthorized=authorizedNow,
                    ) { mbid ->
                        val expectedCandidate=shard.candidates.single { it.recordingMbid==mbid }
                        val observation=withTimeoutOrNull(45_000L) {
                            requireNotNull(liveAdapter).lookup(mbid,d.exactTag,authorizedNow)
                        } ?: MusicBrainzShardLookup.Unavailable
                        if(observation is MusicBrainzShardLookup.Observed) {
                            val proof=observation.proof
                            val identityInvalid=proof.recordingMbid!=mbid ||
                                proof.orderedArtistMbids!=expectedCandidate.orderedArtistMbids
                            val tagInvalid=proof.currentTag?.let {
                                it.tag==d.exactTag && it.netVotes>0
                            } != true
                            val videoInvalid=proof.isVideo!=false
                            val releaseInvalid=proof.officialAudioRelease==null ||
                                    proof.officialAudioReleaseGroup==null ||
                                    proof.officialAudioReleaseGroupPrimaryType !in setOf("Album","EP","Single")
                            if(identityInvalid) liveIdentityRejected++
                            else if(tagInvalid || videoInvalid || releaseInvalid) {
                                liveEvidenceRejected++
                                // First failed musical predicate only; missing release may be downstream
                                // of missing tag or video, so do not double-count it.
                                when {
                                    tagInvalid -> liveTagMissing++
                                    videoInvalid -> liveNotAudioRecording++
                                    else -> liveNoOfficialRelease++
                                }
                            }
                        }
                        observation
                    }
                    assertTrue("signed live session must resolve",session is MusicBrainzSignedShardSessionResult.Resolved)
                    val resolved=session as MusicBrainzSignedShardSessionResult.Resolved
                    val resolution=resolved.result
                    val stageNow=System.currentTimeMillis()/1000L
                    val proofAge=stageNow-resolved.proofStartedAtEpochSeconds
                    val candidateAge=resolution.candidates.singleOrNull()
                        ?.let { stageNow-it.observedAtEpochSeconds } ?: -1L
                    // Only bounded numeric counters and enum status; never print provider text or identifiers.
                    println("MB_ROUNDTRIP_STAGE index=$liveIndex status=${resolution.status.name} attempts=${resolution.attemptedLookups} accepted=${resolution.candidates.size} unavailable=${resolution.unavailableLookups} rejected=${resolution.rejectedEvidence} proof_age_seconds=$proofAge candidate_age_seconds=$candidateAge identity_rejected=${liveIdentityRejected-identityRejectedBefore} evidence_rejected=${liveEvidenceRejected-evidenceRejectedBefore} tag_rejected=${liveTagMissing-tagMissingBefore} video_rejected=${liveNotAudioRecording-notAudioBefore} release_rejected=${liveNoOfficialRelease-noReleaseBefore}")
                    // A candidate shortage is diagnostic, not a reason to skip the
                    // remaining signed genres. Continue all shards unless authorization,
                    // the persisted floor, or the session itself is invalid.
                    val projectionFloor=store.currentFloor()
                    assertEquals("projection must retain the admitted generation",verified.floor,projectionFloor)
                    val projectionAuthorized=authorizedNow()
                    assertTrue("provider authorization must remain valid at projection",projectionAuthorized)
                    val projectionNow=System.currentTimeMillis()/1000L
                    val freshCandidates=resolution.candidates.filter { candidate ->
                        val observedAt=candidate.observedAtEpochSeconds
                        observedAt>=resolved.proofStartedAtEpochSeconds &&
                            observedAt<=resolved.resolvedAtEpochSeconds &&
                            observedAt<=projectionNow && projectionNow-observedAt<=300
                    }
                    val currentRows=musicBrainzShardGenreDiscoveryRows(
                        session,projectionFloor,projectionNow,604800,300,projectionAuthorized,
                    )
                    val projectionIdentityMatches =
                        freshCandidates.map { it.candidate.recordingMbid.toString() } ==
                            currentRows.map { it.musicBrainzId }
                    val projectionMatches =
                        freshCandidates.size == currentRows.size && projectionIdentityMatches
                    if(!projectionMatches) projectionFailures++
                    println("MB_ROUNDTRIP_PROJECTION index=$liveIndex expected=${freshCandidates.size} actual=${currentRows.size} identity_matches=$projectionIdentityMatches")
                    assertTrue("provider authorization must remain valid after projection",authorizedNow())
                    assertEquals("generation must remain current after projection",verified.floor,store.currentFloor())

                    liveAttempts+=resolution.attemptedLookups
                    liveUnavailable+=resolution.unavailableLookups
                    liveRejected+=resolution.rejectedEvidence
                    liveAccepted+=resolution.candidates.size
                    if(freshCandidates.size==1 && currentRows.size==1 && projectionIdentityMatches) genresLiveVerified++
                    resolution.candidates.forEach { candidate ->
                        if(candidate.currentNetVotes!=candidate.candidate.netVotes) liveChangedVotes++
                    }
                }
            }
            assertTrue(store.isCurrent(verified.floor))
            assertTrue("provider authorization checked during bundle admission",authorizationChecks>0)
            assertEquals("provider authorization must remain valid",0,authorizationDenied)
            println("MB_ROUNDTRIP_AUTHORIZATION bundle_preflight_denied=1 provider_preflight_denied=1 checks=$authorizationChecks denied=$authorizationDenied")
            if(live) {
                assertEquals("all sampled projections must preserve fresh candidates",0,projectionFailures)
                assertEquals("every sampled genre must have a live exact proof",liveTags.size,genresLiveVerified)
                assertTrue("bounded resolver attempts",liveAttempts in liveTags.size..(liveTags.size*24))
                assertEquals("candidate accounting must be complete",liveAttempts,liveAccepted+liveUnavailable+liveRejected)
                assertTrue("identity mismatches are rejected evidence",liveIdentityRejected<=liveRejected)
                assertTrue("invalid current evidence is rejected",liveEvidenceRejected<=liveRejected)
                assertEquals("one accepted candidate for every sampled genre",liveTags.size,liveAccepted)
                if(diversityTags.isNotEmpty()) {
                    val selectedEntries=verified.entries.withIndex()
                        .filter { it.value.descriptor.exactTag in diversityTags }
                    assertEquals("all requested diversity sample tags must be present",diversityTags.size,selectedEntries.size)
                    selectedEntries.forEachIndexed { diversityIndex,indexedEntry ->
                        val index=indexedEntry.index
                        val entry=indexedEntry.value
                        val d=entry.descriptor
                        val bytes=payloads[index]
                        val shard=bundle.shards[index].shard
                        val identityBefore=diversityIdentityRejected
                        val evidenceBefore=diversityEvidenceRejected
                        val tagBefore=diversityTagMissing
                        val videoBefore=diversityNotAudioRecording
                        val releaseBefore=diversityNoOfficialRelease
                        val session=resolveMusicBrainzSignedShard(
                            store,manifest,signature,bytes,d.genreMbid,d.exactTag,d.target,
                            limit=8,maxLookups=24,maxAgeSeconds=604800,clock={System.currentTimeMillis()/1000L},
                            allowInitialEnrollment=false,isAuthorized=authorizedNow,
                        ) { mbid ->
                            val expectedCandidate=shard.candidates.single { it.recordingMbid==mbid }
                            val observation=withTimeoutOrNull(45_000L) {
                                requireNotNull(liveAdapter).lookup(mbid,d.exactTag,authorizedNow)
                            } ?: MusicBrainzShardLookup.Unavailable
                            if(observation is MusicBrainzShardLookup.Observed) {
                                val proof=observation.proof
                                val identityInvalid=proof.recordingMbid!=mbid ||
                                    proof.orderedArtistMbids!=expectedCandidate.orderedArtistMbids
                                val tagInvalid=proof.currentTag?.let { it.tag==d.exactTag && it.netVotes>0 } != true
                                val videoInvalid=proof.isVideo!=false
                                val releaseInvalid=proof.officialAudioRelease==null ||
                                proof.officialAudioReleaseGroup==null ||
                                proof.officialAudioReleaseGroupPrimaryType !in setOf("Album","EP","Single")
                                if(identityInvalid) diversityIdentityRejected++
                                else if(tagInvalid || videoInvalid || releaseInvalid) {
                                    diversityEvidenceRejected++
                                    when {
                                        tagInvalid -> diversityTagMissing++
                                        videoInvalid -> diversityNotAudioRecording++
                                        else -> diversityNoOfficialRelease++
                                    }
                                }
                            }
                            observation
                        }
                        assertTrue("signed diversity session must resolve",session is MusicBrainzSignedShardSessionResult.Resolved)
                        val resolved=session as MusicBrainzSignedShardSessionResult.Resolved
                        val resolution=resolved.result
                        assertTrue("diversity resolution reaches its requested target",
                            resolution.status in setOf(MusicBrainzShardResolutionStatus.TARGET_REACHED,
                                MusicBrainzShardResolutionStatus.TARGET_REACHED_WITH_GAPS))
                        assertEquals("diversity request returns eight candidates",8,resolution.candidates.size)
                        assertEquals("diversity resolver keeps its eight-artist floor",8,resolution.minimumDistinctArtists)
                        assertTrue("diversity resolver reaches eight distinct artists",
                            resolution.artistDiversityFloorReached && resolution.distinctArtistCount>=8)
                         assertEquals("every accepted candidate has exact official release-group identity",
                            8,resolution.releaseGroupProofCount)
                         assertTrue("release-group diversity has at least one exact group",
                            resolution.distinctReleaseGroupCount in 1..8)
                         assertTrue("album groups are a subset of official release groups",
                            resolution.distinctAlbumGroupCount in 0..resolution.distinctReleaseGroupCount)
                        val stageNow=System.currentTimeMillis()/1000L
                        val candidateAges=resolution.candidates.map { stageNow-it.observedAtEpochSeconds }
                        val oldestCandidateAge=candidateAges.maxOrNull() ?: -1L
                        val freshCandidates=resolution.candidates.filter { candidate ->
                            candidate.observedAtEpochSeconds>=resolved.proofStartedAtEpochSeconds &&
                                candidate.observedAtEpochSeconds<=resolved.resolvedAtEpochSeconds &&
                                candidate.observedAtEpochSeconds<=stageNow && stageNow-candidate.observedAtEpochSeconds<=300
                        }
                        val projectionFloor=store.currentFloor()
                        assertEquals("diversity projection retains the admitted generation",verified.floor,projectionFloor)
                        assertTrue("provider authorization remains valid at diversity projection",authorizedNow())
                        val currentRows=musicBrainzShardGenreDiscoveryRows(
                            session,projectionFloor,stageNow,604800,300,authorizedNow(),
                        )
                        val projectionIdentityMatches=freshCandidates.map { it.candidate.recordingMbid.toString() }==
                            currentRows.map { it.musicBrainzId }
                        assertTrue("provider authorization remains valid after diversity projection",authorizedNow())
                        assertEquals("diversity generation remains current",verified.floor,store.currentFloor())
                        if(freshCandidates.size!=8 || currentRows.size!=8 || !projectionIdentityMatches)
                            diversityProjectionFailures++
                        assertEquals("all eight diversity candidates remain fresh",8,freshCandidates.size)
                        assertEquals("all eight diversity candidates project",8,currentRows.size)
                        assertTrue("diversity projection preserves exact identities",projectionIdentityMatches)
                        assertTrue("oldest diversity proof remains fresh",oldestCandidateAge in 0..300)
                        println("MB_ROUNDTRIP_DIVERSITY_STAGE index=$diversityIndex status=${resolution.status.name} attempts=${resolution.attemptedLookups} accepted=${resolution.candidates.size} unavailable=${resolution.unavailableLookups} rejected=${resolution.rejectedEvidence} distinct_artists=${resolution.distinctArtistCount} release_group_proofs=${resolution.releaseGroupProofCount} distinct_release_groups=${resolution.distinctReleaseGroupCount} distinct_album_groups=${resolution.distinctAlbumGroupCount} floor_reached=${resolution.artistDiversityFloorReached} oldest_candidate_age_seconds=$oldestCandidateAge identity_rejected=${diversityIdentityRejected-identityBefore} evidence_rejected=${diversityEvidenceRejected-evidenceBefore} tag_rejected=${diversityTagMissing-tagBefore} video_rejected=${diversityNotAudioRecording-videoBefore} release_rejected=${diversityNoOfficialRelease-releaseBefore}")
                        println("MB_ROUNDTRIP_DIVERSITY_PROJECTION index=$diversityIndex expected=${freshCandidates.size} actual=${currentRows.size} identity_matches=$projectionIdentityMatches")
                        diversityAttempts+=resolution.attemptedLookups
                        diversityAccepted+=resolution.candidates.size
                        diversityUnavailable+=resolution.unavailableLookups
                        diversityRejected+=resolution.rejectedEvidence
                        diversityGenresVerified++
                        if(resolution.artistDiversityFloorReached) diversityFloorReached++
                         diversityReleaseGroupProofs+=resolution.releaseGroupProofCount
                         diversityDistinctReleaseGroups+=resolution.distinctReleaseGroupCount
                         diversityDistinctAlbumGroups+=resolution.distinctAlbumGroupCount
                    }
                    assertEquals("all selected genres reach the live diversity floor",diversityTags.size,diversityFloorReached)
                    assertEquals("all diversity projections preserve identities",0,diversityProjectionFailures)
                    println("MB_REAL_INDEX_DIVERSITY genres=$diversityGenresVerified attempts=$diversityAttempts accepted=$diversityAccepted unavailable=$diversityUnavailable rejected=$diversityRejected floor_reached=$diversityFloorReached release_group_proofs=$diversityReleaseGroupProofs distinct_release_groups=$diversityDistinctReleaseGroups distinct_album_groups=$diversityDistinctAlbumGroups")
                }
                assertTrue("authorization is checked during admission, lookups and projection",authorizationChecks>0)
                assertEquals("authorization remains valid throughout accepted live roundtrip",0,authorizationDenied)
                println("MB_REAL_INDEX_LIVE genres=$genresLiveVerified attempts=$liveAttempts accepted=$liveAccepted unavailable=$liveUnavailable rejected=$liveRejected changed_votes=$liveChangedVotes identity_rejected=$liveIdentityRejected evidence_rejected=$liveEvidenceRejected")
            }
        } finally {
            storage.toFile().deleteRecursively()
        }
    }

    @Test fun corruptBundleDoesNotAdvanceTheDurableFloor() {
        val location=System.getenv("ARIA_MB_SHARD_BUNDLE_DIR")
        assumeTrue(!location.isNullOrBlank())
        val directory=Path.of(requireNotNull(location))
        val expected=Properties().apply {
            Files.newBufferedReader(directory.resolve("expected.properties"), Charsets.UTF_8).use { load(it) }
        }
        val count=requireNotNull(expected.getProperty("entries")).toInt()
        val snapshot=requireNotNull(expected.getProperty("snapshot")).toLong()
        val live=System.getenv("ARIA_MB_SHARD_LOOKUP_LIVE")=="1"
        val now=if(live) System.currentTimeMillis()/1000L else snapshot+60
        val manifest=bounded(directory.resolve("manifest.bin"),MusicBrainzCompactManifestVerifier.MAX_BYTES)
        val signature=bounded(directory.resolve("signature.der"),80)
        val publicKey=KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(bounded(directory.resolve("public.der"),1024)),
        )
        val payloads=(0 until count).map { index ->
            bounded(directory.resolve("shard-$index.bin"),MusicBrainzCompactShardReader.MAX_BYTES)
        }
        val corrupted=payloads.toMutableList()
        corrupted[1]=corrupted[1].copyOf().also {
            it[it.lastIndex]=(it.last().toInt() xor 1).toByte()
        }
        val storage=Files.createTempDirectory(directory,"floor-atomic-")
        try {
            val store=MusicBrainzManifestFloorStore(storage,publicKey)
            assertEquals(
                MusicBrainzManifestBundleAdmission.ShardRejected(-1,MusicBrainzCompactShardRejection.SCOPE_MISMATCH),
                store.admitBundle(manifest,signature,payloads.dropLast(1),now,604800,true){true},
            )
            assertNull("incomplete bundle must not advance the floor",store.currentFloor())
            assertEquals(
                MusicBrainzManifestBundleAdmission.ShardRejected(1,MusicBrainzCompactShardRejection.DIGEST_MISMATCH),
                store.admitBundle(manifest,signature,corrupted,now,604800,true){true},
            )
            assertNull("missing and corrupt bundles must leave the durable floor absent",store.currentFloor())
            assertFalse("failed admission must not leave a corrupt floor file",
                Files.exists(storage.resolve("musicbrainz-manifest.floor")))
            assertEquals("failed bundle must not enroll or advance the floor",
                MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled,
                store.admitBundle(manifest,signature,payloads,now,604800){true})
            assertNull("a non-enrolled valid bundle must also leave the floor absent",store.currentFloor())
            assertFalse("non-enrolled admission must not create a floor file",
                Files.exists(storage.resolve("musicbrainz-manifest.floor")))
            val admitted=store.admitBundle(manifest,signature,payloads,now,604800,true){true}
            assertTrue("valid complete bundle should enroll atomically",
                admitted is MusicBrainzManifestBundleAdmission.Available)
            val committed=(admitted as MusicBrainzManifestBundleAdmission.Available).manifest.floor
            assertEquals("successful bundle must commit its exact floor",committed,store.currentFloor())
            assertEquals("committed floor must retain producer snapshot",snapshot,committed.snapshotEpochSeconds)
            println("MB_BUNDLE_CORRUPTION_GUARD rejected_index=1 floor_unchanged=true")
        } finally {
            storage.toFile().deleteRecursively()
        }
    }

}
