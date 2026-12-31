package com.valenting.ratinglist.data.cloud

import kotlinx.coroutines.CancellationException

/** A rejected bearer token must not survive the next authorization attempt.
 * Clear only the exact cached token, never revoke the account grant or replay
 * an operation whose outcome may be unknown. Preserve the original failure. */
internal suspend fun <T> withDriveToken(token: String, clear: suspend (String) -> Unit,
    operation: suspend () -> T): T = try {
    operation()
} catch (failure: DriveHttpException) {
    if (failure.status == 401) {
        try { clear(token) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* A later authorization can retry. */ }
    }
    throw failure
}
