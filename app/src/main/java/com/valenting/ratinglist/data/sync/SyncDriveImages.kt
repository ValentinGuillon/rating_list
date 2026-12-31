package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.images.ImageBlobStore

private val imageDigest = Regex("[0-9a-f]{64}")

/** Recognize image originals by the actual variant's logical name (or its
 * prepared-name digest), exact wire properties and available checksum. The
 * hash property alone also occurs on non-image records, and is insufficient.
 * Validate the last observed provider inventory, not a byte scan or proof
 * that a listing includes every concurrent upload. A missing required hash
 * or invalid recognized metadata blocks cleanup. */
internal fun syncObservedImageHashes(target: SyncRemoteTarget, files: Sequence<CloudFile>,
    used: Set<String>): Set<String>? {
    val prefix = "${target.prefix}image-"
    val stagedPrefix = "${syncSlotPrefix(target.namespace)}staged-$prefix"
    val originals = mutableSetOf<String>()
    for (file in files) {
        val hash = when {
            file.name.startsWith(prefix) -> file.name.removePrefix(prefix)
            file.name.startsWith(stagedPrefix) -> file.name.removePrefix(stagedPrefix)
            else -> {
                val prepared = syncParsePreparedName(target.namespace, file.name) ?: continue
                if (prepared.kind != "data") continue
                val candidate = file.properties["hash"] ?: continue
                if (!candidate.matches(imageDigest) || prepared.digest !=
                    syncBytesHash(target.imageName(candidate).toByteArray(Charsets.UTF_8))) continue
                candidate
            }
        }
        if (!hash.matches(imageDigest) || file.size !in 1..ImageBlobStore.MAX_IMAGE_BYTES ||
            file.properties != mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash) ||
            (file.checksum != null && file.checksum != hash)) return null
        originals += hash
    }
    // Do not authorize cleanup if a current original is absent from the
    // observed inventory and exact-ID verified references.
    if (!originals.containsAll(used)) return null
    return originals
}

/** All causal rows remain verified. Only the original bytes of an explicitly
 * retired, absent, historical-only hash may be skipped. Every actual tip and
 * every materializable merge/alternative still needs exact originals. A base
 * used only for comparison is not a current image reference. */
internal fun syncRequiredOriginals(scope: SyncScope, commits: Collection<SyncCommit>,
    permittedMissing: Set<String>): Set<String> {
    val history = buildSet { commits.forEach { addAll(it.content.imageHashes) } }
    val optional = history.intersect(permittedMissing)
    if (optional.isEmpty()) return history
    val plan = SyncHistory.plan(scope, commits)
    require(plan !is SyncPlan.Blocked)
    val parents = commits.flatMap { it.parents }.toSet()
    val live = buildSet {
        commits.filter { it.id !in parents }.forEach { addAll(it.content.imageHashes) }
        when (plan) {
            is SyncPlan.Ready -> addAll(plan.commit.content.imageHashes)
            is SyncPlan.Conflict -> plan.involvedTips.forEach { addAll(it.content.imageHashes) }
            is SyncPlan.Blocked -> error("Unverified image requirements")
        }
    }
    return (history - optional) + live
}

/** Only explicitly permitted historical-only omissions are accepted. */
internal fun SyncEpochChain.omittedOriginals(permittedMissing: Set<String>): Set<String> =
    requiredImageHashes - syncRequiredOriginals(activeScope, activeHistory, permittedMissing)

internal fun syncLogicalImageHash(target: SyncRemoteTarget, file: CloudFile): String? {
    val prefix = "${target.prefix}image-"
    if (!file.name.startsWith(prefix)) return null
    val hash = file.name.removePrefix(prefix)
    return hash.takeIf { it.matches(imageDigest) && file.size in 1..ImageBlobStore.MAX_IMAGE_BYTES &&
        file.properties == mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash) &&
        (file.checksum == null || file.checksum == hash) }
}
