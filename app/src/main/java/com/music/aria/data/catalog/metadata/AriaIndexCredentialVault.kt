package com.music.aria.data.catalog.metadata

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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
                if (it) bumpRevision()
            }
        } catch (_: Exception) { false }
    }
    fun clear(): Boolean = synchronized(lock) {
        try {
            (prefs?.edit()?.remove("reader")?.remove("last_success")?.commit() == true).also {
                if (it) bumpRevision()
            }
        } catch (_: Exception) { false }
    }
    internal class GatewayCredential(val session:AriaGatewaySession,internal val revision:Long)
    fun readGateway(now:Long=System.currentTimeMillis()/1000):GatewayCredential?=synchronized(lock){
        try{
            val token=prefs?.getString("gateway_session",null)?:return@synchronized null
            val expires=prefs?.getLong("gateway_expires",0L)?:return@synchronized null
            val refresh=prefs?.getString("gateway_refresh",null)?:return@synchronized null
            val refreshExpires=prefs?.getLong("gateway_refresh_expires",0L)?:return@synchronized null
            AriaGatewaySession(token,expires,refresh,refreshExpires).takeIf{it.validAccount(now)}?.let{GatewayCredential(it,revision)}
        }catch(_:Exception){null}
    }
    fun currentGatewayAccount(credential:GatewayCredential,now:Long=System.currentTimeMillis()/1000):Boolean=synchronized(lock){
        credential.revision==revision&&credential.session.validAccount(now)
    }
    fun currentGateway(credential:GatewayCredential,now:Long=System.currentTimeMillis()/1000):Boolean=synchronized(lock){
        credential.revision==revision&&credential.session.valid(now)
    }
    fun storeGateway(session:AriaGatewaySession,now:Long=System.currentTimeMillis()/1000):Boolean=synchronized(lock){
        if(!session.valid(now))return@synchronized false
        try{
            (prefs?.edit()?.putString("gateway_session",session.token)?.putLong("gateway_expires",session.expiresAt)?.putString("gateway_refresh",session.refreshToken)?.putLong("gateway_refresh_expires",session.refreshExpiresAt)?.commit()==true).also{
                if(it)bumpRevision()
            }
        }catch(_:Exception){false}
    }
    /** Refreshing the same owner's session keeps outstanding leases valid until their original expiry. */
    fun refreshGateway(old:GatewayCredential,session:AriaGatewaySession,now:Long=System.currentTimeMillis()/1000):GatewayCredential?=synchronized(lock){
        if(!currentGatewayAccount(old,now)||!session.valid(now))return@synchronized null
        try{
            if(prefs?.getString("gateway_session",null)!=old.session.token)return@synchronized readGateway(now)
            if(prefs?.edit()?.putString("gateway_session",session.token)?.putLong("gateway_expires",session.expiresAt)?.putString("gateway_refresh",session.refreshToken)?.putLong("gateway_refresh_expires",session.refreshExpiresAt)?.commit()==true)
                GatewayCredential(session,revision)else null
        }catch(_:Exception){null}
    }
    fun invalidateGateway(credential:GatewayCredential):Boolean=synchronized(lock){
        if(credential.revision!=revision)return@synchronized false
        try{if(prefs?.getString("gateway_session",null)!=credential.session.token)return@synchronized false}
        catch(_:Exception){return@synchronized false}
        clearGateway()
    }
    fun clearGateway():Boolean=synchronized(lock){
        try{
            (prefs?.edit()?.remove("gateway_session")?.remove("gateway_expires")?.remove("gateway_refresh")?.remove("gateway_refresh_expires")?.commit()==true).also{if(it)bumpRevision()}
        }catch(_:Exception){false}
    }
    companion object {
        private val lock = Any()
        private var revision = 0L
        private val revisionFlow=MutableStateFlow(0L)
        val changes:StateFlow<Long> get()=revisionFlow
        private fun bumpRevision(){revision++;revisionFlow.value=revision}
    }
}

internal fun isValidAriaIndexReaderToken(token: String): Boolean =
    token.startsWith("github_pat_") && token.length in 30..256 &&
        token.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }
