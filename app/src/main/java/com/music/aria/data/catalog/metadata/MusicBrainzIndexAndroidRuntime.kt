package com.music.aria.data.catalog.metadata

import android.content.Context
import java.io.IOException
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * The APK is the trust-anchor provisioning channel. The package of candidates
 * has no authority to replace that key. An APK update may rotate the anchor,
 * but never resets the durable generation/snapshot floor. An unconfigured
 * build stays unavailable; no fixture key or data is promoted.
 */
internal object MusicBrainzIndexAndroidRuntime {
    @Volatile private var configuration: Configuration? = null

    val configured: Boolean get() = configuration != null
    fun current(): Configuration? = configuration

    fun configure(context: Context) {
        val app = context.applicationContext
        val trust = MusicBrainzIndexPackageSource { name ->
            app.assets.open("musicbrainz-index-trust/$name")
        }
        val publicBytes = readMusicBrainzIndexFile(trust, "public.der", 512)
        val key = publicBytes?.let(::decodeMusicBrainzIndexTrustKey)
        configuration = key?.let { Configuration(app, it) }
    }

    internal class Configuration(context: Context, val pinnedKey: PublicKey) {
        private val app = context.applicationContext
        val source = MusicBrainzIndexPackageSource { name ->
            app.assets.open("musicbrainz-index/$name")
        }
        // Only accessed after the dedicated runtime lease has been acquired,
        // from the IO dispatcher. No package or durable floor read at startup.
        val store by lazy {
            createMusicBrainzDurableBundleStore(app.noBackupFilesDir, pinnedKey)
        }
        val provisioner by lazy { MusicBrainzIndexPackageProvisioner(store, pinnedKey, source) }
    }
}

/** Require the named NIST P-256 curve, not just an arbitrary 256-bit EC field. */
internal fun decodeMusicBrainzIndexTrustKey(bytes: ByteArray): PublicKey? = try {
    if (bytes.size !in 1..512) null else {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes)) as? ECPublicKey
        val expected = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(ECParameterSpec::class.java)
        key?.takeIf { it.params.curve == expected.curve &&
            it.params.generator == expected.generator && it.params.order == expected.order &&
            it.params.cofactor == expected.cofactor }
    }
} catch (_: java.security.GeneralSecurityException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
