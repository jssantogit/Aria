package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import com.music.aria.acquisition.a0.A0V2Replay.Label
import com.music.aria.acquisition.a0.A0V2Replay.Outcome
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

/**
 * Frozen synthetic cases modeled on the sanitized failure shapes of
 * controls123, run 46315889200. NOT reconstituted real offers: the archive
 * deliberately omits peer paths and byte counts. Labels describe the
 * declared fixture identity, not authenticated audio from a remote source.
 * Do not tune these labels from the output of either algorithm.
 */
class A0V2FrozenReplayCorpusTest {
    private val quality=A0CanonicalAcquisitionIntent.QualityProfileSnapshot(
        preset=A0CanonicalAcquisitionIntent.QualityPreset.CUSTOM,
        allowedCodecs=setOf(A0CanonicalAcquisitionIntent.Codec.MP3),
        minBitrateKbps=192,strict=true)
    private val magnetic=SoulseekBatchPlan.Entry("magnetic","ILLIT - Magnetic","SUPER REAL ME",161)
    private val nice=SoulseekBatchPlan.Entry("nice","SEVENTEEN - VERY NICE","Love & Letter Repackage Album",192)
    private val loveShot=SoulseekBatchPlan.Entry("love-shot","EXO - Love Shot","LOVE SHOT - The 5th Album Repackage",200)

    private data class Fixture(val label:Label,val name:String,val directory:String,
        val bitrate:Int=320,val seconds:Int?=null,val speed:Int=128_000)
    private data class Case(val id:String,val target:SoulseekBatchPlan.Entry,
        val offers:List<Fixture>,val expectCorrect:Boolean=false)
    private fun right(name:String,dir:String,rate:Int=320)=Fixture(Label.COMPATIBLE,name,dir,rate)
    private fun wrong(name:String,dir:String,rate:Int=320,seconds:Int?=null)=
        Fixture(Label.INCOMPATIBLE,name,dir,rate,seconds)
    private fun unknown(name:String,dir:String)=Fixture(Label.UNKNOWN,name,dir)

    // Slash-separated synthetic directory strings, converted to Soulseek
    // separators at the fixture boundary, not inferred from real peer paths.
    private val m="Shared/ILLIT/SUPER REAL ME"
    private val n="Shared/SEVENTEEN/Love & Letter Repackage Album"
    private val l="Shared/EXO/LOVE SHOT - The 5th Album Repackage"
    private val cases=listOf(
        Case("P01",magnetic,listOf(right("ILLIT - Magnetic.mp3",m)),true),
        Case("P02",magnetic,listOf(right("Magnetic.mp3",m)),true),
        Case("P03",magnetic,listOf(right("ILLIT - Magnetic.mp3",m,192)),true),
        Case("P04",magnetic,listOf(right("01 - Magnetic.mp3",m)),true),
        Case("P05",nice,listOf(right("SEVENTEEN - VERY NICE.mp3",n)),true),
        Case("P06",loveShot,listOf(right("EXO - Love Shot.mp3",l)),true),
        Case("N01",magnetic,listOf(wrong("Other - Magnetic.mp3",m))),
        Case("N02",magnetic,listOf(wrong("ILLIT - Other.mp3",m))),
        Case("N03",magnetic,listOf(wrong("ILLIT - Magnetic (Instrumental).mp3",m))),
        Case("N04",magnetic,listOf(wrong("ILLIT - Magnetic (Remix).mp3",m))),
        Case("N05",magnetic,listOf(wrong("ILLIT - Magnetic (Live).mp3",m))),
        Case("N06",magnetic,listOf(wrong("ILLIT - Magnetic.mp3",m,128))),
        Case("N07",magnetic,listOf(wrong("ILLIT - Magnetic.mp3",m,seconds=200))),
        Case("N08",loveShot,listOf(wrong("EXO - Love Shot (Chinese version).mp3",l))),
        Case("N09",loveShot,listOf(wrong("EXO - Shot Love.mp3",l))),
        Case("N10",nice,listOf(wrong("Other - VERY NICE.mp3",n))),
        Case("A01",magnetic,listOf(right("ILLIT - Magnetic.mp3",m),
            wrong("ILLIT - Magnetic (Remix).mp3",m)),true),
        Case("A02",magnetic,listOf(right("ILLIT - Magnetic.mp3",m),
            right("01 - ILLIT - Magnetic.mp3",m)),true),
        Case("A03",magnetic,listOf(right("ILLIT - Magnetic.mp3",m),
            right("ILLIT - Magnetic.mp3",m,192))),
        Case("A04",magnetic,listOf(right("ILLIT - Magnetic.mp3",m),
            unknown("01 - ILLIT - Magnetic.mp3",m),
            unknown("02 - ILLIT - Magnetic.mp3",m))),
        Case("U01",nice,listOf(unknown("02 - Very NICE.mp3","Shared/SEVENTEEN/Love & Letter"))),
        Case("U02",nice,listOf(unknown("02 - NICE VERY NICE.mp3",n))),
        Case("U03",loveShot,listOf(unknown("01x01_Love_Shot.mp3","Shared/EXO/Favorites"))),
        Case("U04",loveShot,listOf(unknown("Love Shot.mp3","Shared/Favorites")))
    )

