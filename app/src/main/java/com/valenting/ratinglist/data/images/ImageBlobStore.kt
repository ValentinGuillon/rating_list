package com.valenting.ratinglist.data.images

import com.valenting.ratinglist.domain.ImageValues
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Original bytes are immutable, addressed by SHA-256. Draft files are separate
 * from committed files. No provider URI or archive path is used as a filename. */
class ImageBlobStore(private val originals: File, private val drafts: File,
    private val validateImage: (File) -> Unit) {
    companion object {
        const val MAX_IMAGE_BYTES = 64L * 1024 * 1024
        const val MAX_IMAGE_PIXELS = 100_000_000L
    }
    private val mutex = Mutex()
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private fun directory(id: String): File {
        require(UUID.fromString(id).toString() == id) { "Invalid image draft ID" }
        return File(drafts, id)
    }
    private fun original(hash: String): File {
        require(ImageValues.validHash(hash))
        return File(originals, hash)
    }
    fun find(hash: String, draftId: String? = null): File? {
        val file = original(hash)
        if (file.isFile) return file
        return draftId?.let { File(directory(it), hash).takeIf(File::isFile) }
    }
    fun stage(draftId: String, input: InputStream, expectedHash: String? = null): String {
        val dir = directory(draftId)
        check(dir.isDirectory || dir.mkdirs())
        val temp = File.createTempFile("incoming-", ".tmp", dir)
        try {
            val hash = FileOutputStream(temp).use { output ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_IMAGE_BYTES) { "Image too large" }
                    digest.update(buffer, 0, count)
                    output.write(buffer, 0, count)
                }
                require(total > 0) { "Empty image" }
                output.fd.sync()
                digest.digest().hex()
            }
            require(expectedHash == null || hash == expectedHash) { "Image digest mismatch" }
            validateImage(temp)
            val target = File(dir, hash)
            if (target.isFile && runCatching { fingerprint(target) == hash }.getOrDefault(false)) return hash
            if (target.exists()) check(target.delete())
            check(temp.renameTo(target)) { "Could not stage image" }
            return hash
        } finally { temp.delete() }
    }

    /** Reuse a verified local original without depending on its continued
     * presence in the committed directory. Call under exclusive(). The draft
     * owns its own directory entry until apply/discard. Hard links share the
     * immutable bytes; on filesystems without links, use the normal validated
     * staged copy. No network or original-store mutation occurs here. */
    internal fun retainOriginalInDraft(draftId: String, hash: String): Long {
        val source = requireOriginal(hash)
        val dir = directory(draftId)
        check(dir.isDirectory || dir.mkdirs())
        val target = File(dir, hash)
        val size = source.length()
        if (target.isFile && runCatching { fingerprint(target) == hash }.getOrDefault(false)) return size
        if (target.exists()) check(target.delete())
        try {
            java.nio.file.Files.createLink(target.toPath(), source.toPath())
        } catch (_: IOException) {
            source.inputStream().use { stage(draftId, it, hash) }
        } catch (_: UnsupportedOperationException) {
            source.inputStream().use { stage(draftId, it, hash) }
        }
        return size
    }

    /** Call under exclusive() before the Room transaction. Installing immutable
     * files first makes a crash leave only harmless unreferenced files, never a
     * committed row pointing to a not-yet-written file. */
    fun install(hashes: Set<String>, draftId: String?) {
        if (hashes.isEmpty()) return
        check(originals.isDirectory || originals.mkdirs())
        for (hash in hashes) {
            val target = original(hash)
            if (target.isFile && runCatching { fingerprint(target) == hash }.getOrDefault(false)) continue
            val source = draftId?.let { File(directory(it), hash) }
            require(source != null && source.isFile && fingerprint(source) == hash) { "Missing image" }
            validateImage(source)
            val temp = File.createTempFile("install-", ".tmp", originals)
            try {
                source.inputStream().use { input -> FileOutputStream(temp).use { output ->
                    input.copyTo(output); output.fd.sync()
                } }
                // A staged file with the same digest can repair a damaged copy.
                java.nio.file.Files.move(temp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
        }
    }
    fun requireOriginal(hash: String): File = original(hash).also {
        require(it.isFile && fingerprint(it) == hash) { "Missing or damaged image" }
        validateImage(it)
    }
    /** Never touch draft files or any referenced file. Query committed references
     * successfully before calling this, including all archived collections. */
    private fun collectible(file: File, referenced: Set<String>): Boolean = file.isFile &&
        (ImageValues.validHash(file.name) || file.name.startsWith("install-")) && file.name !in referenced

    /** Optimization only; the caller must still verify the reference set
     * before deleting anything. Call while holding the image lock. */
    internal fun hasCollectible(referenced: Set<String>): Boolean =
        originals.listFiles().orEmpty().any { collectible(it, referenced) }

    fun collect(referenced: Set<String>) {
        originals.listFiles().orEmpty().filter { collectible(it, referenced) }.forEach { it.delete() }
    }
    fun discard(draftId: String) { directory(draftId).deleteRecursively() }
    fun temporaryArchive(): File {
        check(drafts.isDirectory || drafts.mkdirs())
        return File.createTempFile("backup-", ".zip", drafts)
    }
    private fun fingerprint(file: File): String {
        require(file.length() in 1..MAX_IMAGE_BYTES)
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        return md.digest().hex()
    }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
}
