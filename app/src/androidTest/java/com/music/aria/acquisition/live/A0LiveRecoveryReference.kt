package com.music.aria.acquisition.live

import android.content.Context
import androidx.room.Room
import com.music.aria.acquisition.a0.A0CanonicalAcquisitionIntent
import com.music.aria.acquisition.a0.A0MusicBrainzAcquisitionCatalogReader
import com.music.aria.data.catalog.*
import com.music.aria.download.SoulseekBatchPlan

/**
 * Frozen, reviewed public catalog fixture for one focused read-only experiment.
 * MusicBrainz release 554584fc links directly to iTunes collection 1130828885.
 * Independent snapshots: Actions 46485432623 artifact 15409980569.
 * All 15 ordered titles/credits/durations align (one explicit target alias).
 * MB release date 2016-07-04; iTunes 2016-04-25. This is recording context
 * ONLY, not exact edition/master proof. Never install this into the app graph.
 */
internal object A0LiveRecoveryReference {
    const val CASE="seventeen_very_nice"
    private const val release="554584fc-6a1a-411d-82de-b4afe3c5f775"
    private const val group="2a499ff4-0ed0-4f41-b2f5-ad001f74961f"
    private const val album="Love & Letter (repackage album)"
    private const val artist="SEVENTEEN"
    private const val source="itunes:US:1130828885"
    // Track MBID | Recording MBID | MB title | seconds | iTunes track ID.
    // Separate observed iTunes titles/durations are retained below.
    private val mbRows="""
4b05534e-df28-4bb7-814a-1e9543183381|4cec06db-b363-4251-a1e9-bf1252b6e22c|No F.U.N|182|1130828897
802c0b08-8f2f-4a7f-ab07-40aa1e7576b0|e187d542-8850-4169-9544-734fa6866555|NICE VERY NICE|192|1130828898
56701001-4146-492d-984c-ff955c15ceff|bb295840-cdbf-4a60-b4d7-1bdef8a90bcc|Healing|204|1130828899
6a164037-ff6e-47b9-8f80-7df38ea8cc8f|fcad6386-38d0-44b1-b289-8ec159f6a45b|Simple|220|1130828900
6f8ab6e5-aefa-4e33-b094-98a720e4e4d0|801c6795-6553-4d45-a8e7-30066a710557|Space|190|1130828901
a72a1dbe-82a0-4033-b93c-1c43a300bf9f|71c48427-b182-4809-9c05-d1aaca5f76dc|Chuck|178|1130828902
82ef39db-ed72-4276-b444-238d64206329|6f59e431-0ef9-4562-a38f-005fcf5d26a2|Pretty U|207|1130828903
4d8b5918-acb6-48bd-9b23-1722db63df35|e250c353-da72-4761-9254-20c25bc051e7|Still Lonely|207|1130828904
04ff5876-afcb-47de-8c42-d6e1e9e223a1|7e3f62cb-55fc-4ee8-a826-716bc036a91e|Hit Song|223|1130828905
cea30daf-7da1-48bf-8eee-bd5c3a0b0be2|5e77ad9f-f7b1-4dc7-9c7b-fe00273019af|Say Yes|230|1130828912
e31726ba-c5b1-4d10-9acf-6f907d67b5f4|8d596b7e-3f6a-4a94-87a1-fda075018a61|Drift Away|189|1130828913
5da3a081-c38f-44ea-bb7a-8dd62f4cd27b|36bade3c-e986-48c0-a0a9-e0137bbd3bf3|Adore U (vocal team ver.)|225|1130828916
e146eb06-e7e0-4ee5-b400-0bf818c8ffa9|fc112b87-463c-47e0-93d0-91833e5d2e7f|Monday to Saturday (hiphop team ver.)|204|1130828917
5a62f004-7c42-4309-bfba-288a1437ab48|ed93db2e-2489-4818-b72e-f6ab02d7155c|Shining Diamond (performance team ver.)|150|1130828918
b0db928d-6517-46d6-991e-02e16822da99|2b0984fe-77b6-4ef3-ad81-7c889b82e572|Love Letter|179|1130828919
""".trim().lines().map { it.split('|') }
    private val itunesRows="""
1130828897|NO F.U.N|182
1130828898|VERY NICE|192
1130828899|Healing|204
1130828900|SIMPLE|220
1130828901|Space|190
1130828902|Chuck|178
1130828903|Pretty U|207
1130828904|Still Lonely|207
1130828905|Hit Song|223
1130828912|Say Yes|230
1130828913|Drift Away|189
1130828916|Adore U (Vocal Team Ver.)|225
1130828917|Monday to Saturday (Hiphop Team Ver.)|204
1130828918|Shining Diamond (Performance Team Ver.)|150
1130828919|Love Letter|179
""".trim().lines().map { it.split('|') }