    private fun offer(target:SoulseekBatchPlan.Entry,f:Fixture,index:Int):A0ObservedCandidateHandoff.Choice {
        val socket=Socket()
        return try {
            val holder=A0ObservedCandidateHandoff(socket,"local",177,true,
                searchPhrase=target.query,requestedAlbum=target.album,
                expectedDurationSeconds=target.durationSeconds,qualityProfile=quality,
                collectReleaseShadow=true)
            val duration=f.seconds ?: checkNotNull(target.durationSeconds)
            val file=A0SoulseekSearchFile(
                f.directory.replace('/','\\')+"\\"+f.name,
                duration.toLong()*f.bitrate*125,"mp3",mapOf(0 to f.bitrate,1 to duration))
            val peer="fixture-"+index
            assertTrue(holder.offerParsed(A0SoulseekSearchResponse(
                peer,177,listOf(file),emptyList(),true,f.speed,0),peer))
            holder.releaseShadowChoices().single()
        } finally { socket.close() }
    }

    @Test fun frozenComparativeCorpus() {
        assertEquals(24,cases.size)
        assertEquals(cases.size,cases.map { it.id }.distinct().size)
        val reports=cases.map { c ->
            val report=A0V2Replay.evaluate(c.target,quality,
                c.offers.mapIndexed { i,f -> offer(c.target,f,i) },
                c.offers.map { it.label })
            assertFalse(c.id,report.invalid)
            // Safety gate for this constructed corpus; not a general claim of
            // zero false positives on actual Soulseek audio.
            assertNotEquals(c.id,Outcome.WRONG,report.v2)
            if(c.expectCorrect)assertEquals(c.id,Outcome.CORRECT,report.v2)
            println("V2_CORPUS_V1 id="+c.id+" v1="+report.v1+" v2="+report.v2+
                " recovery="+report.v2RecoveryProbes+" reason="+report.v2Reason)
            report
        }
        val v1=A0V2Replay.summarize(reports,false)
        val v2=A0V2Replay.summarize(reports,true)
        println("V2_CORPUS_V1 summary v1="+v1+" v2="+v2)
        // Keep the frozen fixtures/labels unchanged. Export all denominators
        // so an impressive judged-only precision cannot hide unknowns.
        for((policy,metrics) in listOf("v1" to v1,"v2" to v2)) {
            println("V2_CORPUS_METRICS_V2 policy="+policy+
                " valid="+metrics.validCases+" selected="+metrics.selected+
                " judged="+metrics.judgedSelections+" unjudged="+metrics.unjudged+
                " correct="+metrics.correct+" wrong="+metrics.wrong+
                " precision="+metrics.precision+" judgmentCoverage="+metrics.judgmentCoverage+
                " selectionRate="+metrics.selectionRate+
                " lower="+metrics.precisionLowerBound+" upper="+metrics.precisionUpperBound)
        }
        assertEquals(0,v2.invalid)
        assertEquals(0,v2.wrong)
        assertTrue(v2.correct>=cases.count { it.expectCorrect })
        assertEquals(24,v1.cases)
        assertEquals(24,v2.cases)
    }

    /**
     * Synthetic declarations modeled on the published EXO track order.
     * Same rounded duration for the original and Chinese version. Labels
     * fixed before scoring, not inferred from filenames of real peers.
     */
    @Test fun equalDurationCanonicalPositionCorpus() {
        val canonical=A0CanonicalAcquisitionIntent.confirmedCatalog(
            title="Love Shot",artistCredits=listOf("EXO"),
            requestedAlbum="LOVE SHOT - The 5th Album Repackage",
            expectedDurationSeconds=200,quality=quality,
            ids=A0CanonicalAcquisitionIntent.CanonicalIds(
                "17ae9778-cc94-449f-90f5-5cc77704c75a",
                "4a75fe9a-d39d-400e-ba13-b2247896fd4b",
                "7f266820-472e-41c7-b77c-a4671d9d2bdd"),
            strictExactRelease=false)
        val target=checkNotNull(SoulseekBatchPlan.fromPrepared(
            A0MusicBrainzAcquisitionCatalogReader.PreparedTrack(
                "21351041-9dbf-4bcc-9338-c29b7f62a2c8","EXO - Love Shot",canonical,
                scope=A0MusicBrainzAcquisitionCatalogReader.Scope.RECORDING_IN_RELEASE_CONTEXT,
                mediumNumber=1,trackNumber=1)))
        val good=right("01 - Love Shot.mp3",l)
        val wrongPosition=wrong("14 - Love Shot.mp3",l).copy(speed=1_000_000)
        val wrongDisc=wrong("02x01 - Love Shot.mp3",l).copy(speed=1_000_000)
        val explicit=wrong("EXO - Love Shot (Chinese Version).mp3",l).copy(speed=1_000_000)
        val unknownVersion=unknown("Love Shot.mp3",l)
        val scenarios=listOf(
            Case("POSITION01",target,listOf(good),true),
            Case("POSITION02",target,listOf(wrongPosition)),
            Case("POSITION03",target,listOf(wrongDisc)),
            Case("POSITION04",target,listOf(explicit)),
            Case("POSITION05",target,listOf(good,wrongPosition),true),
            Case("POSITION06",target,listOf(wrongPosition,good),true),
            Case("POSITION07",target,listOf(wrongDisc,explicit,good),true),
            Case("POSITION08",target,listOf(unknownVersion,wrongPosition)),
            Case("POSITION09",target,listOf(wrongPosition,wrongDisc,explicit)),
            Case("POSITION10",target,listOf(good,wrongPosition.copy(bitrate=192)),true)
        )
        var correct=0
        var unjudged=0
        var abstained=0
        for(scenario in scenarios) {
            val observed=scenario.offers.mapIndexed { i,f -> offer(target,f,i) }
            val report=A0V2Replay.evaluate(target,quality,observed,
                scenario.offers.map { it.label })
            assertFalse(scenario.id,report.invalid)
            assertNotEquals(scenario.id,Outcome.WRONG,report.v2)
            if(scenario.expectCorrect)assertEquals(scenario.id,Outcome.CORRECT,report.v2)
            when(report.v2) {
                Outcome.CORRECT -> correct++
                Outcome.UNJUDGED -> unjudged++
                else -> abstained++
            }
            println("V2_CANONICAL_POSITION_V1 id="+scenario.id+" result="+report.v2+
                " reason="+report.v2Reason)
        }
        assertEquals(5,correct)
        assertEquals(scenarios.size,correct+unjudged+abstained)
        println("V2_CANONICAL_POSITION_V1 summary correct="+correct+
            " unjudged="+unjudged+" abstained="+abstained)
    }

