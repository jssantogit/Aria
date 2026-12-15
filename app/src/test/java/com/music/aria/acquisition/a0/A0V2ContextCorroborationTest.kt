package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

class A0V2ContextCorroborationTest {
    private val profile=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
        preset=A0CanonicalAcquisitionIntent.QualityPreset.HIGH_QUALITY)
    private val release="11111111-1111-4111-8111-111111111111"
    private val group="22222222-2222-4222-8222-222222222222"
    private fun slot(n:Int,title:String,strict:Boolean=false,
        edition:String=release,artist:String="Artist",album:String="Album",
        seconds:Int=180,medium:Int?=null,position:Int?=null):SoulseekBatchPlan.Entry {
        val id="33333333-3333-4333-8333-"+n.toString().padStart(12,'0')
        val track="44444444-4444-4444-8444-"+n.toString().padStart(12,'0')
        val intent=A0CanonicalAcquisitionIntent.confirmedCatalog(title=title,
            ids=A0CanonicalAcquisitionIntent.CanonicalIds(id,edition,group),
            artistCredits=listOf(artist),requestedAlbum=album,
            strictExactRelease=strict,expectedDurationSeconds=seconds,quality=profile)
        return SoulseekBatchPlan.fromPrepared(A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
            track,artist+" - "+title,intent,scope=if(strict)
                A0MusicBrainzAcquisitionCatalogReader.Scope.EXACT_EDITION else
                A0MusicBrainzAcquisitionCatalogReader.Scope.RECORDING_IN_RELEASE_CONTEXT,
            mediumNumber=medium,trackNumber=position))!!
    }
    private val target=slot(1,"Song")
    private val siblings=listOf(slot(2,"Morning"),slot(3,"Evening"),slot(4,"Sunshine"))
    private fun offer(title:String,peer:String="source",directory:String="Shared/Artist/Favorites",
        seconds:Int=180):A0ObservedCandidateHandoff.Choice {
        val socket=Socket()
        return try {
            val holder=A0ObservedCandidateHandoff(socket,"local",177,true,
                searchPhrase=target.query,requestedAlbum=target.album,
                expectedDurationSeconds=180,qualityProfile=profile,collectReleaseShadow=true)
            val file=A0SoulseekSearchFile(directory.replace('/','\\')+"\\"+title+".mp3",
                seconds*40_000L,"mp3",mapOf(0 to 320,1 to seconds))
            assertTrue(holder.offerParsed(A0SoulseekSearchResponse(peer,177,listOf(file),
                emptyList(),true,128_000,0),peer))
            holder.releaseShadowChoices().single()
        } finally { socket.close() }
    }
    @Test fun canonicalTokenSetKeepsVerifiedAliasInP37Inventory() {
        val canonical=slot(1,"NICE VERY NICE",medium=1,position=2)
        val slots=listOf(canonical)+listOf(
            slot(2,"Morning",medium=1,position=1),
            slot(3,"Evening",medium=1,position=3),
            slot(4,"Sunshine",medium=1,position=4))
        val edition=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
            "collection",release,group,slots.mapIndexed { i,entry ->
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("source-"+i,
                    checkNotNull(entry.prepared?.intent?.ids?.recordingMbid),1,
                    if(i==0)2 else if(i==1)1 else i+1,
                    if(i==0)"VERY NICE" else checkNotNull(entry.prepared?.intent?.title))
            }.sortedBy { it.trackNumber })
        val alias=checkNotNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,edition,"source-0"))
        // The cheap P37 title filter uses token sets. Removing a redundant
        // repeated token leaves the same necessary title set, so the alias is
        // retained before the stricter V2 identity extractor runs.
        assertEquals(A0ReleaseDiscoveryShadowAdapter.titleOptions(canonical.query),
            A0ReleaseDiscoveryShadowAdapter.titleOptions("Artist - VERY NICE"))
        val folder="Shared/Artist/Album"
        fun file(name:String)=A0SoulseekSearchFile(
            "$folder/$name.mp3",7_200_000,"mp3",mapOf(0 to 320,1 to 180))
        val raw=listOf(file("02 - NICE VERY NICE"),file("02 - VERY NICE"),
            file("01 - Morning"),file("03 - Evening"),file("04 - Sunshine"))
        val socket=Socket()
        try {
            val handoff=A0ObservedCandidateHandoff(socket,"local",177,true,
                searchPhrase=canonical.query,requestedAlbum=canonical.album,
                expectedDurationSeconds=canonical.durationSeconds,saveFormatsOnly=true,
                qualityProfile=profile,collectReleaseShadow=true,
                releaseQueries=slots.sortedBy { it.prepared?.trackNumber }.map { it.query },
                collectManualCandidates=false)
            assertTrue(handoff.offerParsed(A0SoulseekSearchResponse(
                "peer",177,raw,emptyList(),true,128_000,0),"peer"))
            val retained=handoff.releaseShadowChoices()
            val source=checkNotNull(retained.singleOrNull {
                it.remotePath.endsWith("02 - NICE VERY NICE.mp3")
            })
            val aliasChoice=checkNotNull(retained.singleOrNull {
                it.remotePath.endsWith("02 - VERY NICE.mp3")
            })
            val intent=checkNotNull(A0V2EvidenceExtractor.intent(canonical,profile))
            assertNotEquals(A0V2SelectionPolicy.Signal.SUPPORTED,
                A0V2EvidenceExtractor.extract(canonical,intent,aliasChoice).identity.title)
            assertEquals(A0V2SelectionPolicy.Signal.SUPPORTED,
                A0V2EvidenceExtractor.extract(canonical,intent,aliasChoice,alias).identity.title)
            assertEquals(A0V2FolderInventoryAudit.Status.COMPLETE_RELEVANT_SAMPLE,
                A0V2FolderInventoryAudit.inspect(0,source,slots,raw,retained).status)
            assertEquals(A0V2FolderInventoryAudit.Status.INCOMPLETE,
                A0V2FolderInventoryAudit.inspect(0,source,slots,raw,
                    retained.filterNot { it===aliasChoice }).status)
        } finally { socket.close() }
    }

    @Test fun verifiedSameTokenAliasRescuesOnlyBoundRecording() {
        val canonical=slot(1,"NICE VERY NICE")
        val edition=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
            "collection",release,group,(listOf(canonical)+siblings).mapIndexed { i,entry ->
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("source-"+i,
                    checkNotNull(entry.prepared?.intent?.ids?.recordingMbid),1,i+1,
                    if(i==0)"VERY NICE" else checkNotNull(entry.prepared?.intent?.title))
            })
        fun editionWithTargetTitle(title:String)=
            A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
                edition.provider,edition.sourceReleaseKey,release,group,
                listOf(A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                    "source-0",edition.slots.first().recordingMbid,1,1,title))+
                    edition.slots.drop(1))
        val alias=checkNotNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,edition,"source-0"))
        val source=offer("Artist - VERY NICE")
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(canonical,profile))
        assertNotEquals(A0V2SelectionPolicy.Signal.SUPPORTED,
            A0V2EvidenceExtractor.extract(canonical,intent,source).identity.title)
        val scored=A0V2EvidenceExtractor.extract(canonical,intent,source,alias)
        assertEquals(A0V2SelectionPolicy.Signal.SUPPORTED,scored.identity.title)
        assertFalse(scored.explicitEncodeContext)
        assertNull(alias.queryFor(slot(5,"NICE VERY NICE")))
        assertNull(alias.queryFor(slot(1,"NICE VERY NICE",artist="Other Artist")))
        assertNull(alias.queryFor(slot(1,"NICE VERY NICE",album="Other Album")))
        assertNull(alias.queryFor(slot(1,"NICE VERY NICE",seconds=181)))
        assertNull(alias.queryFor(slot(1,"NICE VERY NICE",medium=2,position=1)))
        assertNull(alias.queryFor(slot(1,"NICE VERY NICE",medium=1,position=2)))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            slot(1,"NICE VERY NICE",medium=1,position=2),edition,"source-0"))
        assertTrue(alias.matchesEdition(edition))
        val differentProvider=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.DISCOGS,
            edition.sourceReleaseKey,release,group,edition.slots)
        assertFalse(alias.matchesEdition(differentProvider))
        val original=edition.slots.first()
        val moved=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            listOf(A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                original.sourceTrackKey,original.recordingMbid,2,1,original.sourceTitle))+edition.slots.drop(1))
        assertFalse(alias.matchesEdition(moved))
        val changedSibling=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            edition.slots.dropLast(1)+A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                "new-source",edition.slots.last().recordingMbid,1,4,
                edition.slots.last().sourceTitle))
        assertFalse(alias.matchesEdition(changedSibling))
        val partial=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            edition.slots.reversed())
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(canonical,partial,"source-0"))
        assertFalse(alias.matchesEdition(partial))
        assertEquals("VERY NICE",alias.titleFor(canonical))
        val positioned=slot(1,"NICE VERY NICE",medium=1,position=1)
        val position=checkNotNull(A0V2ReceivedIdentityGate.PositionRequirement.fromAlias(
            positioned,edition,alias))
        val receiptIntent=checkNotNull(A0V2EvidenceExtractor.intent(positioned,profile))
        fun receipt(title:String,track:String?,artist:String="Artist",album:String="Album")=
            A0V2ReceivedIdentityGate.assess(receiptIntent,
                A0V2ReceivedIdentityGate.Tags(title,artist,album,track),position)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
            receipt("VERY NICE","1/4").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
            receipt("NICE VERY NICE","1/4").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,receipt("VERY NICE",null).status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("VERY NICE","2").status)
        val wrongTotal=receipt("VERY NICE","1/15")
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,wrongTotal.status)
        assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_TOTAL_CONFLICT in wrongTotal.reasons)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("VERY NICE (Live)","1").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("VERY NICE","1","Other").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("VERY NICE","1",album="Other").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,A0V2ReceivedIdentityGate.assess(
            receiptIntent,A0V2ReceivedIdentityGate.Tags("VERY NICE","Artist","Album","1")).status)
        assertNull(A0V2ReceivedIdentityGate.PositionRequirement.fromAlias(positioned,changedSibling,alias))
        assertNull(A0V2ReceivedIdentityGate.PositionRequirement.fromAlias(
            slot(1,"NICE VERY NICE",medium=1,position=2),edition,alias))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            slot(1,"NICE VERY NICE Live"),edition,"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(canonical,edition,"source-1"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(canonical,editionWithTargetTitle("Nice"),"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,editionWithTargetTitle("Very Nice Very"),"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,editionWithTargetTitle("Very Very Nice"),"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            slot(1,"Save Your Tears"),edition,"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            slot(1,"Save Save Your Tears"),edition,"source-0"))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,editionWithTargetTitle("Very Nice Nice Nice"),"source-0"))
        val mismatchedSourceTitle=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            listOf(A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                "source-0",edition.slots.first().recordingMbid,1,1,"VERY NICE (Live)"))+
                edition.slots.drop(1))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,mismatchedSourceTitle,"source-0"))
        val duplicateSourceTitle=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            listOf(edition.slots.first(),edition.slots[1].let {
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                    it.sourceTrackKey,it.recordingMbid,it.mediumNumber,it.trackNumber,"NICE VERY")
            })+edition.slots.drop(2))
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,duplicateSourceTitle,"source-0"))
        val missingSiblingTitle=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,
            edition.slots.dropLast(1)+edition.slots.last().let {
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(
                    it.sourceTrackKey,it.recordingMbid,it.mediumNumber,it.trackNumber)
            })
        assertNull(A0V2VerifiedTitleAlias.fromReconciled(
            canonical,missingSiblingTitle,"source-0"))
        val inventory=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),offer("Artist - Sunshine"))
        val report=A0V2RecoveryRound.evaluate(canonical,profile,listOf(source),siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory)),verifiedAlias=alias)
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,report.final.status)
        assertFalse(report.authorizesTransfer)
        val live=offer("Artist - VERY NICE (Live)")
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(canonical,intent,live,alias).identity.version)
    }

    @Test fun canonicalPositionDistinguishesEqualDurationLanguageVersions() {
        val original=slot(1,"Love Shot",seconds=200,medium=1,position=1)
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(original,profile))
        fun assess(filename:String)=A0V2EvidenceExtractor.extract(original,intent,
            offer(filename,seconds=200,directory="Shared/Artist/Album"))
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            assess("14 - Love Shot").identity.releaseContext)
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            assess("01x14 - Love Shot").identity.releaseContext)
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            assess("02x01 - Love Shot").identity.releaseContext)
        assertEquals(A0V2SelectionPolicy.Signal.SUPPORTED,
            assess("01 - Love Shot").identity.releaseContext)
        assertEquals(A0V2SelectionPolicy.Signal.SUPPORTED,
            assess("Love Shot").identity.releaseContext)
        val numeric=slot(1,"24/7",medium=1,position=9)
        val numericIntent=checkNotNull(A0V2EvidenceExtractor.intent(numeric,profile))
        assertNotEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(numeric,numericIntent,
                offer("24 7",directory="Shared/Artist/Album")).identity.releaseContext)
    }

    @Test fun knownEqualDurationLanguageSiblingRequiresExplicitPosition() {
        val original=slot(1,"Love Shot",seconds=200,medium=1,position=1)
        val alternate=slot(2,"Love Shot (Chinese Version)",seconds=200,medium=1,position=14)
        val reference=listOf(alternate,slot(3,"Evening",medium=1,position=3),
            slot(4,"Sunshine",medium=1,position=4))
        assertTrue(A0V2EvidenceExtractor.requiresExplicitPosition(original,reference))
        assertFalse(A0V2EvidenceExtractor.requiresExplicitPosition(original,
            listOf(slot(2,"Love Shot (Chinese Version)",seconds=230),slot(3,"Evening"),slot(4,"Sunshine"))))
        val unknown=offer("Artist - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val numbered=offer("01 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val wrong=offer("14 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(original,profile))
        assertEquals(A0V2SelectionPolicy.Signal.UNKNOWN,
            A0V2EvidenceExtractor.extract(original,intent,unknown,requireExplicitPosition=true).identity.title)
        val blocked=A0V2RecoveryRound.evaluate(original,profile,listOf(unknown),reference)
        assertNull(blocked.final.selectedIndex)
        assertEquals(0,blocked.planned)
        val selected=A0V2RecoveryRound.evaluate(original,profile,listOf(unknown,wrong,numbered),reference)
        assertEquals(2,selected.final.selectedIndex)
        assertFalse(selected.authorizesTransfer)
        val position=checkNotNull(A0V2ReceivedIdentityGate.PositionRequirement.fromReference(original,reference))
        fun tags(track:String?,disc:String?=null)=
            A0V2ReceivedIdentityGate.Tags("Love Shot","Artist","Album",track,disc)
        fun receipt(track:String?,disc:String?=null)=A0V2ReceivedIdentityGate.assess(intent,tags(track,disc),position)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,receipt("01/15").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,receipt(null).status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("14/15").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("01/15","02").status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,receipt("01/0").status)
        val different=checkNotNull(A0V2EvidenceExtractor.intent(slot(5,"Love Shot",seconds=200),profile))
        val mismatched=A0V2ReceivedIdentityGate.assess(different,tags("01/15"),position)
        assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,mismatched.status)
        assertTrue(A0V2ReceivedIdentityGate.Reason.POSITION_REFERENCE_MISMATCH in mismatched.reasons)
        val flow=A0V2AttemptLifecycle.previewObserved(original,profile,listOf(numbered),reference)
        val attempt=checkNotNull(flow.begin())
        assertTrue(flow.accepted(attempt))
        assertTrue(flow.received(attempt))
        val decoded=A0AutoPostTransferTechnicalGate.Decoded(
            A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",200_000,320,44_100,null,true)
        assertTrue(flow.validate(attempt,numbered.claim.sizeBytes,numbered.claim.sizeBytes,decoded,tags("14/15")))
        assertEquals(A0V2AttemptLifecycle.State.REJECTED,flow.state)
        assertFalse(flow.beginPublication(attempt))
        val multidisc=listOf(slot(2,"Love Shot (Chinese Version)",seconds=200,medium=2,position=1),
            slot(3,"Evening",medium=1,position=3),slot(4,"Sunshine",medium=1,position=4))
        assertTrue(A0V2EvidenceExtractor.requiresExplicitDisc(original,multidisc))
        val discRequirement=checkNotNull(A0V2ReceivedIdentityGate.PositionRequirement.fromReference(original,multidisc))
        assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,
            A0V2ReceivedIdentityGate.assess(intent,tags("1"),discRequirement).status)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
            A0V2ReceivedIdentityGate.assess(intent,tags("1","1/2"),discRequirement).status)
        assertNull(A0V2RecoveryRound.evaluate(original,profile,listOf(numbered),multidisc).final.selectedIndex)
        val correctDisc=offer("01x01 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val otherDisc=offer("02x01 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val evidence=A0V2EvidenceExtractor.extract(original,intent,correctDisc,
            requireExplicitPosition=true,requireExplicitDisc=true)
        assertEquals(A0V2SelectionPolicy.Signal.SUPPORTED,evidence.identity.title)
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(original,intent,otherDisc,
                requireExplicitPosition=true,requireExplicitDisc=true).identity.releaseContext)
    }

    @Test fun structuredTranslatedCatalogTitleRequiresPositionWithoutInferringLanguage() {
        // Synthetic identity graph with the observed bibliographic title shape.
        // No real peer claims or source-provider crosswalk are implied.
        val original=slot(1,"Love Shot",seconds=200,medium=1,position=1)
        val translated=slot(14,"宣告 (Love Shot)",seconds=200,medium=1,position=14)
        val others=(2..15).filter { it!=14 }.map {
            slot(it,"Track $it",seconds=240,medium=1,position=it)
        }
        val reference=listOf(translated)+others
        assertTrue(A0V2EvidenceExtractor.requiresExplicitPosition(original,reference))
        assertTrue(A0V2EvidenceExtractor.requiresExplicitPosition(translated,listOf(original)+others))
        assertFalse(A0V2EvidenceExtractor.requiresExplicitDisc(original,reference))
        val unknown=offer("Artist - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val wrong=offer("14 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        val numbered=offer("01 - Love Shot",seconds=200,directory="Shared/Artist/Album")
        assertNull(A0V2RecoveryRound.evaluate(original,profile,listOf(unknown),reference).final.selectedIndex)
        val decision=A0V2RecoveryRound.evaluate(original,profile,listOf(unknown,wrong,numbered),reference)
        assertEquals(2,decision.final.selectedIndex)
        assertFalse(decision.authorizesTransfer)
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(original,profile))
        val position=checkNotNull(A0V2ReceivedIdentityGate.PositionRequirement.fromReference(
            original,reference,receiptEdition(listOf(original)+reference)))
        fun assess(title:String,track:String?)=A0V2ReceivedIdentityGate.assess(intent,
            A0V2ReceivedIdentityGate.Tags(title,"Artist","Album",track),position)
        assertEquals(A0V2ReceivedIdentityGate.Status.INCONCLUSIVE,assess("Love Shot",null).status)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,assess("Love Shot","14/15").status)
        val compatible=assess("Love Shot","1/15")
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,compatible.status)
        assertFalse(compatible.provesRecordingIdentity)
        assertFalse(compatible.authorizesPublication)
        val wrongTotal=assess("Love Shot","1/14")
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,wrongTotal.status)
        assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_TOTAL_CONFLICT in wrongTotal.reasons)
        val wrongDiscTotal=A0V2ReceivedIdentityGate.assess(intent,
            A0V2ReceivedIdentityGate.Tags("Love Shot","Artist","Album","1/15","1/2"),position)
        assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,wrongDiscTotal.status)
        assertTrue(A0V2ReceivedIdentityGate.Reason.DISC_TOTAL_CONFLICT in wrongDiscTotal.reasons)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
            assess("Love Shot","1").status)
    }

    private fun receiptEdition(entries:List<SoulseekBatchPlan.Entry>)=
        A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,
            "fixture-edition",release,group,entries.map { checkNotNull(it.prepared) }
                .sortedWith(compareBy({it.mediumNumber},{it.trackNumber}))
                .mapIndexed { i,slot ->
                    A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot("fixture-"+i,
                        checkNotNull(slot.intent.ids?.recordingMbid),
                        checkNotNull(slot.mediumNumber),checkNotNull(slot.trackNumber),slot.intent.title)
                })

    @Test fun invalidOrSparseReferenceNeverSuppliesReceiptTotals() {
        val original=slot(1,"Love Shot",seconds=200,medium=1,position=1)
        val variant=slot(2,"宣告 (Love Shot)",seconds=200,medium=1,position=2)
        val third=slot(3,"Evening",medium=1,position=3)
        val fourth=slot(4,"Sunshine",medium=1,position=4)
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(original,profile))
        val full=listOf(variant,third,fourth)
        val edition=receiptEdition(listOf(original)+full)
        fun position(reference:List<SoulseekBatchPlan.Entry>,
            crosswalk:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition?=edition)=checkNotNull(
            A0V2ReceivedIdentityGate.PositionRequirement.fromReference(original,reference,crosswalk))
        val complete=position(full)
        val unproven=position(full,null)
        assertNull(unproven.trackTotal)
        assertNull(unproven.discTotal)
        assertEquals(A0V2ReceivedIdentityGate.Status.COMPATIBLE_TAGS_UNVERIFIED,
            A0V2ReceivedIdentityGate.assess(intent,
                A0V2ReceivedIdentityGate.Tags("Love Shot","Artist","Album","1/15"),unproven).status)
        // Keep the existing minimum four-slot collision context. A
        // continuous four-slot prefix of a five-slot edition proves no total.
        val fifth=slot(5,"Midnight",medium=1,position=5)
        val prefix=position(full,receiptEdition(listOf(original)+full+fifth))
        assertNull(prefix.trackTotal)
        assertNull(prefix.discTotal)
        assertNull(A0V2ReceivedIdentityGate.PositionRequirement.fromReference(
            original,listOf(variant,third),edition))
        val reordered=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
            edition.provider,edition.sourceReleaseKey,release,group,edition.slots.reversed())
        assertNull(position(full,reordered).trackTotal)
        assertEquals(4,complete.trackTotal)
        assertEquals(1,complete.discTotal)
        val invalid=listOf(
            listOf(variant,third,slot(4,"Sunshine",edition="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                medium=1,position=4)),
            listOf(variant,third,slot(3,"Sunshine",medium=1,position=4)),
            listOf(variant,third,slot(4,"Sunshine",medium=1,position=5)),
            listOf(variant,third,slot(4,"Sunshine",medium=1,position=3)),
            listOf(variant,third,slot(4,"Sunshine",medium=1)))
        for(reference in invalid) {
            val requirement=position(reference)
            assertNull(requirement.trackTotal)
            assertNull(requirement.discTotal)
            val wrongPosition=A0V2ReceivedIdentityGate.assess(intent,
                A0V2ReceivedIdentityGate.Tags("Love Shot","Artist","Album","2/15"),requirement)
            assertEquals(A0V2ReceivedIdentityGate.Status.REJECT,wrongPosition.status)
            assertTrue(A0V2ReceivedIdentityGate.Reason.TRACK_POSITION_CONFLICT in wrongPosition.reasons)
            assertFalse(wrongPosition.authorizesPublication)
        }
    }

    @Test fun translatedTitleCollisionIsScopedToIndependentSiblingIdentity() {
        val original=slot(1,"Love Shot",seconds=200,medium=1,position=1)
        val others=listOf(slot(3,"Evening"),slot(4,"Sunshine"))
        fun fence(sibling:SoulseekBatchPlan.Entry)=
            A0V2EvidenceExtractor.requiresExplicitPosition(original,listOf(sibling)+others)
        assertTrue(fence(slot(2,"宣告（Love Shot）",seconds=208)))
        assertFalse(fence(slot(1,"宣告 (Love Shot)",seconds=200))) // same recording
        assertFalse(fence(slot(2,"宣告 (Love Shot)",seconds=209)))
        assertFalse(fence(slot(2,"宣告 (Love Shot)",seconds=200,artist="Different Artist")))
        assertFalse(fence(slot(2,"宣告 (Love Shot)",seconds=200,album="Different Album")))
        assertFalse(fence(slot(2,"宣告 (Love Shot)",seconds=200,
            edition="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")))
        assertFalse(fence(slot(2,"宣告 (Shot Love)",seconds=200)))
        assertFalse(fence(slot(2,"宣告 (Love Shot Remix)",seconds=200)))
        assertFalse(fence(slot(2,"Prelude (Love Shot)",seconds=200)))
        assertFalse(fence(slot(2,"宣告 Love Shot",seconds=200)))
        assertFalse(A0V2EvidenceExtractor.requiresExplicitPosition(original,
            listOf(slot(2,"宣告 (Love Shot)",seconds=200))))
    }

    @Test fun explicitLanguageVersionCannotCorroborateUnqualifiedRecording() {
        val original=slot(1,"Love Shot")
        val chinese=slot(5,"Love Shot (Chinese Version)")
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(original,profile))
        val alternate=offer("Artist - Love Shot (Chinese Version)")
        val ordinary=offer("Artist - Love Shot")
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(original,intent,alternate).identity.version)
        assertEquals(A0V2SelectionPolicy.Signal.UNKNOWN,
            A0V2EvidenceExtractor.extract(original,intent,ordinary).identity.version)
        assertNull(A0V2RecoveryRound.evaluate(original,profile,listOf(alternate)).final.selectedIndex)
        val qualified=checkNotNull(A0V2EvidenceExtractor.intent(chinese,profile))
        assertEquals(A0V2SelectionPolicy.Signal.UNKNOWN,
            A0V2EvidenceExtractor.extract(chinese,qualified,alternate).identity.version)
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(chinese,qualified,
                offer("Artist - Love Shot (Korean Ver.)")).identity.version)
        assertEquals(A0V2SelectionPolicy.Signal.CONTRADICTED,
            A0V2EvidenceExtractor.extract(original,intent,
                offer("Artist - Love Shot",directory="Shared/Artist/Album (Chinese Version)")).identity.version)
        assertEquals(A0V2SelectionPolicy.Signal.UNKNOWN,
            A0V2EvidenceExtractor.extract(original,intent,
                offer("Artist - Love Shot",directory="Shared/Chinese Version/Artist/Favorites")).identity.version)
    }

    @Test fun independentSiblingsCorroborateMissingReleaseContextOnly() {
        val source=offer("Artist - Song")
        val inventory=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine"))
        val result=A0V2ContextCorroboration.evaluate(target,source,siblings,inventory,profile)
        assertEquals(A0V2ContextCorroboration.Status.CORROBORATED,result.status)
        assertEquals(3,result.matchedSiblings)
        assertFalse(result.authorizesTransfer)
        assertEquals(A0V2ContextCorroboration.Status.INSUFFICIENT,
            A0V2ContextCorroboration.evaluate(target,source,siblings,inventory.dropLast(1),profile).status)
        assertEquals(A0V2ContextCorroboration.Status.INVALID,
            A0V2ContextCorroboration.evaluate(target,source,siblings,inventory,profile,true).status)
    }
    @Test fun recoveryRoundRescoresOriginalOfferWithoutInventingSources() {
        val source=offer("Artist - Song")
        val inventory=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine"))
        val observed=listOf(source)
        val report=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory)))
        assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,report.initial.status)
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,report.final.status)
        assertEquals(0,report.final.selectedIndex)
        assertEquals(1,report.inspected)
        assertEquals(1,report.corroborated)
        assertFalse(report.authorizesTransfer)
        val replay=A0V2Replay.evaluate(target,profile,observed,
            listOf(A0V2Replay.Label.COMPATIBLE),siblings=siblings,
            inventories=listOf(A0V2RecoveryRound.Inventory(0,inventory)))
        assertEquals(A0V2Replay.Outcome.COMPATIBLE_UNSELECTED,replay.v1)
        assertEquals(A0V2Replay.Outcome.CORRECT,replay.v2)
        assertEquals(1,replay.v2InspectedProbes)
        assertEquals(1,replay.v2Corroborated)
        val clipped=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory,true)))
        assertNull(clipped.final.selectedIndex)
        assertEquals(0,clipped.inspected)
        val duplicate=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory),A0V2RecoveryRound.Inventory(0,inventory)))
        assertNull(duplicate.final.selectedIndex)
        val conflict=A0V2RecoveryRound.evaluate(target,profile,observed,siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory+offer("Artist - Song",seconds=190))))
        assertNull(conflict.final.selectedIndex)
        assertEquals(1,conflict.contradictory)
    }
    @Test fun foreignSourcesAndContradictoryClaimsNeverCorroborate() {
        val source=offer("Artist - Song")
        val inventory=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine",peer="other"))
        assertEquals(A0V2ContextCorroboration.Status.INSUFFICIENT,
            A0V2ContextCorroboration.evaluate(target,source,siblings,inventory,profile).status)
        assertEquals(A0V2ContextCorroboration.Status.CONTRADICTORY,
            A0V2ContextCorroboration.evaluate(target,source,siblings,
                inventory+offer("Artist - Morning",seconds=190),profile).status)
        assertEquals(A0V2ContextCorroboration.Status.INVALID,
            A0V2ContextCorroboration.evaluate(slot(1,"Song",strict=true),source,siblings,inventory,profile).status)
        assertEquals(A0V2ContextCorroboration.Status.INVALID,
            A0V2ContextCorroboration.evaluate(target,source,
                siblings.dropLast(1)+slot(4,"Sunshine",edition="55555555-5555-4555-8555-555555555555"),
                inventory,profile).status)
    }
    @Test fun recoveredOfferFlowsIntoBoundReceiptValidationWithoutRevertingEvidence() {
        val source=offer("Artist - Song")
        val inventory=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine"))
        val observed=listOf(source)
        assertNull(A0V2AttemptLifecycle.previewObserved(target,profile,observed).begin())
        val flow=A0V2AttemptLifecycle.previewObserved(target,profile,observed,siblings,
            listOf(A0V2RecoveryRound.Inventory(0,inventory)))
        val attempt=flow.begin()!!
        assertEquals(0,attempt.candidateIndex)
        assertTrue(flow.accepted(attempt))
        assertTrue(flow.received(attempt))
        val decoded=A0AutoPostTransferTechnicalGate.Decoded(
            A0CanonicalAcquisitionIntent.Codec.MP3,"mp3",180_000,320,44_100,null,true)
        assertTrue(flow.validate(attempt,source.claim.sizeBytes,source.claim.sizeBytes,decoded,
            A0V2ReceivedIdentityGate.Tags("Song","Artist","Album")))
        assertEquals(A0V2AttemptLifecycle.State.VALIDATED,flow.state)
        assertFalse(flow.authorizesTransfer)
        assertTrue(flow.beginPublication(attempt))
        assertTrue(flow.publicationOutcome(attempt,A0AutoAcquisitionExecutor.PublishResult.UNCERTAIN))
        assertEquals(A0V2AttemptLifecycle.State.RECONCILE,flow.state)
        assertNull(flow.begin())
    }

    @Test fun recoveryBudgetSkipsGapsThatFolderCorroborationCannotResolve() {
        val observed=listOf(
            offer("Artist - Song",peer="a"),offer("Artist - Song",peer="b"),
            offer("Artist - Song",peer="c"),offer("Artist - Song",peer="d"))
        val intent=checkNotNull(A0V2EvidenceExtractor.intent(target,profile))
        val candidate=A0V2EvidenceExtractor.extract(target,intent,observed.last())
        assertEquals(setOf(A0V2SelectionPolicy.Reason.RELEASE_CONTEXT),
            A0V2SelectionPolicy.assess(intent,candidate).unknown)
        val unknownArtist=A0V2SelectionPolicy.Candidate(candidate.claim,
            candidate.identity.copy(artist=A0V2SelectionPolicy.Signal.UNKNOWN,
                releaseContext=A0V2SelectionPolicy.Signal.SUPPORTED),candidate.availability)
        val unknownTitle=A0V2SelectionPolicy.Candidate(candidate.claim,
            candidate.identity.copy(title=A0V2SelectionPolicy.Signal.UNKNOWN,
                releaseContext=A0V2SelectionPolicy.Signal.SUPPORTED),candidate.availability)
        val both=A0V2SelectionPolicy.Candidate(candidate.claim,
            candidate.identity.copy(artist=A0V2SelectionPolicy.Signal.UNKNOWN),candidate.availability)
        val decision=A0V2SelectionPolicy.preview(intent,listOf(unknownArtist,unknownTitle,both,candidate))
        val plan=A0V2RecoveryPlanner.plan(decision,observed)
        assertEquals(A0V2SelectionPolicy.Status.RECOVER_EVIDENCE,decision.status)
        assertEquals(listOf(A0V2RecoveryPlanner.Step(listOf(3),
            A0V2RecoveryPlanner.Action.INSPECT_CONTEXT)),plan.steps)
        assertFalse(plan.authorizesNetwork)
    }

    @Test fun auditedRecoveryExecutesOnlyPlannedFoldersAndFailsClosed() {
        val source=offer("Artist - Song")
        val retained=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine"))
        val files=retained.map { A0SoulseekSearchFile(it.remotePath,it.claim.sizeBytes,
            it.claim.format,mapOf(0 to 320,1 to 180)) }
        var calls=0
        var active=true
        fun recover(observed:List<A0ObservedCandidateHandoff.Choice> = listOf(source),
            probe:(Int,A0ObservedCandidateHandoff.Choice,List<SoulseekBatchPlan.Entry>)->A0V2FolderInventoryAudit.Result? =
                { index,anchor,slots ->
                    calls++
                    A0V2FolderInventoryAudit.inspect(index,anchor,slots,files,retained)
                })=A0V2RecoveryRound.recoverAudited(target,profile,observed,siblings,{active},probe=probe)
        val result=recover()
        assertEquals(1,calls)
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,result.final.status)
        assertFalse(result.authorizesTransfer)
        active=false
        assertNull(recover().final.selectedIndex)
        assertEquals(1,calls)
        active=true
        assertNull(recover { _,_,_->null }.final.selectedIndex)
        val conflict=recover { _,_,_-> A0V2FolderInventoryAudit.Result(
            A0V2FolderInventoryAudit.Status.CONTRADICTORY) }
        assertEquals(1,conflict.contradictory)
        assertNull(conflict.final.selectedIndex)
        val other=offer("Song - Artist")
        assertNull(recover(listOf(source,other)).final.selectedIndex)
        val cancelled=recover { index,anchor,slots ->
            active=false
            A0V2FolderInventoryAudit.inspect(index,anchor,slots,files,retained)
        }
        assertNull(cancelled.final.selectedIndex)
    }

    @Test fun replayCannotUsePartialOrUnplannedFolderToSelect() {
        val a=offer("Artist - Song",peer="a")
        val b=offer("Artist - Song",peer="b")
        fun complete(source:A0ObservedCandidateHandoff.Choice)=listOf(source,
            offer("Artist - Morning",peer=source.peerUsername),
            offer("Artist - Evening",peer=source.peerUsername),
            offer("Artist - Sunshine",peer=source.peerUsername))
        val one=A0V2RecoveryRound.Inventory(0,complete(a))
        val two=A0V2RecoveryRound.Inventory(1,complete(b))
        val partial=A0V2RecoveryRound.evaluate(target,profile,listOf(a,b),siblings,listOf(one))
        assertEquals(A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE,partial.final.reason)
        assertNull(partial.final.selectedIndex)
        assertEquals(0,partial.corroborated)
        assertTrue(partial.evaluatedCandidates.isEmpty())
        val full=A0V2RecoveryRound.evaluate(target,profile,listOf(a,b),siblings,listOf(one,two))
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,full.final.status)
        assertEquals(2,full.corroborated)
        val wrongPeer=A0V2RecoveryRound.Inventory(1,complete(a))
        assertNull(A0V2RecoveryRound.evaluate(target,profile,listOf(a,b),siblings,
            listOf(one,wrongPeer)).final.selectedIndex)
        val conflicting=A0V2RecoveryRound.Inventory(1,complete(b)+
            offer("Artist - Song",peer="b",seconds=190))
        val blocked=A0V2RecoveryRound.evaluate(target,profile,listOf(a,b),siblings,listOf(one,conflicting))
        assertNull(blocked.final.selectedIndex)
        assertEquals(1,blocked.contradictory)
        assertEquals(0,blocked.corroborated)
        assertTrue(blocked.evaluatedCandidates.isEmpty())
    }

    @Test fun laterIncompleteFolderCannotLeaveEarlierProvisionalSelection() {
        val sources=listOf(offer("Artist - Song",peer="a"),offer("Artist - Song",peer="b"))
        var calls=0
        val result=A0V2RecoveryRound.recoverAudited(target,profile,sources,siblings,{true}) { index,source,slots ->
            calls++
            if(calls==2) null
            else {
                val inventory=listOf(source,offer("Artist - Morning",peer=source.peerUsername),
                    offer("Artist - Evening",peer=source.peerUsername),
                    offer("Artist - Sunshine",peer=source.peerUsername))
                val raw=inventory.map { A0SoulseekSearchFile(it.remotePath,it.claim.sizeBytes,
                    it.claim.format,mapOf(0 to 320,1 to 180)) }
                A0V2FolderInventoryAudit.inspect(index,source,slots,raw,inventory)
            }
        }
        assertEquals(2,calls)
        assertEquals(2,result.planned)
        assertEquals(1,result.inspected)
        assertEquals(0,result.corroborated)
        assertEquals(A0V2SelectionPolicy.Status.ABSTAIN,result.final.status)
        assertEquals(A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE,result.final.reason)
        assertNull(result.final.selectedIndex)
        assertTrue(result.evaluatedCandidates.isEmpty())
        assertFalse(result.authorizesTransfer)
    }

    @Test fun completedSelectionAndWrongAnchorNeverOpenUnnecessaryRecovery() {
        val ready=offer("Artist - Song",directory="Shared/Artist/Album")
        val already=A0V2RecoveryRound.recoverAudited(target,profile,listOf(ready),siblings,{true}) { _,_,_ ->
            error("No contextual probe for a complete provisional decision")
        }
        assertEquals(A0V2SelectionPolicy.Status.PROVISIONAL,already.final.status)
        assertEquals(0,already.inspected)
        val source=offer("Artist - Song")
        val invalid=A0V2RecoveryRound.recoverAudited(target,profile,listOf(source),siblings,{true}) { _,_,_ ->
            A0V2FolderInventoryAudit.Result(A0V2FolderInventoryAudit.Status.COMPLETE_RELEVANT_SAMPLE,
                A0V2RecoveryRound.Inventory(1,listOf(source)))
        }
        assertEquals(A0V2SelectionPolicy.Reason.INCOMPLETE_SAMPLE,invalid.final.reason)
        assertNull(invalid.final.selectedIndex)
        assertEquals(0,invalid.corroborated)
        assertFalse(invalid.authorizesTransfer)
    }

    @Test fun siblingPositionConflictCannotSupplyMissingReleaseContext() {
        val numberedTarget=slot(1,"Song",medium=1,position=1)
        val numberedSiblings=listOf(slot(2,"Morning",medium=1,position=2),
            slot(3,"Evening",medium=2,position=1),
            slot(4,"Sunshine",medium=2,position=2))
        val source=offer("Artist - Song")
        val correct=listOf(source,offer("Artist - Morning"),
            offer("Artist - Evening"),offer("Artist - Sunshine"))
        val complete=A0V2ContextCorroboration.evaluate(numberedTarget,source,
            numberedSiblings,correct,profile)
        assertEquals(A0V2ContextCorroboration.Status.CORROBORATED,complete.status)
        assertEquals(3,complete.matchedSiblings)
        // Same title, artist and duration, but wrong track: not a corroborating slot.
        val misplaced=correct.dropLast(1)+offer("01 - Sunshine")
        val incomplete=A0V2ContextCorroboration.evaluate(numberedTarget,source,
            numberedSiblings,misplaced,profile)
        assertEquals(A0V2ContextCorroboration.Status.INSUFFICIENT,incomplete.status)
        assertEquals(2,incomplete.matchedSiblings)
        assertFalse(incomplete.authorizesTransfer)
    }

    @Test fun rawFolderAuditNeverHidesRelevantDeclarationsDuringScreening() {
        val source=offer("Artist - Song")
        val retained=listOf(source,offer("Artist - Morning"),offer("Artist - Evening"),
            offer("Artist - Sunshine"))
        fun raw(c:A0ObservedCandidateHandoff.Choice)=A0SoulseekSearchFile(
            c.remotePath,c.claim.sizeBytes,c.claim.format,
            mapOf(0 to 320,1 to 180))
        val files=retained.map(::raw)
        val slots=listOf(target)+siblings
        fun audit(rawFiles:List<A0SoulseekSearchFile>,choices:List<A0ObservedCandidateHandoff.Choice> = retained,
            truncated:Boolean=false)=A0V2FolderInventoryAudit.inspect(0,source,slots,rawFiles,choices,truncated)
        val result=audit(files)
        assertEquals(A0V2FolderInventoryAudit.Status.COMPLETE_RELEVANT_SAMPLE,result.status)
        assertEquals(4,result.inventory?.choices?.size)
        assertFalse(result.authorizesNetwork)
        assertFalse(result.authorizesTransfer)
        assertEquals(A0V2FolderInventoryAudit.Status.INCOMPLETE,audit(files,retained.dropLast(1)).status)
        assertEquals(A0V2FolderInventoryAudit.Status.INCOMPLETE,audit(files,truncated=true).status)
        assertEquals(A0V2FolderInventoryAudit.Status.INCOMPLETE,audit(files.drop(1)).status)
        assertEquals(A0V2FolderInventoryAudit.Status.CONTRADICTORY,
            audit(files+files.first().copy(attributes=mapOf(0 to 320,1 to 190))).status)
        assertEquals(A0V2FolderInventoryAudit.Status.INCOMPLETE,
            audit(files+raw(offer("Artist - Morning (Remix)"))).status)
        assertEquals(A0V2FolderInventoryAudit.Status.INVALID,
            audit(files+raw(offer("Artist - Sunshine",directory="Shared/Artist/Other"))).status)
        assertEquals(A0V2FolderInventoryAudit.Status.COMPLETE_RELEVANT_SAMPLE,
            audit(files+raw(offer("Artist - Unrelated"))).status)
    }
}
