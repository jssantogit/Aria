package com.music.aria

import com.music.aria.data.catalog.metadata.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Properties
import java.util.UUID
import java.io.IOException

/** Ephemeral test keys; no signing credentials in source or CI. */
class MusicBrainzCompactManifestTest {
    private val key=KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val fixture=Properties().apply {
        requireNotNull(this@MusicBrainzCompactManifestTest.javaClass.getResourceAsStream("/musicbrainz-compact-shard-synthetic.properties")).use { load(it) }
    }
    private val shard=Base64.getDecoder().decode(fixture.getProperty("payload_base64"))
    private val genre=UUID.fromString(fixture.getProperty("genre_mbid"))
    private val tag=fixture.getProperty("exact_tag")
    private val snapshot=fixture.getProperty("snapshot").toLong()
    private val now=snapshot+60
    private val digest=MessageDigest.getInstance("SHA-256").digest(shard)
    private data class Entry(val id:UUID,val tag:String,val target:Int,val size:Int,val digest:ByteArray)
    private fun entry(target:Int=12,id:UUID=genre,name:String=tag)=Entry(id,name,target,shard.size,digest)
    private fun manifest(generation:Long=2,time:Long=snapshot,entries:List<Entry> = listOf(entry())):ByteArray {
        val output=ByteArrayOutputStream()
        DataOutputStream(output).use { out ->
            out.write("ARIAMBMF".toByteArray(Charsets.US_ASCII))
            out.writeShort(1)
            out.writeLong(generation)
            out.writeLong(time)
            out.writeShort(entries.size)
            entries.forEach { e ->
                out.writeLong(e.id.mostSignificantBits)
                out.writeLong(e.id.leastSignificantBits)
                val name=e.tag.toByteArray(Charsets.UTF_8)
                out.writeShort(name.size)
                out.write(name)
                out.writeShort(e.target)
                out.writeInt(e.size)
                out.write(e.digest)
            }
        }
        return output.toByteArray()
    }
    private fun sign(data:ByteArray,k:KeyPair=key)=Signature.getInstance("SHA256withECDSA").run {
        initSign(k.private);update(data);sign()
    }
    private fun read(data:ByteArray,floor:MusicBrainzManifestFloor?=null,
                     signature:ByteArray=sign(data),allowed:()->Boolean={true}) =
        MusicBrainzCompactManifestVerifier.verify(data,signature,key.public,floor,now,3600,allowed)
    private fun accepted(data:ByteArray=manifest())=(read(data) as MusicBrainzManifestRead.Available).manifest
    private fun reject(actual:MusicBrainzManifestRead,reason:MusicBrainzManifestRejection)=
        assertEquals(MusicBrainzManifestRead.Rejected(reason),actual)
    private fun rejectShard(actual:MusicBrainzManifestShardAdmission,reason:MusicBrainzManifestRejection)=
        assertEquals(MusicBrainzManifestShardAdmission.ManifestRejected(reason),actual)

    @Test fun pinnedSignatureBindsShardBytesScopeAndLength() {
        val m=accepted()
        assertEquals(2L,m.floor.generation)
        val result=MusicBrainzCompactManifestVerifier.readShard(m,genre,tag,12,shard,now,3600){true}
        assertEquals(15,(result as MusicBrainzCompactShardRead.Available).shard.candidates.size)
        val changed=shard.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
        assertEquals(MusicBrainzCompactShardRejection.DIGEST_MISMATCH,
            (MusicBrainzCompactManifestVerifier.readShard(m,genre,tag,12,changed,now,3600){true}
                as MusicBrainzCompactShardRead.Rejected).reason)
        assertEquals(MusicBrainzCompactShardRejection.SCOPE_MISMATCH,
            (MusicBrainzCompactManifestVerifier.readShard(m,genre,"other",12,shard,now,3600){true}
                as MusicBrainzCompactShardRead.Rejected).reason)
    }

    @Test fun expandedCompleteTieRemainsSignedAndBounded() {
        fun tie(count:Int, claimedTied:Int=count):ByteArray {
            val output=ByteArrayOutputStream()
            DataOutputStream(output).use { out ->
                out.write("ARIAMBTG".toByteArray(Charsets.US_ASCII))
                out.writeShort(1); out.writeLong(snapshot)
                out.writeLong(genre.mostSignificantBits); out.writeLong(genre.leastSignificantBits)
                val name=tag.toByteArray(Charsets.UTF_8)
                out.writeShort(name.size); out.write(name)
                out.writeShort(12); out.writeInt(count); out.writeInt(1)
                out.writeShort(0); out.writeShort(claimedTied); out.writeShort(count)
                for (i in 1..count) {
                    out.writeLong(0L); out.writeLong(i.toLong())
                    out.writeInt(1); out.writeShort(1)
                    out.writeLong(0L); out.writeLong(10000L+i)
                }
            }
            return output.toByteArray()
        }
        fun verify(bytes:ByteArray):MusicBrainzCompactShardRead {
            val m=accepted(manifest(entries=listOf(entry().copy(size=bytes.size,
                digest=MessageDigest.getInstance("SHA-256").digest(bytes)))))
            return MusicBrainzCompactManifestVerifier.readShard(m,genre,tag,12,bytes,now,3600){true}
        }
        val expanded=verify(tie(2212)) as MusicBrainzCompactShardRead.Available
        assertEquals(2212,expanded.shard.candidates.size)
        assertEquals(2212,expanded.shard.tiedAtCutoff)
        assertEquals(MusicBrainzCompactShardRead.Rejected(MusicBrainzCompactShardRejection.INVALID_FORMAT),
            verify(tie(2305)))
        assertEquals(MusicBrainzCompactShardRead.Rejected(MusicBrainzCompactShardRejection.INVALID_FORMAT),
            verify(tie(2212,2211)))
    }

