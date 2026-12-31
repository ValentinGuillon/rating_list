package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SyncWireCommitTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val base = syncCollection()
    private val root = SyncCommit.create(scope, emptyList(), shared(base))
    private val edit = SyncCommit.create(scope, listOf(root.id), shared(base.rename("Edited")))

    @Test fun canonicalRootAndDeltaRoundTripWithIndependentWireVersion() {
        val rootBytes = SyncWireCommit.encode(root, emptyMap())
        val decoded = SyncWireCommit.parse(rootBytes).materialize(root.id, emptyMap())
        assertEquals(root, decoded)
        val parents = mapOf(root.id to decoded)
        val editBytes = SyncWireCommit.encode(edit, parents)
        assertEquals(edit, SyncWireCommit.parse(editBytes).materialize(edit.id, parents))
        assertTrue(editBytes.contentEquals(SyncWireCommit.encode(edit, mapOf(root.id to root))))
        assertEquals(1, SyncWireCommit.VERSION)
        assertEquals(1, SyncCommit.VERSION)
    }

    @Test fun publicWireRejectsDevelopmentDiscriminatorEvenWithMatchingVersion() {
        val bytes = SyncWireCommit.encode(root, emptyMap())
        val old = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(0x524C5357) }
        assertTrue(runCatching { SyncWireCommit.parse(old) }.isFailure)
    }

    @Test fun publicWireRejectsObsoleteRecoveryCommitKind() {
        val bytes = SyncWireCommit.encode(edit, mapOf(root.id to root))
        val input = java.io.DataInputStream(bytes.inputStream())
        repeat(3) { input.readInt() }; input.readUTF(); input.readUTF()
        val start = bytes.size - input.available()
        assertEquals("EDIT", input.readUTF())
        val end = bytes.size - input.available()
        val output = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(output).use { out ->
            out.write(bytes, 0, start); out.writeUTF("RECOVERY"); out.writeUTF("a".repeat(64))
            assertEquals("", input.readUTF())
            val afterResolution = bytes.size - input.available()
            assertTrue(afterResolution > end)
            out.write(bytes, afterResolution, input.available())
        }
        assertTrue(runCatching { SyncWireCommit.parse(output.toByteArray()) }.isFailure)
    }

    @Test fun smallEditBesideLargeNotepadUsesDeltaOnWire() {
        val large = base.text(base.fields.last().id, "Été\n漢字😀\n".repeat(30_000))
        val start = SyncCommit.create(scope, emptyList(), shared(large))
        val next = SyncCommit.create(scope, listOf(start.id), shared(large.rename("Edited")))
        val known = mapOf(start.id to start)
        val wire = SyncWireCommit.encode(next, known)
        assertTrue(wire.size < 1024)
        assertTrue(wire.size < SyncWireCommit.encode(start, emptyMap()).size / 100)
        assertEquals(next, SyncWireCommit.parse(wire).materialize(next.id, known))
    }

    @Test fun wrongIdentityParentProtocolTruncationAndTrailingBytesReject() {
        val parents = mapOf(root.id to root)
        val bytes = SyncWireCommit.encode(edit, parents)
        assertTrue(runCatching { SyncWireCommit.parse(bytes).materialize(root.id, parents) }.isFailure)
        assertTrue(runCatching { SyncWireCommit.parse(bytes).materialize(edit.id, emptyMap()) }.isFailure)
        val corruptVersion = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(4, 99) }
        val corruptCommitVersion = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(8, 99) }
        val corruptMagic = bytes.copyOf().also { it[0] = 0 }
        for (invalid in listOf(corruptVersion, corruptCommitVersion, corruptMagic, bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0))) {
            assertTrue(runCatching { SyncWireCommit.parse(invalid) }.isFailure)
        }
        val changed = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertTrue(runCatching { SyncWireCommit.parse(changed).materialize(edit.id, parents) }.isFailure)
    }

    @Test fun multipleParentsHaveCanonicalOrderAndResolutionProvenance() {
        val left = SyncCommit.create(scope, listOf(root.id), shared(base.rename("Left")))
        val right = SyncCommit.create(scope, listOf(root.id), shared(base.rename("Right")))
        val history = listOf(root, left, right)
        val conflict = SyncHistory.plan(scope, history) as SyncPlan.Conflict
        val resolution = (SyncHistory.resolveReviewedProfile(scope, history, conflict.conflictId, left.content) as SyncPlan.Ready).commit
        val parents = history.associateBy { it.id }
        val bytes = SyncWireCommit.encode(resolution, parents)
        val decoded = SyncWireCommit.parse(bytes).materialize(resolution.id, parents)
        assertEquals(resolution, decoded)
        assertEquals(SyncCommitKind.RESOLUTION, decoded.kind)
        assertEquals(conflict.conflictId, decoded.resolutionOf)
        assertEquals(resolution, (SyncHistory.plan(scope, history + decoded) as SyncPlan.Ready).commit)
        assertTrue(bytes.contentEquals(SyncWireCommit.encode(resolution, history.reversed().associateBy { it.id })))
    }
}
