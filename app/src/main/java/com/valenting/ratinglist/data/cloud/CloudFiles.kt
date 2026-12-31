package com.valenting.ratinglist.data.cloud

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** An immutable file in the application-private Drive namespace. */
internal data class CloudFile(val id: String, val name: String, val size: Long,
    val checksum: String?, val properties: Map<String, String> = emptyMap(),
    val createdAtMillis: Long? = null)

internal interface CloudFiles {
    /** Exact hashes excluded by an accepted publication fence. Only an
     * authority view may supply this evidence; ordinary missing files never do.
     * Read together with the most recent list() result. */
    val retiredImageHashes: Set<String> get() = emptySet()
    suspend fun list(): List<CloudFile>
    suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile
    suspend fun <T> read(id: String, read: (InputStream) -> T): T
    suspend fun delete(id: String)
}

/** Optional one-shot coordination transport. These IDs come from Drive, not
 * from a name, hash or client-generated UUID. A create at an already occupied
 * reserved ID must NOT overwrite its existing contents. Only an explicit
 * provider not-found response may produce null from [findReserved]. */
internal interface CloudReservedFiles : CloudFiles {
    suspend fun reserveId(): String
    suspend fun findReserved(id: String): CloudFile?
    suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile
}

internal class CloudSlotOccupied : IOException("Reserved Drive file ID is already occupied")

internal fun sha256(file: File): String = file.inputStream().use { sha256(it, file.length()) }
internal fun sha256(input: InputStream, expected: Long): String = digest(input, expected)
private fun digest(input: InputStream, expected: Long): String {
    require(expected >= 0)
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer); if (n < 0) break
        size += n; require(size <= expected); digest.update(buffer, 0, n)
    }
    require(size == expected)
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
internal fun InputStream.readBounded(limit: Long): ByteArray {
    require(limit in 0..Int.MAX_VALUE.toLong())
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer); if (n < 0) break
        if (output.size().toLong() + n > limit) throw IOException("Cloud response too large")
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}
