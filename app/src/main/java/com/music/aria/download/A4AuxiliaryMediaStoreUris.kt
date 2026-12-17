package com.music.aria.download

/** Selects only currently confirmed playable source companions from A3 history. */
internal object A4AuxiliaryMediaStoreUris {
    fun from(
        entries:List<A3AcquisitionLedger.Entry>,
        isCurrentlyReadable:(uri:String,expectedBytes:Long?)->Boolean,
    ):Set<String> = entries.asSequence()
        .filter { it.auxiliaryOnly && it.phase==A3AcquisitionLedger.Phase.AVAILABLE }
        .mapNotNull { entry ->
            val uri=entry.contentUri ?: return@mapNotNull null
            uri.takeIf { isCurrentlyReadable(uri,entry.byteCount) }
        }
        .toSet()
}
