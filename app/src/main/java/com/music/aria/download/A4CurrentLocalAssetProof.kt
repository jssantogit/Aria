package com.music.aria.download

import java.net.URI

/** Admission policy for a local catalog claim; byte/media access remains platform-owned. */
internal object A4CurrentLocalAssetProof {
    fun isPlayableMediaStoreAsset(
        provider:String,
        rawUri:String,
        currentlyOpensAsAudio:()->Boolean,
    ):Boolean {
        if(provider!="local-mediastore")return false
        val uri=runCatching { URI(rawUri) }.getOrNull() ?:return false
        if(uri.scheme!="content" || uri.authority!="media")return false
        return runCatching(currentlyOpensAsAudio).getOrDefault(false)
    }
}
