package com.valenting.ratinglist.data.images

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageDownloadBytesTest {
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun multiBufferCopyPreservesAllOriginalBytes() {
        val bytes = ByteArray(150_003) { (it * 31).toByte() }
        val output = ByteArrayOutputStream()
        copyImageDownload(bytes.inputStream(), output, hash(bytes))
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test fun corruptedBytesCannotPassVerification() {
        val expected = byteArrayOf(1, 2, 3)
        assertTrue(runCatching {
            copyImageDownload(byteArrayOf(1, 2, 4).inputStream(), ByteArrayOutputStream(), hash(expected))
        }.isFailure)
    }

    @Test fun emptyFileIsRejectedEvenWithMatchingHash() {
        val bytes = byteArrayOf()
        assertTrue(runCatching { copyImageDownload(bytes.inputStream(), ByteArrayOutputStream(), hash(bytes)) }.isFailure)
    }

    @Test fun oversizedStreamFailsBeforeWritingExcessBytes() {
        val bytes = ByteArray(100_000)
        val output = ByteArrayOutputStream()
        assertTrue(runCatching { copyImageDownload(bytes.inputStream(), output, hash(bytes), 70_000) }.isFailure)
        assertEquals(65_536, output.size())
    }

    @Test fun outputErrorIsNotReportedAsSuccess() {
        val bytes = byteArrayOf(1, 2, 3)
        val output = object : java.io.OutputStream() {
            override fun write(b: Int) { throw java.io.IOException("test write failure") }
        }
        assertTrue(runCatching { copyImageDownload(bytes.inputStream(), output, hash(bytes)) }.exceptionOrNull() is java.io.IOException)
    }
}
