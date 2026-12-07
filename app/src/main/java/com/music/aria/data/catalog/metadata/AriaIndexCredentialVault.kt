package com.music.aria.data.catalog.metadata

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Device-local read-only GitHub credential; never included in APK assets or backups. */
internal class AriaIndexCredentialVault(context: Context) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences? by lazy {
        try {
            EncryptedSharedPreferences.create(
                app, "aria_index_credentials",
                MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) { null }
    }

    // Not a data class: toString must never expose a credential.
    internal class Credential internal constructor(val token: String, internal val revision: Long)

    fun read(): Credential? = synchronized(lock) {
        try {
            prefs?.getString("reader", null)?.takeIf(::isValidAriaIndexReaderToken)
                ?.let { Credential(it, revision) }
        } catch (_: Exception) { null }
    }
    fun configured(): Boolean = read() != null
    fun current(credential: Credential): Boolean = synchronized(lock) { credential.revision == revision }
    fun lastSuccessfulCheck(credential: Credential): Long? = synchronized(lock) {
        if (credential.revision != revision) return@synchronized null
        try { prefs?.getLong("last_success", -1L)?.takeIf { it >= 0L } }
        catch (_: Exception) { null }
    }

    fun recordSuccessfulCheck(credential: Credential, epochSeconds: Long): Boolean = synchronized(lock) {
        if (credential.revision != revision || epochSeconds < 0L) return@synchronized false
        try { prefs?.edit()?.putLong("last_success", epochSeconds)?.commit() == true }
        catch (_: Exception) { false }
    }

    fun store(raw: String): Boolean = synchronized(lock) {
        val token = raw.trim()
        if (!isValidAriaIndexReaderToken(token)) return@synchronized false
        try {
            (prefs?.edit()?.putString("reader", token)?.remove("last_success")?.commit() == true).also {
                if (it) revision++
            }
        } catch (_: Exception) { false }
    }
    fun clear(): Boolean = synchronized(lock) {
        try {
            (prefs?.edit()?.remove("reader")?.remove("last_success")?.commit() == true).also {
                if (it) revision++
            }
        } catch (_: Exception) { false }
    }
    private companion object {
        val lock = Any()
        var revision = 0L
    }
}

internal fun isValidAriaIndexReaderToken(token: String): Boolean =
    token.startsWith("github_pat_") && token.length in 30..256 &&
        token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }
