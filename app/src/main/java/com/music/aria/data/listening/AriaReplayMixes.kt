package com.music.aria.data.listening

import android.content.Context
import androidx.room.Dao
import androidx.room.Query
import com.music.aria.data.LocalMediaRepository
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.CanonicalLocalLibrary
import com.music.aria.data.catalog.CanonicalRecordingArtistGroupingReaders
import com.music.aria.data.catalog.toLegacySong
import com.music.aria.data.listening.ListeningEventDatabase
import com.music.aria.data.model.Song
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal data class MixHistory(
    val recordingId:String, val month:Long, val week:Long, val previousYear:Long,
    val older:Long, val lastCompletedAtMs:Long, val lastEvent:Long
)

@Dao internal interface MixHistoryDao {
    @Query("""
        SELECT recordingId,
        SUM(CASE WHEN type='PLAYBACK_COMPLETED' AND listenedDurationMs>0 AND occurredAtEpochMs >= :month THEN 1 ELSE 0 END) AS `month`,
        SUM(CASE WHEN type='PLAYBACK_COMPLETED' AND listenedDurationMs>0 AND occurredAtEpochMs >= :week THEN 1 ELSE 0 END) AS `week`,
        SUM(CASE WHEN type='PLAYBACK_COMPLETED' AND listenedDurationMs>0 AND occurredAtEpochMs >= :previous AND occurredAtEpochMs < :january THEN 1 ELSE 0 END) AS previousYear,
        SUM(CASE WHEN type='PLAYBACK_COMPLETED' AND listenedDurationMs>0 AND occurredAtEpochMs < :month THEN 1 ELSE 0 END) AS older,
        MAX(CASE WHEN type='PLAYBACK_COMPLETED' AND listenedDurationMs>0 THEN occurredAtEpochMs ELSE 0 END) AS lastCompletedAtMs,
        MAX(occurredAtEpochMs) AS lastEvent
        FROM listening_event WHERE occurredAtEpochMs BETWEEN :fromMs AND :untilMs
        GROUP BY recordingId
    """)
    suspend fun read(fromMs:Long, previous:Long, january:Long, month:Long, week:Long, untilMs:Long):List<MixHistory>
}

internal data class MixDate(val recordingId:String,val firstDate:String?)
@Dao internal interface MixDateDao {
    @Query("""
        SELECT rt.recordingId AS recordingId, grp.firstReleaseDate AS firstDate
        FROM catalog_release_track rt
        LEFT JOIN catalog_release_group_edition ed ON ed.releaseId=rt.releaseId
        LEFT JOIN catalog_release_group grp ON grp.id=ed.releaseGroupId
        WHERE rt.recordingId IN (:ids)
    """)
    suspend fun originalDates(ids:List<String>):List<MixDate>
}

internal data class MixTrack(
    val id:String, val song:Song, val history:MixHistory?=null, val rating:Double?=null,
    val artist:String?=null, val genres:Set<String> = emptySet(), val moods:Set<String> = emptySet(),
    val original:LocalDate?=null
)
internal data class ReplayMix(val title:String,val tracks:List<MixTrack>,val station:Boolean=false)

internal fun knownOriginalDate(values:List<String?>):LocalDate? {
    if(values.isEmpty())return null
    return values.map{value->runCatching{LocalDate.parse(value)}.getOrNull()?:return null}.minOrNull()
}

