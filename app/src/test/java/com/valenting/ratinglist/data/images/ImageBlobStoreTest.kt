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

    @Test fun reusedOriginalRemainsInDraftAfterCommittedCleanup() = exercise { store, originals, drafts ->
        val first = CollectionRules.newId(); val received = CollectionRules.newId(); val bytes = byteArrayOf(21, 22, 23)
        val hash = store.stage(first, bytes.inputStream()); store.install(setOf(hash), first); store.discard(first)
        assertEquals(bytes.size.toLong(), store.retainOriginalInDraft(received, hash))
        assertEquals(bytes.size.toLong(), store.retainOriginalInDraft(received, hash))
        assertTrue(File(drafts, "$received/$hash").readBytes().contentEquals(bytes))
        assertTrue(store.hasCollectible(emptySet())); assertFalse(store.hasCollectible(setOf(hash)))
        store.collect(emptySet())
        assertFalse(File(originals, hash).exists()); assertTrue(store.find(hash, received)!!.readBytes().contentEquals(bytes))
        store.install(setOf(hash), received); store.discard(received)
        assertTrue(store.requireOriginal(hash).readBytes().contentEquals(bytes))
    }

    @Test fun reusingOriginalDoesNotChangeOtherDraftsOrTrustDamagedBytes() = exercise { store, _, drafts ->
        val first = CollectionRules.newId(); val received = CollectionRules.newId(); val unrelated = CollectionRules.newId()
        val bytes = byteArrayOf(31, 32, 33); val hash = store.stage(first, bytes.inputStream())
        store.install(setOf(hash), first); store.discard(first)
        val other = store.stage(unrelated, byteArrayOf(41, 42).inputStream())
        store.find(hash)!!.writeBytes(byteArrayOf(0, 0, 0))
        assertTrue(runCatching { store.retainOriginalInDraft(received, hash) }.isFailure)
        assertFalse(File(drafts, "$received/$hash").exists())
        store.stage(received, bytes.inputStream(), hash); store.install(setOf(hash), received)
        store.discard(received); store.collect(emptySet())
        assertTrue(store.find(other, unrelated)!!.readBytes().contentEquals(byteArrayOf(41, 42)))
    }

    @Test fun collectionDoesNotTouchUnknownFilesOrDraftDirectories() = exercise { store, originals, drafts ->
        assertTrue(originals.mkdirs()); val unknown = File(originals, "unknown-file.txt"); unknown.writeText("Keep")
        val temporary = File(originals, "install-incomplete.tmp"); temporary.writeText("Discard")
        val id = CollectionRules.newId(); val hash = store.stage(id, byteArrayOf(51, 52).inputStream())
        assertTrue(store.hasCollectible(emptySet())); store.collect(emptySet())
        assertTrue(unknown.isFile); assertFalse(temporary.exists()); assertFalse(store.hasCollectible(emptySet()))
        assertTrue(File(drafts, "$id/$hash").isFile)
    }
}
