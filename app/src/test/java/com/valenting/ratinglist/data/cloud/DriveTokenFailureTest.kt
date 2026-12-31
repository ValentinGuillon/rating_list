package com.valenting.ratinglist.data.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DriveTokenFailureTest {
    @Test fun rejectedInitialAccountProbeClearsOnlyItsTokenAndDoesNotRetry() = runBlocking {
        val cleared = mutableListOf<String>()
        val rejected = DriveHttpException(401)
        var attempts = 0
        val failure = runCatching {
            withDriveToken("rejected-token", { cleared += it }) {
                attempts++
                throw rejected
            }
        }.exceptionOrNull()
        assertSame(rejected, failure)
        assertEquals(listOf("rejected-token"), cleared)
        assertEquals(1, attempts)
        val result = withDriveToken("new-token", { cleared += it }) { "account" }
        assertEquals("account", result)
        assertEquals(listOf("rejected-token"), cleared)
    }

    @Test fun otherHttpAndTransportFailuresDoNotInvalidateTheToken() = runBlocking {
        val cleared = mutableListOf<String>()
        for (error in listOf(DriveHttpException(403), DriveHttpException(404),
            DriveHttpException(429), DriveHttpException(500), IOException("network"))) {
            val actual = runCatching {
                withDriveToken("token", { cleared += it }) { throw error }
            }.exceptionOrNull()
            assertSame(error, actual)
        }
        assertTrue(cleared.isEmpty())
    }

    @Test fun cacheClearFailurePreservesTheOriginalUnauthorizedError() = runBlocking {
        val rejected = DriveHttpException(401)
        var clears = 0
        val failure = runCatching {
            withDriveToken("token", { clears++; throw IOException("cache") }) { throw rejected }
        }.exceptionOrNull()
        assertSame(rejected, failure)
        assertEquals(1, clears)
    }

    @Test fun cancellationDuringEitherOperationIsNeverSwallowed() = runBlocking {
        val cancel = CancellationException("cancelled")
        var clears = 0
        assertSame(cancel, runCatching {
            withDriveToken("token", { clears++ }) { throw cancel }
        }.exceptionOrNull())
        assertEquals(0, clears)
        assertSame(cancel, runCatching {
            withDriveToken("token", { clears++; throw cancel }) { throw DriveHttpException(401) }
        }.exceptionOrNull())
        assertEquals(1, clears)
    }
}