// These selections are built only on explicit request inside Replay. No remote queries.
internal fun buildReplayMixes(input:List<MixTrack>, today:LocalDate, monthStart:Long):List<ReplayMix>{
    val pool=input.filter{it.id.isNotBlank() && !it.song.isVideo && !it.song.isVideoOrigin &&
        !it.song.isAudioPreview && !it.song.localUri.isNullOrBlank() && it.rating?.let{v->v in 1.0..2.0}!=true}
        .distinctBy{it.id}.distinctBy{it.song.localUri}
    fun MixTrack.favorite()=rating?.let{it in 4.0..5.0}==true
    fun MixTrack.familiar()=favorite() || (history?.month?:0L)>=2
    val result=mutableListOf<ReplayMix>()
    fun emit(title:String,items:List<MixTrack>,diverse:Boolean=false){
        val used=mutableMapOf<String,Int>()
        val selected=items.distinctBy{it.id}.filter{track->
            val key=track.artist?:track.song.artist.trim().lowercase()
            val count=used[key]?:0
            used[key]=count+1
            !diverse || count<3
        }.take(40)
        if(selected.size>=6)result+=ReplayMix(title,selected)
    }
    fun chart(label:String,minimum:Long,count:(MixHistory)->Long){
        emit(label,pool.filter{track->track.history?.let(count)?.let{it>=minimum}==true}
            .sortedWith(compareByDescending<MixTrack>{count(checkNotNull(it.history))}
                .thenByDescending{it.history?.lastCompletedAtMs}.thenBy{it.id}))
    }
    emit("Favoritas · 4 e 5 estrelas",pool.filter{it.favorite()}
        .sortedWith(compareByDescending<MixTrack>{it.rating}.thenByDescending{it.history?.lastCompletedAtMs}.thenBy{it.id}))
    chart("Mais ouvidas · 30 dias",1){it.month}
    chart("Em repetição · 7 dias",2){it.week}
    chart("Seu ano em música · ${today.year-1}",1){it.previousYear}
    emit("Redescobrir · sem tocar há 30 dias",pool.filter{
        val h=it.history
        h!=null && h.older>=2 && h.lastEvent<monthStart
    }.sortedByDescending{it.history?.older},true)
    val favoriteArtists=pool.filter{it.favorite()}.mapNotNull{it.artist}.toSet()
    val recent=pool.filter{it.original?.let{d->d in today.minusDays(6)..today}==true}
        .sortedByDescending{it.original}
    emit("Lançamentos locais · 7 dias",recent,true)
    emit("Novidades de artistas favoritos · 7 dias",recent.filter{it.artist in favoriteArtists},true)
    val week=today.toEpochDay()/7
    fun rotate(rows:List<MixTrack>)=rows.sortedWith(compareBy<MixTrack>{
        java.util.UUID.nameUUIDFromBytes("aria-local-v1|$week|${it.id}".toByteArray()).mostSignificantBits
    }.thenBy{it.id})
    fun affinity(label:String, keys:(MixTrack)->Set<String>){
        val groups=pool.flatMap{track->keys(track).map{it to track}}.groupBy({it.first},{it.second})
        val best=groups.entries.filter{(_,rows)->rows.count{it.familiar()}>=3 && rows.count{it.history==null && it.rating==null}>=3}
            .sortedWith(compareByDescending<Map.Entry<String,List<MixTrack>>>{e->e.value.count{it.familiar()}}.thenBy{it.key})
            .firstOrNull()?:return
        val familiar=rotate(best.value.filter{it.familiar()})
        val fresh=rotate(best.value.filter{it.history==null && it.rating==null})
        val name=if(label=="Artista")familiar.first().song.artist else best.key
        emit("$label · $name",familiar.zip(fresh).flatMap{listOf(it.first,it.second)})
    }
    affinity("Artista"){setOfNotNull(it.artist)}
    affinity("Gênero"){it.genres}
    affinity("Década"){setOfNotNull(it.original?.year?.let{y->(y/10*10).toString()})}
    affinity("Clima"){it.moods}
    val interests=pool.filter{it.familiar()}.flatMap{it.genres}.groupingBy{it}.eachCount().filterValues{it>=3}.keys
    emit("Descobertas da biblioteca",rotate(pool.filter{t->t.rating==null && t.history==null &&
        t.genres.any{it in interests}}),true)
    // Round-robin familiar and discovery pools. Exhaust the verified local set once.
    val poolByInterest=pool.filter{track->track.genres.any{it in interests}}
    val familiar=rotate(pool.filter{it.familiar()})
    val fresh=rotate(poolByInterest.filter{it.history==null && it.rating==null})
    if(familiar.size>=6 && fresh.size>=3){
        val queues=listOf(familiar.toMutableList(),fresh.toMutableList())
        val station=mutableListOf<MixTrack>()
        val recent=ArrayDeque<String>()
        fun key(t:MixTrack)=t.artist?:t.song.artist.trim().lowercase()
        while(station.size<40){
            val preferred=if(station.size%3==2)1 else 0
            val row=listOf(preferred,1-preferred).firstNotNullOfOrNull{index->
                val queue=queues[index]
                val i=queue.indexOfFirst{key(it) !in recent}
                if(i<0)null else queue.removeAt(i)
            }?:break
            station+=row
            recent.addLast(key(row))
            if(recent.size>3)recent.removeFirst()
        }
        if(station.size>=6 && station.any{it.history==null && it.rating==null})
            result.add(0,ReplayMix("Estação pessoal · biblioteca",station,true))
    }
    return result
}

private fun tags(raw:String?):Set<String>{
    if(raw==null || raw.length>16384)return emptySet()
    return runCatching{Json.parseToJsonElement(raw).jsonArray.mapNotNull{element->
        (element as? JsonPrimitive)?.takeIf{it.isString}?.content?.trim()
            ?.takeIf{it.length in 1..64 && it.none(Char::isISOControl)}
    }.toSet()}.getOrDefault(emptySet())
}

internal suspend fun readReplayMixes(context:Context):List<ReplayMix> = withContext(Dispatchers.IO){
    if(!LocalMediaRepository.hasStoragePermission(context))return@withContext emptyList()
    val now=System.currentTimeMillis()
    val zone=ZoneId.systemDefault()
    val day=java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun start(date:LocalDate)=date.atStartOfDay(zone).toInstant().toEpochMilli()
    val month=start(day.minusDays(29))
    val january=day.withDayOfYear(1)
    val listening=ListeningEventDatabase.get(context)
    val history=listening.mixHistoryDao().read(0L,start(january.minusYears(1)),start(january),
        month,start(day.minusDays(6)),now).associateBy{it.recordingId}
    val catalog=CanonicalCatalogDatabase.get(context)
    val provider=CanonicalLocalLibrary.LOCAL_MEDIASTORE_PROVIDER
    val dao=catalog.catalogDao()
    val artists=CanonicalRecordingArtistGroupingReaders.persistent(context)
    val local=dao.localRows(provider,"youtube","recording").sortedBy{it.mediaAssetId}.distinctBy{it.recordingId}
    val pool=mutableListOf<MixTrack>()
    for(chunk in local.chunked(400)){
        val keys=chunk.map{it.recordingId}
        val ratings=listening.recordingRatingDao().currentRatingsForIds(keys).associate{it.recordingId to it.ratingValue}
        val credits=artists.artistIdsByRecording(keys)
        val dates=catalog.mixDateDao().originalDates(keys).groupBy({it.recordingId},{it.firstDate})
        val labels=dao.providerScopedTagRows(provider,keys).associateBy{it.mediaAssetId}
        for(row in chunk){
            val id=row.recordingId
            val label=labels[row.mediaAssetId]
            pool+=MixTrack(id,row.toLegacySong(),history[id],ratings[id],credits[id]?.singleOrNull(),
                tags(label?.genresJson),tags(label?.moodsJson),knownOriginalDate(dates[id].orEmpty()))
        }
    }
    if(LocalMediaRepository.hasStoragePermission(context))buildReplayMixes(pool,day,month) else emptyList()
}
