package com.valenting.ratinglist.data.backup

import org.junit.Assert.*
import org.junit.Test

class BackupLimitsTest {
    private val gib = 1024L * 1024 * 1024
    private val mib = 1024L * 1024

    @Test fun fiveGiBOfImagesAndMetadataFitInBothKindsOfBackup() {
        val content = BackupLimits.contentBudget()
        content.add(32 * mib)
        repeat(80) { content.add(64 * mib) }
        assertEquals(5 * gib + 32 * mib, content.used)
        assertTrue(content.used > Int.MAX_VALUE.toLong())
        val wire = BackupLimits.zipBudget()
        wire.add(content.used)
        wire.add(64 * mib)
        assertTrue(wire.used > 4 * gib)
    }

    @Test fun exactExpandedLimitIsAcceptedAndOneExtraByteRejected() {
        val content = BackupLimits.contentBudget()
        content.add(32 * mib)
        repeat(511) { content.add(64 * mib) }
        content.add(32 * mib)
        assertEquals(32 * gib, content.used)
        assertTrue(content.fits(0))
        assertFalse(content.fits(1))
        assertTrue(runCatching { content.add(1) }.exceptionOrNull() is BackupSizeLimitExceeded)
        assertEquals(32 * gib, content.used)
    }

    @Test fun zipOverheadHasItsOwnBoundWithoutRelaxingExpandedLimit() {
        val wire = BackupLimits.zipBudget()
        wire.add(BackupLimits.MAX_CONTENT_BYTES)
        wire.add(256 * mib)
        assertEquals(BackupLimits.MAX_ZIP_BYTES, wire.used)
        assertTrue(runCatching { wire.add(1) }.exceptionOrNull() is BackupSizeLimitExceeded)
        assertFalse(BackupLimits.contentBudget().fits(wire.used))
    }

    @Test fun malformedOrOverflowingSizesCannotAdvanceTheCounter() {
        val content = BackupByteBudget(Long.MAX_VALUE)
        content.add(Long.MAX_VALUE - 1)
        assertFalse(content.fits(Long.MAX_VALUE))
        assertFalse(content.fits(-1))
        assertTrue(runCatching { content.add(Long.MAX_VALUE) }.exceptionOrNull() is BackupSizeLimitExceeded)
        assertTrue(runCatching { content.add(-1) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(Long.MAX_VALUE - 1, content.used)
        content.add(1)
        assertEquals(Long.MAX_VALUE, content.used)
    }

    @Test fun imageAndZipEntryCountLimitsAreConsistent() {
        BackupLimits.checkImageCount(0)
        BackupLimits.checkImageCount(100_000)
        BackupLimits.checkZipEntryCount(1)
        BackupLimits.checkZipEntryCount(100_002)
        assertTrue(runCatching { BackupLimits.checkImageCount(100_001) }.exceptionOrNull() is BackupSizeLimitExceeded)
        assertTrue(runCatching { BackupLimits.checkZipEntryCount(100_003) }.exceptionOrNull() is BackupSizeLimitExceeded)
        assertTrue(runCatching { BackupLimits.checkZipEntryCount(0) }.exceptionOrNull() is IllegalArgumentException)
    }
}