    class Reference(val db:CanonicalCatalogDatabase,
        val reader:A0MusicBrainzAcquisitionCatalogReader,
        val target:SoulseekBatchPlan.Entry,
        val edition:A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition):AutoCloseable {
        override fun close()=db.close()
    }

    suspend fun open(context:Context,profile:A0CanonicalAcquisitionIntent.QualityProfileSnapshot):Reference {
        check(mbRows.size==15 && itunesRows.size==15)
        check(mbRows.map { it[0] }.distinct().size==15)
        check(mbRows.map { it[1] }.distinct().size==15)
        check(itunesRows.map { it[0] }.distinct().size==15)
        mbRows.zip(itunesRows).forEachIndexed { index,(mb,itunes) ->
            check(mb.size==5 && itunes.size==3 && mb[4]==itunes[0] && mb[3]==itunes[2])
            val alias=index==1 && mb[0]=="802c0b08-8f2f-4a7f-ab07-40aa1e7576b0" &&
                mb[1]=="e187d542-8850-4169-9544-734fa6866555" && itunes[0]=="1130828898" &&
                mb[2]=="NICE VERY NICE" && itunes[1]=="VERY NICE"
            check(alias || mb[2].equals(itunes[1],ignoreCase=true))
        }
        val db=Room.inMemoryDatabaseBuilder(context,CanonicalCatalogDatabase::class.java).build()
        try {
            val dao=db.catalogDao()
            dao.upsertRelease(ReleaseEntity("edition",album,artist,null))
            dao.upsertCatalogReleaseGroup(CatalogReleaseGroupEntity("group",album,artist,"Album",null))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release",release,"edition"))
            dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","release-group",group,"group"))
            dao.upsertCatalogReleaseGroupEdition(CatalogReleaseGroupEditionEntity("group","edition"))
            dao.upsertMusicBrainzReleaseEnrichment(MusicBrainzReleaseEnrichmentEntity(
                releaseId="edition",mbid=release,title=album,artistDisplay=artist,
                releaseDate="2016-07-04",country=null,status="Official",fetchedAtEpochMs=1L))
            val slots=mbRows.mapIndexed { index,row ->
                val (track,recording,title,seconds,sourceTrack)=row
                val recId="rec-${index+1}"
                val duration=seconds.toLong()*1000L
                dao.upsertRecording(RecordingEntity(recId,title,artist,duration))
                dao.upsertExternalIdentity(ExternalIdentityEntity("musicbrainz","recording",recording,recId))
                dao.upsertCatalogMusicBrainzTrack(CatalogMusicBrainzTrackEntity(
                    trackMbid=track,releaseId="edition",recordingId=recId,mediumNumber=1,
                    trackNumber=index+1,title=title,durationMs=duration,artistDisplay=artist))
                A0MusicBrainzAcquisitionCatalogReader.ReconciledSlot(sourceTrack,recording,1,index+1,
                    sourceTitle=itunesRows[index][1])
            }
            val reader=A0MusicBrainzAcquisitionCatalogReader(dao)
            val edition=A0MusicBrainzAcquisitionCatalogReader.ReconciledEdition(
                A0MusicBrainzAcquisitionCatalogReader.ReconciledProvider.ITUNES,source,release,group,slots)
            val prepared=checkNotNull(reader.prepareReconciledRecording(edition,source,"1130828898",profile))
            val target=checkNotNull(SoulseekBatchPlan.fromPrepared(prepared))
            check(!prepared.intent.strictExactRelease && target.durationSeconds==192)
            check(reader.prepareRecoverySiblings(prepared,edition)?.size==14)
            return Reference(db,reader,target,edition)
        } catch(error:Throwable) {
            db.close()
            throw error
        }
    }
}
