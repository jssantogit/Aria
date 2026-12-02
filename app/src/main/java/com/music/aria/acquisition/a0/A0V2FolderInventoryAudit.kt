package com.music.aria.acquisition.a0

import com.music.aria.download.SoulseekBatchPlan
import java.util.Locale

/**
 * Experimental fence between a bounded raw folder reply and the existing
 * filtered collector. A relevant declaration must not disappear in the
 * collector's quality, format, deduplication or capacity screens.
 * Caller must associate the raw reply with the exact peer/folder/token
 * using the transport. No peer I/O or transfer authority here.
 */
internal object A0V2FolderInventoryAudit {
    enum class Status { COMPLETE_RELEVANT_SAMPLE, INVALID, INCOMPLETE, CONTRADICTORY }
    data class Result(val status:Status,val inventory:A0V2RecoveryRound.Inventory?=null) {
        val authorizesNetwork:Boolean get()=false
        val authorizesTransfer:Boolean get()=false
    }
    private fun path(value:String)=value.replace('\\','/')
    private fun folder(value:String)=path(value).substringBeforeLast('/',"")
    private fun claim(file:A0SoulseekSearchFile):A0CandidateClaimClusters.Claim {
        val name=path(file.remoteFilename).substringAfterLast('/')
        return A0CandidateClaimClusters.Claim(name,
            name.substringAfterLast('.', "").lowercase(Locale.ROOT),file.sizeBytes,
            file.attributes[0],file.attributes[1]?.takeIf { it in 1..14400 },
            file.attributes[4]?.takeIf { it in 8000..384000 },
            file.attributes[5]?.takeIf { it in 8..32 })
    }

    fun inspect(anchorIndex:Int,source:A0ObservedCandidateHandoff.Choice,
        slots:List<SoulseekBatchPlan.Entry>,raw:List<A0SoulseekSearchFile>,
        retained:List<A0ObservedCandidateHandoff.Choice>,
        truncated:Boolean=false):Result {
        fun stop(status:Status)=Result(status)
        if(truncated || raw.size>128 || retained.size>128)return stop(Status.INCOMPLETE)
        val directory=folder(source.remotePath)
        if(anchorIndex<0 || directory.isBlank() || slots.size !in 4..64 ||
            slots.any { !it.canonicalMetadataMatches() } ||
            slots.map { it.trackId }.distinct().size!=slots.size)
            return stop(Status.INVALID)
        val options=slots.map { A0ReleaseDiscoveryShadowAdapter.titleOptions(it.query) }
        if(options.any { it.isEmpty() })return stop(Status.INVALID)
        val unique=linkedMapOf<String,A0SoulseekSearchFile>()
        for(file in raw) {
            val key=path(file.remoteFilename)
            if(folder(key)!=directory || !A0ModernIncomingTransfer.isSafeRemoteName(file.remoteFilename))
                return stop(Status.INVALID)
            val previous=unique.putIfAbsent(key,file)
            if(previous!=null &&
                (previous.sizeBytes!=file.sizeBytes || previous.extension!=file.extension ||
                    previous.attributes!=file.attributes))
                return stop(Status.CONTRADICTORY)
        }
        val targetPath=path(source.remotePath)
        val original=unique[targetPath] ?:return stop(Status.INCOMPLETE)
        if(claim(original)!=source.claim)return stop(Status.CONTRADICTORY)
        val relevant=unique.filter { (key,_) ->
            key==targetPath || options.any {
                A0ReleaseDiscoveryShadowAdapter.matchesTitleOptions(
                    A0ReleaseDiscoveryShadowAdapter.fileTokens(key.substringAfterLast('/')),it)
            }
        }
        val seen=HashSet<String>()
        for(choice in retained) {
            val key=path(choice.remotePath)
            if(choice.peerUsername!=source.peerUsername || !seen.add(key))return stop(Status.INVALID)
            val file=relevant[key] ?:return stop(Status.INVALID)
            val declaration=claim(file)
            if(declaration!=choice.claim ||
                (file.extension.isNotBlank() &&
                    file.extension.lowercase(Locale.ROOT).removePrefix(".")!=declaration.format))
                return stop(Status.CONTRADICTORY)
        }
        if(seen!=relevant.keys)return stop(Status.INCOMPLETE)
        return Result(Status.COMPLETE_RELEVANT_SAMPLE,
            A0V2RecoveryRound.Inventory(anchorIndex,retained))
    }
}
