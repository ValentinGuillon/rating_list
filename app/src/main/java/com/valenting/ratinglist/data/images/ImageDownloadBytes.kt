package com.valenting.ratinglist.data.images

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Copy the original, not a decoded bitmap. The destination remains private or
 * pending until the entire bounded stream matches the stored image identity. */
internal fun copyImageDownload(input: InputStream, output: OutputStream, expectedHash: String,
    maximumBytes: Long = ImageBlobStore.MAX_IMAGE_BYTES) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var size = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        size += count
        require(size <= maximumBytes) { "Image too large" }
        digest.update(buffer, 0, count)
        output.write(buffer, 0, count)
    }
    require(size > 0 && digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expectedHash) {
        "Missing or damaged image"
    }
}
