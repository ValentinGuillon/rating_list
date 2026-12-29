package com.valenting.ratinglist.data.backup

/** Shared resource guards for portable ZIPs and complete cloud snapshots.
 * Count unique image blobs, not references to an image in different cards. */
internal object BackupLimits {
    const val MAX_IMAGE_COUNT = 100_000
    const val MAX_ZIP_ENTRIES = MAX_IMAGE_COUNT + 2 // profile.json and optional images/ directory
    const val MAX_CONTENT_BYTES = 32L * 1024 * 1024 * 1024
    // Separate wire limit so ZIP headers, descriptors, ZIP64 records and
    // incompressible DEFLATE data cannot make our own exports unreadable.
    const val MAX_ZIP_BYTES = MAX_CONTENT_BYTES + 256L * 1024 * 1024

    fun checkImageCount(count: Int) {
        require(count >= 0)
        if (count > MAX_IMAGE_COUNT) throw BackupSizeLimitExceeded()
    }

    fun checkZipEntryCount(count: Int) {
        require(count >= 1)
        if (count > MAX_ZIP_ENTRIES) throw BackupSizeLimitExceeded()
    }

    fun contentBudget() = BackupByteBudget(MAX_CONTENT_BYTES)
    fun zipBudget() = BackupByteBudget(MAX_ZIP_BYTES)
}

/** A failed reservation never advances the counter. Subtract before adding to
 * avoid signed Long overflow even when metadata advertises a malicious size. */
internal class BackupByteBudget(private val limit: Long) {
    init { require(limit >= 0) }
    var used: Long = 0
        private set
    fun fits(bytes: Long): Boolean = bytes >= 0 && bytes <= limit - used
    fun add(bytes: Long) {
        require(bytes >= 0)
        if (!fits(bytes)) throw BackupSizeLimitExceeded()
        used += bytes
    }
}

internal class BackupSizeLimitExceeded : IllegalArgumentException("Backup exceeds the supported size or image count")
