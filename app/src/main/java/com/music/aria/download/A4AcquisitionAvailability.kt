package com.music.aria.download

import com.music.aria.BuildConfig

/** Build availability only. Never grants account, provider, session,
 * explicit-request, network, quality or publication authorization.
 */
internal object A4AcquisitionAvailability {
    internal fun automaticFor(flavor:String,debug:Boolean):Boolean =
        flavor=="prod" || (flavor=="dev" && debug)
    val automatic:Boolean get()=automaticFor(BuildConfig.FLAVOR,BuildConfig.DEBUG)
    // Retained experimental UI is not part of the normal downloads flow.
    val diagnosticManualReview:Boolean get()=false
}
