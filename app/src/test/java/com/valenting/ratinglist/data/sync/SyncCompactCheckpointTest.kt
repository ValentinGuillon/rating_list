package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.FieldValueEntity
import org.junit.Assert.*
import org.junit.Test

class SyncCompactCheckpointTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val target = SyncRemoteTarget("account-A", "debug", scope)
    private val now = 1_800_000_000_000L
    private val image = syncBytesHash(byteArrayOf(21, 33, 54))
    private val sample = syncCollection().let { s ->
        val field = s.fields.last().copy(name = "Image", nameKey = "image", type = "IMAGES")
        s.copy(fields = listOf(s.fields.first(), field), values = listOf(s.values.first(),
            FieldValueEntity(s.cards.single().id, field.id, s.collection.id, textValue = image)))
    }
    private val root = SyncCommit.create(scope, emptyList(), shared(sample))
    private val head = SyncCommit.create(scope, listOf(root.id), shared(sample.text(sample.fields.last().id, null)))
    private val chain = SyncEpochChain.verify(scope, listOf(root, head))
    private fun event(replica: Long, kind: SyncDeviceEventKind, commit: SyncCommit = head, revision: Long = 1): SyncDeviceEvent {
        val binding = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace,
            profileId = scope.profileId, epochId = commit.scope.epochId, replicaId = syncId(replica), appliedCommitId = commit.id,
            appliedStateId = syncId(replica + 100), journalRevision = revision, protocolVersion = SyncCommit.VERSION)
        // Canonical deterministic fixture independent of UUID.randomUUID.
        val e = SyncDeviceEvent.from(binding, syncId(replica + 200), kind)
        return if (kind == SyncDeviceEventKind.DISCONNECTED) e else e.copy(nonce = syncId(replica + 300 + revision))
    }
    private fun registration(replica: Long, commit: SyncCommit? = head, at: Long = now,
        status: SyncDeviceStatus = SyncDeviceStatus.ACTIVE): SyncDeviceRegistration {
        val contact = SyncDeviceReceipt(event(replica, SyncDeviceEventKind.CONTACT, commit ?: root, 0), at)
        val ack = commit?.let { SyncDeviceReceipt(event(replica, SyncDeviceEventKind.ACKNOWLEDGED, it), at) }
        val terminal = if (status == SyncDeviceStatus.DISCONNECTED) SyncDeviceReceipt(event(replica, SyncDeviceEventKind.DISCONNECTED), now) else null
        return SyncDeviceRegistration(syncId(replica), status, contact, ack, terminal)
    }
    private fun inventory(vararg registrations: SyncDeviceRegistration, at: Long = now) =
        SyncDeviceInventory(at, registrations.associateBy { it.replicaId })
    private fun prepare(vararg devices: SyncDeviceRegistration) = SyncCompactCheckpoint.prepare(target, chain, inventory(*devices))

    @Test fun compactRootCanBeDecodedWithoutOldCommitsOrHistoricalOriginals() {
        val a = registration(10); val b = registration(11)
        val result = prepare(a, b)!!
        val cp = result.checkpoint
        assertEquals(setOf(root.id, head.id), result.coveredCommitIds)
        assertEquals(setOf(image), result.historicalOnlyImages)
        assertEquals(emptySet<String>(), cp.currentImages)
        assertEquals(head.content, cp.root.content)
        assertEquals(SyncEpochLink.from(head), cp.link)
        val reopened = SyncCompactCheckpoint.decode(target, cp.encode())
        assertEquals(cp.id, reopened.id); assertEquals(cp.root, reopened.root)
        val successor = SyncEpochChain.verify(reopened.root.scope, listOf(reopened.root))
        assertEquals(reopened.root, successor.readyHead())
        assertEquals(emptySet<String>(), successor.requiredImageHashes)
        assertEquals(cp.successorManifestHash, syncManifestHash(successor))
        assertEquals(cp.id, prepare(b, a)!!.checkpoint.id)
    }

    @Test fun contactAndOutdatedAcknowledgementNeverAuthorizeRetirement() {
        val a = registration(10)
        assertNull(prepare(a, registration(11, null)))
        assertNull(prepare(a, registration(11, root)))
        assertNull(SyncCompactCheckpoint.prepare(target, chain, inventory()))
        assertNull(SyncCompactCheckpoint.prepare(target, SyncEpochChain.verify(scope, listOf(root)), inventory(registration(10, root))))
    }

    @Test fun expiryGraceAndTerminalDevicesRemoveOnlyTheirAcknowledgementRequirement() {
        val a = registration(10)
        val stale = registration(11, root, now - SyncDeviceRegistry.INACTIVITY_MS)
        assertNull(prepare(a, stale))
        val expired = registration(11, root, now - SyncDeviceRegistry.EXPIRY_MS, SyncDeviceStatus.EXPIRED)
        val disconnected = registration(12, root, now - 100, SyncDeviceStatus.DISCONNECTED)
        val cp = prepare(a, expired, disconnected)!!.checkpoint
        assertEquals(setOf(a.replicaId), cp.acknowledgements.keys)
        assertNotEquals(prepare(a)!!.checkpoint.registryHash, cp.registryHash)
        assertNull(prepare(expired, disconnected))
        assertNull(prepare(a, expired.copy(status = SyncDeviceStatus.ACTIVE)))
        assertNull(prepare(a, stale.copy(status = SyncDeviceStatus.EXPIRED)))
    }

    @Test fun registryHashChangesOnNewContactAcknowledgementOrDeviceButNotClockAlone() {
        val a = registration(10); val b = registration(11)
        val original = inventory(a, b)
        val hash = syncRetirementRegistryHash(target, original)!!
        assertEquals(hash, syncRetirementRegistryHash(target, original.copy(observedAt = now + 100)))
        assertNotEquals(hash, syncRetirementRegistryHash(target, inventory(a)))
        val changed = b.copy(lastContact = b.lastContact!!.copy(createdAt = now + 1))
        assertNotEquals(hash, syncRetirementRegistryHash(target, inventory(a, changed, at = now + 1)))
        val bad = b.copy(acknowledgement = b.acknowledgement!!.copy(event = b.acknowledgement.event.copy(installationId = syncId(999))))
        assertNull(prepare(a, bad))
        assertNull(prepare(a, b.copy(lastContact = null)))
    }

    @Test fun conflictAndUnmaterializedMergeAreNotCompactable() {
        val other = SyncCommit.create(scope, listOf(root.id), shared(sample.text(sample.fields.last().id, null).let { s ->
            s.copy(collection = s.collection.copy(name = "Other", nameKey = "other"))
        }))
        val unmaterialized = SyncEpochChain.verify(scope, listOf(root, head, other))
        assertNull(unmaterialized.readyHead())
        assertNull(SyncCompactCheckpoint.prepare(target, unmaterialized, inventory(registration(10))))
        val left = SyncCommit.create(scope, listOf(root.id), shared(sample.copy(collection = sample.collection.copy(name = "Left", nameKey = "left"))))
        val right = SyncCommit.create(scope, listOf(root.id), shared(sample.copy(collection = sample.collection.copy(name = "Right", nameKey = "right"))))
        val conflicted = SyncEpochChain.verify(scope, listOf(root, left, right))
        assertNull(SyncCompactCheckpoint.prepare(target, conflicted, inventory(registration(10))))
    }

    @Test fun damagedCheckpointAndWrongScopeOrAccountFailClosed() {
        val bytes = prepare(registration(10))!!.checkpoint.encode()
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target.copy(accountId = "other"), bytes) }.isFailure)
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target.copy(namespace = "release"), bytes) }.isFailure)
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target.copy(scope = scope.copy(epochId = syncId(99))), bytes) }.isFailure)
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target, bytes + 0.toByte()) }.isFailure)
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target, bytes.copyOf().apply { this[0] = 0 }) }.isFailure)
        assertTrue(runCatching { SyncCompactCheckpoint.decode(target, bytes.copyOf(bytes.size - 1)) }.isFailure)
    }

    @Test fun laterCoveredGenerationCanBeCompactedWithoutRetainingEarlierRoot() {
        val link = SyncEpochLink.from(head)
        val successor = SyncCommit.create(link.successor, emptyList(), head.content)
        val edited = SyncCommit.create(successor.scope, listOf(successor.id), shared(head.content.collections.single().rename("Later")))
        val next = SyncEpochChain.verify(successor.scope, listOf(successor, edited))
        val nextTarget = target.copy(scope = successor.scope)
        val cp = SyncCompactCheckpoint.prepare(nextTarget, next, inventory(registration(10, edited)))!!
        assertEquals(setOf(successor.id, edited.id), cp.coveredCommitIds)
        assertEquals(emptySet<String>(), cp.historicalOnlyImages)
        assertEquals(edited.content, cp.checkpoint.root.content)
        assertEquals(cp.checkpoint.root, SyncCompactCheckpoint.decode(nextTarget, cp.checkpoint.encode()).root)
        assertNull(SyncCompactCheckpoint.prepare(nextTarget, next, inventory(registration(10, head))))
    }
}