    @Test fun replacingBothManifestAndShardChecksumDoesNotAuthenticate() {
        val original=manifest()
        val altered=manifest(entries=listOf(entry().copy(digest=ByteArray(32))))
        reject(read(altered,signature=sign(original)),MusicBrainzManifestRejection.INVALID_SIGNATURE)
        val other=KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        reject(read(altered,signature=sign(altered,other)),MusicBrainzManifestRejection.INVALID_SIGNATURE)
    }

    @Test fun rollbackAndSameGenerationEquivocationFailEvenWhenSigned() {
        val first=manifest()
        val floor=accepted(first).floor
        reject(read(manifest(generation=1),floor),MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
        reject(read(manifest(generation=3,time=snapshot-1),floor),MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
        reject(read(manifest(entries=listOf(entry(),entry(24))),floor),MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
        assertTrue(read(first,floor) is MusicBrainzManifestRead.Available)
        assertTrue(read(manifest(generation=3),floor) is MusicBrainzManifestRead.Available)
    }

    @Test fun invalidEntryOrderingAliasesAndDuplicatesFailClosed() {
        val other=UUID(0x4000L,Long.MIN_VALUE+999L)
        for (entries in listOf(listOf(entry(),entry()),listOf(entry(24),entry()),
            listOf(entry(),entry(24,name="other")),listOf(entry(),entry(id=other)),
            listOf(entry(name=tag.uppercase())),listOf(entry(target=13)),listOf(entry().copy(size=0)))) {
            reject(read(manifest(entries=entries)),MusicBrainzManifestRejection.INVALID_FORMAT)
        }
    }

    @Test fun staleFutureAndRevokedManifestNeverReachConsumer() {
        reject(read(manifest(time=now+1)),MusicBrainzManifestRejection.STALE_OR_FUTURE)
        reject(read(manifest(time=now-3601)),MusicBrainzManifestRejection.STALE_OR_FUTURE)
        reject(read(manifest(),allowed={false}),MusicBrainzManifestRejection.NOT_AUTHORIZED)
        var checks=0
        reject(read(manifest(),allowed={++checks==1}),MusicBrainzManifestRejection.NOT_AUTHORIZED)
        assertEquals(2,checks)
    }

    @Test fun signedMalformedOrOversizedEnvelopeIsNotAccepted() {
        val data=manifest()
        reject(read(data+byteArrayOf(0)),MusicBrainzManifestRejection.INVALID_FORMAT)
        reject(read(data.copyOf(data.size-1)),MusicBrainzManifestRejection.INVALID_FORMAT)
        reject(read(ByteArray(MusicBrainzCompactManifestVerifier.MAX_BYTES+1)),MusicBrainzManifestRejection.SIZE_LIMIT)
    }

    @Test fun durableFloorRequiresEnrollmentAndRejectsRollbackAfterReopen() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor")
        try {
            val first=manifest()
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                store.admitShard(first,sign(first),shard,genre,tag,12,now,3600){true})
            val admitted=store.admitShard(first,sign(first),shard,genre,tag,12,now,3600,true){true}
                as MusicBrainzManifestShardAdmission.Available
            val reopened=MusicBrainzManifestFloorStore(directory,key.public)
            assertTrue(reopened.admitShard(first,sign(first),shard,genre,tag,12,now,3600){true}
                is MusicBrainzManifestShardAdmission.Available)
            val older=manifest(generation=1)
            rejectShard(reopened.admitShard(older,sign(older),shard,genre,tag,12,now,3600){true},
                MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
            val divergent=manifest(entries=listOf(entry(),entry(24)))
            rejectShard(reopened.admitShard(divergent,sign(divergent),shard,genre,tag,12,now,3600){true},
                MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
            assertTrue(reopened.readShard(admitted.manifest,genre,tag,12,shard,now,3600){true}
                is MusicBrainzCompactShardRead.Available)
            val newer=manifest(generation=3)
            assertTrue(reopened.admitShard(newer,sign(newer),shard,genre,tag,12,now,3600){true}
                is MusicBrainzManifestShardAdmission.Available)
            assertNull(store.readShard(admitted.manifest,genre,tag,12,shard,now,3600){true})
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun corruptMissingAndRevokedFloorNeverResetAutomatically() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor")
        try {
            val data=manifest()
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            var checks=0
            rejectShard(store.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true){++checks<3},
                MusicBrainzManifestRejection.NOT_AUTHORIZED)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                store.admitShard(data,sign(data),shard,genre,tag,12,now,3600){true})
            assertTrue(store.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true){true}
                is MusicBrainzManifestShardAdmission.Available)
            val floor=directory.resolve("musicbrainz-manifest.floor")
            java.nio.file.Files.write(floor,byteArrayOf(1,2,3))
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                store.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true){true})
            java.nio.file.Files.delete(floor)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                store.admitShard(data,sign(data),shard,genre,tag,12,now,3600){true})
        } finally {
            directory.toFile().deleteRecursively()
        }
    }


    @Test fun pythonManifestAndExternalSignatureInteroperate() {
        // Dedicated CI generates an ephemeral P-256 key and signs Python bytes
        // with OpenSSL. Ordinary Android unit runs need no external fixture.
        org.junit.Assume.assumeTrue(System.getenv("ARIA_MB_MANIFEST_CROSS_LANGUAGE") == "1")
        val cross=Properties().apply {
            requireNotNull(this@MusicBrainzCompactManifestTest.javaClass
                .getResourceAsStream("/musicbrainz-manifest-cross-language.properties")).use { load(it) }
        }
        fun decoded(name:String)=Base64.getDecoder().decode(requireNotNull(cross.getProperty(name)))
        val payload=decoded("manifest_base64")
        assertArrayEquals(manifest(),payload)
        val publicKey=java.security.KeyFactory.getInstance("EC").generatePublic(
            java.security.spec.X509EncodedKeySpec(decoded("public_key_base64")),
        )
        val signature=decoded("signature_base64")
        val result=MusicBrainzCompactManifestVerifier.verify(payload,signature,publicKey,null,now,3600){true}
            as MusicBrainzManifestRead.Available
        assertEquals(cross.getProperty("manifest_sha256"),result.manifest.floor.manifestSha256)
        assertEquals(15,(MusicBrainzCompactManifestVerifier.readShard(
            result.manifest,genre,tag,12,shard,now,3600){true} as MusicBrainzCompactShardRead.Available)
            .shard.candidates.size)
        val changed=payload.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
        reject(MusicBrainzCompactManifestVerifier.verify(changed,signature,publicKey,null,now,3600){true},
            MusicBrainzManifestRejection.INVALID_SIGNATURE)
    }


    @Test fun signedSessionResolvesOnlyAuthenticatedCandidates() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-session")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest()
            val candidates=(MusicBrainzCompactManifestVerifier.readShard(
                accepted(data),genre,tag,12,shard,now,3600){true} as MusicBrainzCompactShardRead.Available)
                .shard.candidates.associateBy { it.recordingMbid }
            suspend fun run(bytes:ByteArray=shard,signature:ByteArray=sign(data)) =
                resolveMusicBrainzSignedShard(store,data,signature,bytes,genre,tag,12,3,5,3600,{now},true,{true}) { id ->
                    val row=candidates.getValue(id)
                    MusicBrainzShardLookup.Observed(MusicBrainzShardCurrentProof(
                        id,"Song","Artist",row.orderedArtistMbids,
                        MusicBrainzRecordingTagEvidence(tag,row.netVotes),false,genre,now,UUID.randomUUID(),"Album",
                    ))
                }
            val result=run() as MusicBrainzSignedShardSessionResult.Resolved
            assertEquals(accepted(data).entries.single().descriptor,result.descriptor)
            assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED,result.result.status)
            assertEquals(3,result.result.candidates.size)
            assertTrue(store.isCurrent(result.floor))
            val changed=shard.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
            assertEquals(MusicBrainzSignedShardSessionResult.ShardRejected(MusicBrainzCompactShardRejection.DIGEST_MISMATCH),run(changed))
            assertEquals(MusicBrainzSignedShardSessionResult.ManifestRejected(MusicBrainzManifestRejection.INVALID_SIGNATURE),
                run(signature=sign(manifest(generation=3))))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun signedSessionDiscardsResultsWhenGenerationChangesDuringLookup() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-session")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest()
            val newer=manifest(generation=3)
            var calls=0
            val r=resolveMusicBrainzSignedShard(store,data,sign(data),shard,genre,tag,12,3,5,3600,{now},true,{true}) {
                calls++
                assertTrue(store.admitShard(newer,sign(newer),shard,genre,tag,12,now,3600,true){true}
                    is MusicBrainzManifestShardAdmission.Available)
                MusicBrainzShardLookup.Unavailable
            }
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,r)
            assertEquals(1,calls)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun signedSessionStopsAfterAuthorizationRevocation() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-session")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest()
            var allowed=true
            var calls=0
            val r=resolveMusicBrainzSignedShard(store,data,sign(data),shard,genre,tag,12,3,5,3600,{now},true,{allowed}) {
                calls++
                allowed=false
                MusicBrainzShardLookup.Unavailable
            }
            assertEquals(MusicBrainzSignedShardSessionResult.ManifestRejected(MusicBrainzManifestRejection.NOT_AUTHORIZED),r)
            assertEquals(1,calls)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }


    @Test fun signedSessionCallsExactBoundedProviderAdapter() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-adapter-session")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest()
            val candidates=(MusicBrainzCompactManifestVerifier.readShard(
                accepted(data),genre,tag,12,shard,now,3600){true} as MusicBrainzCompactShardRead.Available)
                .shard.candidates.associateBy { it.recordingMbid }
            val calls=mutableListOf<String>()
            var lastRecording:UUID?=null
            val release=UUID.fromString("00000000-0000-4000-8000-00000000a001")
            val group=UUID.fromString("00000000-0000-4000-8000-00000000a002")
            val track=UUID.fromString("00000000-0000-4000-8000-00000000a003")
            val transport=object:MusicBrainzTransport,BoundedMusicBrainzTransport {
                override suspend fun get(path:String,parameters:Map<String,String>,userAgent:String):String =
                    error("unbounded transport forbidden")
                override suspend fun getLimited(path:String,parameters:Map<String,String>,userAgent:String,maxResponseBytes:Long):String {
                    assertEquals(MUSICBRAINZ_BOUNDED_RESPONSE_MAX_BYTES,maxResponseBytes)
                    calls+=path
                    if(path.startsWith("recording/")) {
                        val row=candidates.getValue(UUID.fromString(path.substringAfter('/')))
                        lastRecording=row.recordingMbid
                        val credits=row.orderedArtistMbids.joinToString(",","[","]"){ """{"name":"Artist","artist":{"id":"$it","name":"Artist"}}""" }
                        return """{"id":"${row.recordingMbid}","title":"Song","video":false,"tags":[{"name":"$tag","count":${row.netVotes}}],"artist-credit":$credits,"releases":[{"id":"$release","status":"Official","release-group":{"id":"$group","primary-type":"Album"}}]}"""
                    }
                    assertEquals("release/$release",path)
                    return """{"id":"$release","status":"Official","release-group":{"id":"$group","primary-type":"Album"},"media":[{"tracks":[{"id":"$track","position":1,"recording":{"id":"$lastRecording"}}]}]}"""
                }
            }
            val adapter=MusicBrainzShardLookupAdapter(authorizedMusicBrainzClient(
                transport,rateLimiter=MusicBrainzRateLimiter(delayMillis={}),
            ), clock={now})
            val result=resolveMusicBrainzSignedShard(store,data,sign(data),shard,genre,tag,12,2,4,3600,{now},true,{true}) {
                adapter.lookup(it,tag) { true }
            } as MusicBrainzSignedShardSessionResult.Resolved
            assertEquals(MusicBrainzShardResolutionStatus.TARGET_REACHED,result.result.status)
            assertEquals(2,result.result.candidates.size)
            assertEquals(4,calls.size)
            assertEquals(result.result.candidates.map { "recording/${it.candidate.recordingMbid}" },
                calls.filter { it.startsWith("recording/") })
            assertTrue(result.result.candidates.all { it.officialAudioRelease==release })
            assertTrue(result.result.candidates.all { it.observedAtEpochSeconds==now })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }


    @Test fun concurrentManifestAdmissionsNeverMoveTheFloorBackwards() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor-race")
        try {
            val older=manifest(generation=2)
            val newer=manifest(generation=3)
            val start=java.util.concurrent.CountDownLatch(1)
            val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val first=pool.submit<MusicBrainzManifestShardAdmission> {
                    start.await()
                    MusicBrainzManifestFloorStore(directory,key.public)
                        .admitShard(older,sign(older),shard,genre,tag,12,now,3600,true){true}
                }
                val second=pool.submit<MusicBrainzManifestShardAdmission> {
                    start.await()
                    MusicBrainzManifestFloorStore(directory,key.public)
                        .admitShard(newer,sign(newer),shard,genre,tag,12,now,3600,true){true}
                }
                start.countDown()
                first.get(30,java.util.concurrent.TimeUnit.SECONDS)
                val advanced=second.get(30,java.util.concurrent.TimeUnit.SECONDS)
                assertTrue(advanced is MusicBrainzManifestShardAdmission.Available)
                val reopened=MusicBrainzManifestFloorStore(directory,key.public)
                val finalFloor=(advanced as MusicBrainzManifestShardAdmission.Available).manifest.floor
                assertTrue(reopened.isCurrent(finalFloor))
                assertEquals(3L,finalFloor.generation)
                rejectShard(reopened.admitShard(older,sign(older),shard,genre,tag,12,now,3600){true},
                    MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
            } finally {
                pool.shutdownNow()
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun missingStorageDirectoryCannotSilentlyEnrollOrAdmit() {
        val parent=java.nio.file.Files.createTempDirectory("mb-floor-missing")
        try {
            val missing=parent.resolve("not-created")
            val store=MusicBrainzManifestFloorStore(missing,key.public)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                store.admitShard(manifest(),sign(manifest()),shard,genre,tag,12,now,3600,true){true})
            assertFalse(java.nio.file.Files.exists(missing))
        } finally {
            parent.toFile().deleteRecursively()
        }
    }


    @Test fun corruptRequestedShardDoesNotAdvanceTheDurableFloor() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor-shard")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest(generation=2)
            val corrupt=shard.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() }
            assertEquals(
                MusicBrainzManifestShardAdmission.ShardRejected(MusicBrainzCompactShardRejection.DIGEST_MISMATCH),
                store.admitShard(data,sign(data),corrupt,genre,tag,12,now,3600,true){true},
            )
            assertFalse(store.isCurrent(accepted(data).floor))
            assertNull(store.currentFloor())
            val older=manifest(generation=1)
            assertTrue(store.admitShard(older,sign(older),shard,genre,tag,12,now,3600,true){true}
                is MusicBrainzManifestShardAdmission.Available)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun validRequestedShardAndManifestAdvanceFloorTogether() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor-shard")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest(generation=2)
            val result=store.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true){true}
            assertTrue(result is MusicBrainzManifestShardAdmission.Available)
            val admitted=(result as MusicBrainzManifestShardAdmission.Available)
            assertTrue(store.isCurrent(admitted.manifest.floor))
            assertEquals(admitted.manifest.floor,store.currentFloor())
            assertEquals(15,admitted.shard.shard.candidates.size)
            val older=manifest(generation=1)
            rejectShard(store.admitShard(older,sign(older),shard,genre,tag,12,now,3600){true},
                MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }


    @Test fun oversizedBundleIsRejectedBeforeAnyFloorCommit() {
        val directory=java.nio.file.Files.createTempDirectory("mb-bundle-size")
        try {
            val store=MusicBrainzManifestFloorStore(directory,key.public)
            val data=manifest()
            val oversized=ByteArray(32_000_001)
            assertEquals(
                MusicBrainzManifestBundleAdmission.ShardRejected(-1,MusicBrainzCompactShardRejection.SIZE_LIMIT),
                store.admitBundle(data,sign(data),listOf(oversized),now,3600,true){true},
            )
            assertEquals(MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled,
                store.admitBundle(data,sign(data),listOf(shard),now,3600){true})
        } finally {
            directory.toFile().deleteRecursively()
        }
    }


    @Test fun bundleAndShardRevocationBeforeCommitLeaveFloorUnchanged() {
        val bundleDirectory=java.nio.file.Files.createTempDirectory("mb-bundle-revoked")
        try {
            val store=MusicBrainzManifestFloorStore(bundleDirectory,key.public)
            val data=manifest()
            var checks=0
            val result=store.admitBundle(data,sign(data),listOf(shard),now,3600,true) { ++checks < 6 }
            assertEquals(MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            ),result)
            assertEquals(6,checks)
            assertNull(store.currentFloor())
            assertFalse(java.nio.file.Files.exists(bundleDirectory.resolve("musicbrainz-manifest.floor")))
        } finally {
            bundleDirectory.toFile().deleteRecursively()
        }
        val shardDirectory=java.nio.file.Files.createTempDirectory("mb-shard-revoked")
        try {
            val store=MusicBrainzManifestFloorStore(shardDirectory,key.public)
            val data=manifest()
            var checks=0
            val result=store.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true) { ++checks < 6 }
            assertEquals(MusicBrainzManifestShardAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED,
            ),result)
            assertEquals(6,checks)
            assertNull(store.currentFloor())
            assertFalse(java.nio.file.Files.exists(shardDirectory.resolve("musicbrainz-manifest.floor")))
        } finally {
            shardDirectory.toFile().deleteRecursively()
        }
    }

    @Test fun directorySyncFailureAfterAtomicReplaceRollsBackPreviousFloor() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor-sync-rollback")
        try {
            val initial=MusicBrainzManifestFloorStore(directory,key.public)
            val first=manifest(generation=1)
            assertTrue(initial.admitShard(first,sign(first),shard,genre,tag,12,now,3600,true){true}
                is MusicBrainzManifestShardAdmission.Available)
            val previous=initial.currentFloor()
            assertEquals(1L,previous?.generation)

            var syncCalls=0
            val faulted=MusicBrainzManifestFloorStore(directory,key.public) { path ->
                if (++syncCalls==1) throw IOException("injected post-replace directory sync failure")
                java.nio.channels.FileChannel.open(path,java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            }
            val next=manifest(generation=2)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                faulted.admitShard(next,sign(next),shard,genre,tag,12,now,3600,true){true})
            assertEquals("rollback must restore the exact prior generation",previous,faulted.currentFloor())
            assertEquals("the failed next generation must not remain the current floor",1L,
                faulted.currentFloor()?.generation)
            assertEquals("the post-replace failure and rollback each require a directory sync",2,syncCalls)
            val names=java.nio.file.Files.list(directory).use { stream -> stream.map { it.fileName.toString() }.toList() }
            assertFalse("temporary floor files must be cleaned",names.any { it.startsWith(".manifest-floor-") })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun firstEnrollmentSyncFailureRemovesUncommittedFloor() {
        val directory=java.nio.file.Files.createTempDirectory("mb-floor-first-sync-rollback")
        try {
            var syncCalls=0
            val faulted=MusicBrainzManifestFloorStore(directory,key.public) { path ->
                if (++syncCalls==1) throw IOException("injected first-enrollment directory sync failure")
                java.nio.channels.FileChannel.open(path,java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            }
            val data=manifest(generation=1)
            assertEquals(MusicBrainzManifestShardAdmission.StorageUnavailableOrNotEnrolled,
                faulted.admitShard(data,sign(data),shard,genre,tag,12,now,3600,true){true})
            assertNull("failed first enrollment must leave no readable floor",faulted.currentFloor())
            assertFalse("failed first enrollment must remove the replaced floor file",
                java.nio.file.Files.exists(directory.resolve("musicbrainz-manifest.floor")))
            assertEquals(2,syncCalls)
            val names=java.nio.file.Files.list(directory).use { stream -> stream.map { it.fileName.toString() }.toList() }
            assertFalse(names.any { it.startsWith(".manifest-floor-") })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun durableBundleReopensAndRejectsCorruptionWithoutRollback() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed")
        try {
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val first=manifest(generation=1)
            assertEquals(MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled,
                store.install(first,sign(first),listOf(shard),now,3600){true})
            val initial=store.install(first,sign(first),listOf(shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            val reopened=MusicBrainzDurableBundleStore(directory,key.public)
            val read=reopened.readCurrent(now,3600){true} as MusicBrainzManifestBundleAdmission.Available
            assertEquals(initial.manifest,read.manifest)
            assertEquals(15,read.shards.single().shard.candidates.size)
            val next=manifest(generation=2)
            val advanced=reopened.install(next,sign(next),listOf(shard),now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available
            assertFalse(store.isCurrent(initial.manifest.floor))
            assertNull(reopened.readCurrent(now,3600){false})
            assertNull(reopened.readCurrent(now+3601,3600){true})
            val installed=directory.resolve("musicbrainz-bundle-${advanced.manifest.floor.manifestSha256}.bin")
            val corrupt=java.nio.file.Files.readAllBytes(installed)
            corrupt[corrupt.lastIndex]=(corrupt.last().toInt() xor 1).toByte()
            java.nio.file.Files.write(installed,corrupt)
            assertNull(reopened.readCurrent(now,3600){true})
            assertTrue(reopened.isCurrent(advanced.manifest.floor))
            assertEquals(MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.ROLLBACK_OR_EQUIVOCATION),
                reopened.install(first,sign(first),listOf(shard),now,3600){true})
            assertTrue(reopened.install(next,sign(next),listOf(shard),now,3600){true}
                is MusicBrainzManifestBundleAdmission.Available)
            assertEquals(advanced.manifest,(reopened.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
            java.nio.file.Files.delete(installed)
            assertNull(reopened.readCurrent(now,3600){true})
            assertTrue(reopened.isCurrent(advanced.manifest.floor))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun durableBundleSyncFailureAndRevocationNeverAdvanceFloor() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-fault")
        try {
            val first=manifest(generation=1)
            val next=manifest(generation=2)
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val initial=store.install(first,sign(first),listOf(shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            val faulted=MusicBrainzDurableBundleStore(directory,key.public) {
                throw IOException("injected bundle directory sync failure")
            }
            assertEquals(MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled,
                faulted.install(next,sign(next),listOf(shard),now,3600){true})
            val reopened=MusicBrainzDurableBundleStore(directory,key.public)
            assertEquals(initial.manifest,(reopened.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
            var authorized=true
            val revoked=MusicBrainzDurableBundleStore(directory,key.public) { path ->
                java.nio.channels.FileChannel.open(path,java.nio.file.StandardOpenOption.READ).use { it.force(true) }
                authorized=false
            }
            assertEquals(MusicBrainzManifestBundleAdmission.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED),
                revoked.install(next,sign(next),listOf(shard),now,3600){authorized})
            assertTrue(reopened.isCurrent(initial.manifest.floor))
            assertFalse(reopened.isCurrent(accepted(next).floor))
            assertEquals(initial.manifest,(reopened.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
            val names=java.nio.file.Files.list(directory).use { stream -> stream.map { it.fileName.toString() }.toList() }
            assertFalse(names.any { it.startsWith(".mb-bundle-") })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun durableBundleRejectsIncompleteOrInvalidShardBeforePersistence() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-invalid")
        try {
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val data=manifest(entries=listOf(entry(),entry(24)))
            assertEquals(MusicBrainzManifestBundleAdmission.ShardRejected(
                -1,MusicBrainzCompactShardRejection.SCOPE_MISMATCH),
                store.install(data,sign(data),listOf(shard),now,3600,true){true})
            val rejected=store.install(data,sign(data),listOf(shard,shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.ShardRejected
            assertEquals(1,rejected.index)
            assertNull(store.readCurrent(now,3600){true})
            val names=java.nio.file.Files.list(directory).use { stream -> stream.map { it.fileName.toString() }.toList() }
            assertFalse(names.any { it.startsWith("musicbrainz-bundle-") || it=="musicbrainz-manifest.floor" })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun durableBundleInstallsMultipleDistinctAuthenticatedShards() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-multi")
        try {
            val otherGenre=UUID(1L,2L)
            val otherTag="synthetic second"
            val recording=UUID(3L,4L)
            val artist=UUID(5L,6L)
            val output=ByteArrayOutputStream()
            DataOutputStream(output).use { out ->
                out.write("ARIAMBTG".toByteArray(Charsets.US_ASCII))
                out.writeShort(1)
                out.writeLong(snapshot)
                out.writeLong(otherGenre.mostSignificantBits)
                out.writeLong(otherGenre.leastSignificantBits)
                val tagBytes=otherTag.toByteArray(Charsets.UTF_8)
                out.writeShort(tagBytes.size)
                out.write(tagBytes)
                out.writeShort(12)
                out.writeInt(1) // entire eligible population, below target
                out.writeInt(0) // no cutoff
                out.writeShort(0)
                out.writeShort(0)
                out.writeShort(1)
                out.writeLong(recording.mostSignificantBits)
                out.writeLong(recording.leastSignificantBits)
                out.writeInt(2)
                out.writeShort(1)
                out.writeLong(artist.mostSignificantBits)
                out.writeLong(artist.leastSignificantBits)
            }
            val second=output.toByteArray()
            val other=Entry(otherGenre,otherTag,12,second.size,MessageDigest.getInstance("SHA-256").digest(second))
            val ordered=listOf(entry() to shard,other to second).sortedBy { it.first.id.toString() }
            val entries=ordered.map { it.first }
            val payloads=ordered.map { it.second }
            val data=manifest(entries=entries)
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            assertTrue(store.install(data,sign(data),payloads.reversed(),now,3600,true){true}
                is MusicBrainzManifestBundleAdmission.ShardRejected)
            assertNull(store.readCurrent(now,3600){true})
            val installed=store.install(data,sign(data),payloads,now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            val read=MusicBrainzDurableBundleStore(directory,key.public).readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available
            assertEquals(installed.manifest,read.manifest)
            assertEquals(read.manifest.entries.map { it.descriptor },read.shards.map { it.shard.descriptor })
            assertEquals(16,read.shards.sumOf { it.shard.candidates.size })
            val sparse=read.shards.single { it.shard.descriptor.genreMbid==otherGenre }.shard
            assertTrue(sparse.underfilled)
            assertEquals(recording,sparse.candidates.single().recordingMbid)
            assertEquals(listOf(artist),sparse.candidates.single().orderedArtistMbids)
            assertEquals(2,sparse.candidates.single().netVotes)
            val next=manifest(generation=3,entries=entries)
            val damaged=payloads.mapIndexed { index,bytes ->
                if (index==1) bytes.copyOf().also { it[it.lastIndex]=(it.last().toInt() xor 1).toByte() } else bytes
            }
            assertEquals(MusicBrainzManifestBundleAdmission.ShardRejected(1,MusicBrainzCompactShardRejection.DIGEST_MISMATCH),
                store.install(next,sign(next),damaged,now,3600){true})
            assertEquals(installed.manifest,(store.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun durableBundleFloorSyncFailureAfterPackagePersistenceRetainsPriorGeneration() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-floor-fault")
        try {
            val first=manifest(generation=1)
            val next=manifest(generation=2)
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val initial=store.install(first,sign(first),listOf(shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            var floorSyncCalls=0
            val faulted=MusicBrainzDurableBundleStore(directory,key.public,syncFloorDirectory={ path ->
                if (++floorSyncCalls==1) throw IOException("injected floor sync after package persistence")
                java.nio.channels.FileChannel.open(path,java.nio.file.StandardOpenOption.READ).use { it.force(true) }
            })
            assertEquals(MusicBrainzManifestBundleAdmission.StorageUnavailableOrNotEnrolled,
                faulted.install(next,sign(next),listOf(shard),now,3600){true})
            assertEquals(2,floorSyncCalls)
            val nextFloor=accepted(next).floor
            assertTrue(java.nio.file.Files.exists(directory.resolve("musicbrainz-bundle-${nextFloor.manifestSha256}.bin")))
            val reopened=MusicBrainzDurableBundleStore(directory,key.public)
            assertTrue(reopened.isCurrent(initial.manifest.floor))
            assertFalse(reopened.isCurrent(nextFloor))
            val cleanup=reopened.cleanupUnreferencedBundles()!!
            assertEquals(1,cleanup.removedBundles)
            assertFalse(java.nio.file.Files.exists(directory.resolve("musicbrainz-bundle-${nextFloor.manifestSha256}.bin")))
            assertEquals(initial.manifest,(reopened.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
            assertTrue(reopened.install(next,sign(next),listOf(shard),now,3600){true}
                is MusicBrainzManifestBundleAdmission.Available)
            assertEquals(nextFloor,(reopened.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest.floor)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun installedSessionCannotEnrollOrResolveDifferentScope() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-session")
        try {
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val data=manifest()
            val verified=accepted(data)
            val descriptor=verified.entries.single().descriptor
            var lookups=0
            suspend fun resolve(expected:MusicBrainzCompactShardDescriptor=descriptor,
                                floor:MusicBrainzManifestFloor=verified.floor,
                                current:()->Boolean={true},allowed:()->Boolean={true}) =
                resolveInstalledMusicBrainzShard(store,floor,expected,1,1,3600,{now},allowed,current) {
                    lookups++
                    MusicBrainzShardLookup.Unavailable
                }
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,resolve())
            assertEquals(0,lookups)
            assertNull(store.readCurrent(now,3600){true})
            assertTrue(store.install(data,sign(data),listOf(shard),now,3600,true){true}
                is MusicBrainzManifestBundleAdmission.Available)
            for (wrong in listOf(descriptor.copy(exactTag="other"),descriptor.copy(target=24),
                descriptor.copy(genreMbid=UUID(5,6)),descriptor.copy(sha256="0".repeat(64)))) {
                assertEquals(MusicBrainzSignedShardSessionResult.ShardRejected(
                    MusicBrainzCompactShardRejection.SCOPE_MISMATCH),resolve(expected=wrong))
            }
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,
                resolve(floor=accepted(manifest(generation=3)).floor))
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,resolve(current={false}))
            assertEquals(MusicBrainzSignedShardSessionResult.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED),resolve(allowed={false}))
            assertEquals(0,lookups)
            assertTrue(store.isCurrent(verified.floor))
            val observed=resolve() as MusicBrainzSignedShardSessionResult.Resolved
            assertEquals(descriptor,observed.descriptor)
            assertEquals(verified.floor,observed.floor)
            assertEquals(1,lookups)
            assertEquals(MusicBrainzShardResolutionStatus.PARTIAL_SOURCE,observed.result.status)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun installedSessionDropsObservationWhenRequestOrFloorChangesDuringLookup() = kotlinx.coroutines.runBlocking {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-session-race")
        try {
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val data=manifest(generation=1)
            val installed=store.install(data,sign(data),listOf(shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            val descriptor=installed.manifest.entries.single().descriptor
            val candidates=installed.shards.single().shard.candidates.associateBy { it.recordingMbid }
            var lookups=0
            suspend fun resolve(current:()->Boolean={true},allowed:()->Boolean={true},change:()->Unit={}) =
                resolveInstalledMusicBrainzShard(store,installed.manifest.floor,descriptor,2,2,3600,{now},allowed,current) { id ->
                    lookups++
                    change()
                    val row=candidates.getValue(id)
                    MusicBrainzShardLookup.Observed(MusicBrainzShardCurrentProof(
                        id,"Song","Artist",row.orderedArtistMbids,
                        MusicBrainzRecordingTagEvidence(tag,row.netVotes),false,genre,now,UUID.randomUUID(),"Album",
                    ))
                }
            val good=resolve() as MusicBrainzSignedShardSessionResult.Resolved
            assertEquals(2,good.result.candidates.size)
            assertEquals(2,lookups)
            var routeCurrent=true
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,
                resolve(current={routeCurrent},change={routeCurrent=false}))
            assertEquals(3,lookups)
            var authorized=true
            assertEquals(MusicBrainzSignedShardSessionResult.ManifestRejected(
                MusicBrainzManifestRejection.NOT_AUTHORIZED),
                resolve(allowed={authorized},change={authorized=false}))
            assertEquals(4,lookups)
            val next=manifest(generation=2)
            assertEquals(MusicBrainzSignedShardSessionResult.GenerationUnavailableOrSuperseded,
                resolve(change={
                    assertTrue(store.install(next,sign(next),listOf(shard),now,3600){true}
                        is MusicBrainzManifestBundleAdmission.Available)
                }))
            assertEquals(5,lookups)
            assertTrue(store.isCurrent(accepted(next).floor))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun cleanupRetainsOnlyCurrentBundleAndDeletesAbandonedStaging() {
        val directory=java.nio.file.Files.createTempDirectory("mb-installed-cleanup")
        try {
            val store=MusicBrainzDurableBundleStore(directory,key.public)
            val first=manifest(generation=1)
            val initial=store.install(first,sign(first),listOf(shard),now,3600,true){true}
                as MusicBrainzManifestBundleAdmission.Available
            val oldPath=directory.resolve("musicbrainz-bundle-${initial.manifest.floor.manifestSha256}.bin")
            val abandoned=directory.resolve(".mb-bundle-crash.tmp")
            val abandonedFloor=directory.resolve(".manifest-floor-crash.tmp")
            val unrelated=directory.resolve("operator-note.txt")
            java.nio.file.Files.write(abandoned,byteArrayOf(1,2,3))
            java.nio.file.Files.write(abandonedFloor,byteArrayOf(7,8,9))
            java.nio.file.Files.write(unrelated,byteArrayOf(4,5,6))
            val next=manifest(generation=2)
            val latest=store.install(next,sign(next),listOf(shard),now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available
            val currentPath=directory.resolve("musicbrainz-bundle-${latest.manifest.floor.manifestSha256}.bin")
            assertTrue(java.nio.file.Files.exists(oldPath))
            assertTrue(java.nio.file.Files.exists(currentPath))
            val cleanup=store.cleanupUnreferencedBundles()!!
            assertEquals(1,cleanup.removedBundles)
            assertEquals(2,cleanup.removedTemporaryFiles)
            assertEquals(currentPath.fileName.toString(),cleanup.retainedBundleName)
            assertFalse(java.nio.file.Files.exists(oldPath))
            assertTrue(java.nio.file.Files.exists(currentPath))
            assertFalse(java.nio.file.Files.exists(abandoned))
            assertFalse(java.nio.file.Files.exists(abandonedFloor))
            assertTrue(java.nio.file.Files.exists(unrelated))
            assertEquals(latest.manifest,(store.readCurrent(now,3600){true}
                as MusicBrainzManifestBundleAdmission.Available).manifest)
            val secondCleanup=store.cleanupUnreferencedBundles()!!
            assertEquals(0,secondCleanup.removedBundles)
            assertEquals(0,secondCleanup.removedTemporaryFiles)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun androidIndexStorageIsConfinedToTheProvidedNoBackupRoot() {
        val root=java.nio.file.Files.createTempDirectory("mb-no-backup")
        val external=java.nio.file.Files.createTempDirectory("mb-external")
        try {
            val directory=musicBrainzIndexStorageDirectory(root.toFile())
            assertEquals(root.toRealPath(),directory.parent)
            assertEquals("musicbrainz-community-index",directory.fileName.toString())
            assertTrue(java.nio.file.Files.isDirectory(directory))
            assertFalse(java.nio.file.Files.exists(external.resolve("musicbrainz-community-index")))
            val linkRoot=java.nio.file.Files.createTempDirectory("mb-no-backup-link")
            try {
                java.nio.file.Files.createSymbolicLink(
                    linkRoot.resolve("musicbrainz-community-index"),external,
                )
                try {
                    musicBrainzIndexStorageDirectory(linkRoot.toFile())
                    fail("symbolic link must not redirect private index storage")
                } catch (_: IOException) { }
            } finally {
                linkRoot.toFile().deleteRecursively()
            }
        } finally {
            root.toFile().deleteRecursively()
            external.toFile().deleteRecursively()
        }
    }
}
