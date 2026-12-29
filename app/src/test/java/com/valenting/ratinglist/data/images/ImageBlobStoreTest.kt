package com.valenting.ratinglist.data.images

import com.valenting.ratinglist.domain.CollectionRules
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Pure file-lifecycle checks. Android decoder validation is exercised by instrumentation. */
class ImageBlobStoreTest {
    private fun exercise(block: (ImageBlobStore, File, File) -> Unit) {
        val root = Files.createTempDirectory("rating-list-images-test").toFile()
        val originals = File(root, "originals"); val drafts = File(root, "drafts")
        try { block(ImageBlobStore(originals, drafts) { require(it.length() > 0) }, originals, drafts) }
        finally { root.deleteRecursively() }
    }
    @Test fun stagedBytesCancelWithoutCreatingPermanentFiles() = exercise { store, originals, drafts ->
        val draft = CollectionRules.newId(); val bytes = byteArrayOf(1, 2, 3, 4)
        val hash = store.stage(draft, ByteArrayInputStream(bytes))
        assertTrue(store.find(hash, draft)!!.readBytes().contentEquals(bytes)); assertNull(store.find(hash))
        store.discard(draft); assertFalse(File(drafts, draft).exists()); assertTrue(originals.listFiles().orEmpty().isEmpty())
    }
    @Test fun identicalBytesShareAnOriginalAndCollectionRespectsReferences() = exercise { store, originals, _ ->
        val first = CollectionRules.newId(); val second = CollectionRules.newId(); val bytes = byteArrayOf(9, 8, 7)
        val a = store.stage(first, bytes.inputStream()); val b = store.stage(second, bytes.inputStream())
        assertEquals(a, b); store.install(setOf(a), first); store.install(setOf(b), second)
        assertEquals(1, originals.listFiles()!!.size); store.discard(first); store.discard(second)
        assertTrue(store.requireOriginal(a).readBytes().contentEquals(bytes))
        store.collect(setOf(a)); assertTrue(store.find(a) != null); store.collect(emptySet()); assertNull(store.find(a))
    }
    @Test fun wrongDigestAndMissingOrDamagedFilesFailClosed() = exercise { store, _, _ ->
        val draft = CollectionRules.newId(); val bytes = byteArrayOf(5, 6, 7)
        assertTrue(runCatching { store.stage(draft, bytes.inputStream(), "a".repeat(64)) }.isFailure)
        assertTrue(runCatching { store.install(setOf("b".repeat(64)), draft) }.isFailure)
        val hash = store.stage(draft, bytes.inputStream()); store.install(setOf(hash), draft)
        store.find(hash)!!.writeBytes(byteArrayOf(0)); assertTrue(runCatching { store.requireOriginal(hash) }.isFailure)
        store.install(setOf(hash), draft); assertTrue(store.requireOriginal(hash).readBytes().contentEquals(bytes))
    }
}
