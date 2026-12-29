package com.valenting.ratinglist.data.cloud

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/** All authorization and profile gates are rechecked when persistent work runs. */
class CloudBackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val generation = inputData.getString("generation") ?: return Result.success()
        val runtime = CloudRuntime.get(applicationContext)
        return try {
            if (inputData.getBoolean("catchup", false)) { runtime.catchup(generation); Result.success() }
            else if (runtime.runBackup(generation, inputData.getString("state"), inputData.getBoolean("manual", false))) Result.success()
            else Result.retry()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { Result.retry() }
    }
}
