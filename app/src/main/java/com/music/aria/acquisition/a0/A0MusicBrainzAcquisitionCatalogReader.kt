package com.music.aria.acquisition.a0

import com.music.aria.data.catalog.CanonicalCatalogDao
import java.util.Locale

/** Local MusicBrainz graph only. No provider requests, writes or peer data.
 * A cache miss is not proof of a conflicting catalogue relationship.
 * The graph has no complete exclusive release-label inventory; never
 * manufacture alias evidence from a release title or release group.
 */
internal class A0MusicBrainzAcquisitionCatalogReader(
    private val dao:CanonicalCatalogDao,
) {
    suspend fun lookup(ids:A0CanonicalAcquisitionIntent.CanonicalIds):
        A0CanonicalAcquisitionResolver.Lookup {
        val release=ids.releaseMbid?.lowercase(Locale.ROOT)
            ?:return A0CanonicalAcquisitionResolver.Lookup.Missing
        val recording=ids.recordingMbid?.lowercase(Locale.ROOT)
        val rows=dao.acquisitionReleaseEvidence(release,recording.orEmpty())
        if(rows.isEmpty())return A0CanonicalAcquisitionResolver.Lookup.Missing
        if(rows.size!=1 || rows.any { it.ambiguousRelease || it.ambiguousRecording || it.ambiguousGroup })
            return A0CanonicalAcquisitionResolver.Lookup.Ambiguous
        val evidence=rows.single()
        return A0CanonicalAcquisitionResolver.Lookup.Found(
            A0CanonicalAcquisitionResolver.CatalogFacts(
                releaseMbid=release,
                releaseGroupMbid=evidence.groupMbid,
                recordingMbidsOnRelease=if(recording!=null && evidence.recordingLinked)
                    setOf(recording) else emptySet(),
                uniqueReleaseLabels=emptySet(),
            )
        )
    }

    fun resolver()=A0CanonicalAcquisitionResolver(::lookup)
}
