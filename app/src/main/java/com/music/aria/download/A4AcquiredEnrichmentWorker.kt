package com.music.aria.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import com.music.aria.data.catalog.UnifiedLocalCatalogIndex
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Persistent, bounded metadata-only retry. Never opens a Soulseek session,
 * reserves a download, starts a transfer, or rewrites an audio file.
 */
internal class A4AcquiredEnrichmentWorker(
    context:Context,params:WorkerParameters,
):CoroutineWorker(context,params) {
    override suspend fun doWork():Result = try {
        val ledger=A3AndroidAcquisitionLedger.get(applicationContext)
        if(ledger.all().any { it.phase==A3AcquisitionLedger.Phase.AVAILABLE && it.publishedByteDigest!=null }) {
            UnifiedLocalCatalogIndex.ensure(applicationContext)
            A4AcquiredIdentityEnrichment.runPass(applicationContext,CanonicalCatalogDatabase.get(applicationContext))
        }
        Result.success()
    }catch(cancelled:CancellationException) { throw cancelled }
    catch(_:Exception) { Result.retry() }

    companion object {
        private const val NAME="aria-acquisition-metadata-retry-v1"
        fun ensureScheduled(context:Context) {
            val request=PeriodicWorkRequestBuilder<A4AcquiredEnrichmentWorker>(30,TimeUnit.MINUTES)
                .setInitialDelay(15,TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(NAME,ExistingPeriodicWorkPolicy.KEEP,request)
        }
    }
}
