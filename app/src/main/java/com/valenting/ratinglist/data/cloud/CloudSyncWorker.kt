package com.valenting.ratinglist.data.cloud

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/** Network-constrained durable trigger for the existing shared-profile session. */
class CloudSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val generation = inputData.getString("generation") ?: return Result.success()
        val replica = inputData.getString("replica") ?: return Result.success()
        return try {
            if (CloudRuntime.get(applicationContext).runAutomaticSync(SyncAutoTarget(generation, replica)))
                Result.success() else Result.retry()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
    }
}
