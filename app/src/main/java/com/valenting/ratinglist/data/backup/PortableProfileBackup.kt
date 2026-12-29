package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.domain.ImageValues
import java.io.BufferedInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Portable archives use exactly profile.json and images/<SHA-256>. Images
 * retain their original bytes; thumbnails are never backed up. Import stages
 * all referenced bytes before exposing a profile for confirmation. */
object PortableProfileBackup {
    /** The caller owns the stream and serializes the snapshot with the image store. */
    fun write(profile: ProfileBackup, store: ImageBlobStore, output: OutputStream) {
        val json = ProfileBackupCodec.encode(profile)
        val hashes = profile.imageHashes.sorted()
        if (hashes.isEmpty()) { output.write(json); output.flush(); return }
        BackupLimits.checkImageCount(hashes.size)
        val content = BackupLimits.contentBudget().apply { add(json.size.toLong()) }
        val files = hashes.map { hash -> store.requireOriginal(hash).also { content.add(it.length()) } }
        val wire = BackupLimits.zipBudget()
        val nonClosing = object : FilterOutputStream(output) {
            override fun close() { flush() }
            override fun write(b: Int) { wire.add(1); out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { wire.add(len.toLong()); out.write(b, off, len) }
        }
        ZipOutputStream(nonClosing).use { zip ->
            zip.putNextEntry(ZipEntry("profile.json")); zip.write(json); zip.closeEntry()
            for ((hash, file) in hashes.zip(files)) {
                zip.putNextEntry(ZipEntry("images/$hash"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** On any invalid archive, discard all staged data; existing originals and
     * the database have not been touched. Extra valid image blobs are tolerated
     * for hand-edited JSON, but never installed unless referenced. */
    fun read(input: InputStream, store: ImageBlobStore, draftId: String): ProfileBackup {
        val buffered = BufferedInputStream(input)
        buffered.mark(4)
        val zipSignature = buffered.read() == 0x50 && buffered.read() == 0x4b
        buffered.reset()
        if (!zipSignature) return ProfileBackupCodec.read(buffered).also {
            require(it.imageHashes.isEmpty()) { "Image references require a ZIP backup" }
        }
        val archive = store.temporaryArchive()
        try {
            archive.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                val wire = BackupLimits.zipBudget()
                while (true) {
                    val size = buffered.read(buffer)
                    if (size < 0) break
                    wire.add(size.toLong())
                    out.write(buffer, 0, size)
                }
            }
            ZipFile(archive).use { zip ->
                BackupLimits.checkZipEntryCount(zip.size())
                val entries = zip.entries().toList()
                require(entries.map { it.name }.toSet().size == entries.size) { "Duplicate archive entries" }
                require(entries.all { entry ->
                    if (entry.isDirectory) entry.name == "images/" && entry.size == 0L
                    else entry.name == "profile.json" ||
                        (entry.name.startsWith("images/") && ImageValues.validHash(entry.name.removePrefix("images/")))
                }) { "Invalid archive entry" }
                val content = BackupLimits.contentBudget()
                for (entry in entries) {
                    require(entry.size >= 0)
                    val limit = if (entry.name == "profile.json") ProfileBackupCodec.MAX_BYTES.toLong() else ImageBlobStore.MAX_IMAGE_BYTES
                    if (entry.size > limit) throw BackupSizeLimitExceeded()
                    content.add(entry.size)
                }
                val json = requireNotNull(zip.getEntry("profile.json")) { "Missing profile" }
                val profile = checkedEntry(zip, json, ProfileBackupCodec::read)
                val hashes = entries.filter { !it.isDirectory && it.name != "profile.json" }.associateBy { it.name.removePrefix("images/") }
                BackupLimits.checkImageCount(hashes.size)
                require(hashes.keys.containsAll(profile.imageHashes)) { "Missing referenced images" }
                for ((hash, entry) in hashes) checkedEntry(zip, entry) { stream -> store.stage(draftId, stream, hash) }
                return profile
            }
        } catch (e: Exception) {
            store.discard(draftId)
            throw e
        } finally { archive.delete() }
    }

    private fun <T> checkedEntry(zip: ZipFile, entry: ZipEntry, read: (InputStream) -> T): T {
        val crc = CRC32()
        var total = 0L
        return zip.getInputStream(entry).use { raw ->
            val checked = object : InputStream() {
                override fun read(): Int = raw.read().also { if (it >= 0) { crc.update(it); total++; require(total <= entry.size) } }
                override fun read(b: ByteArray, off: Int, len: Int): Int = raw.read(b, off, len).also {
                    if (it > 0) { crc.update(b, off, it); total += it; require(total <= entry.size) }
                }
            }
            read(checked).also { require(total == entry.size && crc.value == entry.crc) { "Corrupt archive entry" } }
        }
    }
}