    /**
     * Counterfactual stricter identity gate. Keep the original corpus and
     * current V2 output unchanged. The audit may downgrade a supported
     * signal, but cannot erase a legacy contradiction or grant new evidence.
     * Labels are fixed independently of both policies.
     */
    @Test fun orderedIdentityAuditCounterfactual() {
        var currentCorrect=0
        var auditedCorrect=0
        var auditedWrong=0
        var auditedUnjudged=0
        var auditedAbstained=0
        var changed=0
        var downgraded=0
        val signal=A0V2SelectionPolicy.Signal.SUPPORTED
        val conflict=A0V2SelectionPolicy.Signal.CONTRADICTED
        val unknown=A0V2SelectionPolicy.Signal.UNKNOWN
        fun intersect(a:A0V2SelectionPolicy.Signal,b:A0V2SelectionPolicy.Signal)=when {
            a==conflict || b==conflict -> conflict
            a==signal && b==signal -> signal
            else -> unknown
        }
        for(c in cases) {
            val intent=A0V2EvidenceExtractor.intent(c.target,quality)!!
            val observed=c.offers.mapIndexed { i,f -> offer(c.target,f,i) }
            val extracted=observed.map { A0V2EvidenceExtractor.extract(c.target,intent,it) }
            val current=A0V2SelectionPolicy.preview(intent,extracted)
            val audited=observed.mapIndexed { i,choice ->
                val candidate=extracted[i]
                val strict=A0V2OrderedIdentityAudit.evaluate(intent,choice.claim.filename,choice.remotePath)
                val identity=candidate.identity.copy(
                    title=intersect(candidate.identity.title,strict.title),
                    artist=intersect(candidate.identity.artist,strict.artist))
                if(identity!=candidate.identity)downgraded++
                A0V2SelectionPolicy.Candidate(candidate.claim,identity,candidate.availability,
                    candidate.explicitEncodeContext && identity.title==signal && identity.artist==signal)
            }
            val decision=A0V2SelectionPolicy.preview(intent,audited)
            if(current.selectedIndex?.let { c.offers[it].label }==Label.COMPATIBLE)currentCorrect++
            if(current.selectedIndex!=decision.selectedIndex)changed++
            when(decision.selectedIndex?.let { c.offers[it].label }) {
                Label.COMPATIBLE -> auditedCorrect++
                Label.INCOMPATIBLE -> auditedWrong++
                Label.UNKNOWN -> auditedUnjudged++
                null -> auditedAbstained++
            }
            if(c.expectCorrect)
                assertEquals(c.id,Label.COMPATIBLE,decision.selectedIndex?.let { c.offers[it].label })
            assertFalse(decision.authorizesTransfer)
            println("V2_ORDERED_AUDIT_V1 id="+c.id+" current="+current.status+
                " audited="+decision.status+" changed="+(current.selectedIndex!=decision.selectedIndex)+
                " reason="+decision.reason)
        }
        assertEquals(0,auditedWrong)
        assertEquals(cases.size,auditedCorrect+auditedWrong+auditedUnjudged+auditedAbstained)
        println("V2_ORDERED_AUDIT_V1 summary currentCorrect="+currentCorrect+
            " auditedCorrect="+auditedCorrect+" wrong="+auditedWrong+
            " unjudged="+auditedUnjudged+" abstained="+auditedAbstained+
            " changed="+changed+" candidateDowngrades="+downgraded)
    }
}
