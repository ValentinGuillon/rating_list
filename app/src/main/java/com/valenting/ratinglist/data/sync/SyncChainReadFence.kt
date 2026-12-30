package com.valenting.ratinglist.data.sync

import java.util.UUID

/** A durable reminder of *observed names*, not verified content or coverage.
 * Names can be listed before their bytes or dependencies become available.
 * Retain their logical identities even if a later listing omits them. Only a
 * complete, verified chain containing every observed logical record can pass.
 * Physical duplicate files with the same logical name are not new commits. */
internal data class SyncChainReadFence private constructor(val origin: SyncScope, val readId: String,
    val required: Set<String>, val overflow: Boolean) {
    init {
        require(UUID.fromString(readId).toString() == readId)
        require(required.size <= MAX_RECORDS && required.all(digest::matches))
    }

    fun restart(id: String) = copy(readId = id)

    fun remember(target: SyncRemoteTarget, names: Iterable<String>): SyncChainReadFence {
        require(target.scope == origin)
        if (overflow) return this
        val prefix = "${target.prefix}${origin.profileId}-"
        val next = required.toMutableSet()
        for (name in names) {
            if (!name.startsWith(prefix)) continue
            // Unknown names in the reserved profile namespace are retained as
            // barriers as well. Never silently interpret them as absence.
            val key = recordKey(name)
            if (key in next) continue
            if (next.size == MAX_RECORDS) return copy(required = next.toSet(), overflow = true)
            next += key
        }
        return copy(required = next.toSet())
    }

    fun requireCovered(target: SyncRemoteTarget, chain: SyncEpochChain, id: String?) {
        if (target.scope != origin || chain.origin != origin || readId != id) throw SyncJournalStale()
        // A cap is not permission to forget the records that did not fit.
        if (overflow || !recordKeys(target, chain).containsAll(required)) throw SyncEpochRecoveryRequired()
        chain.staleAcceptances.forEach { accepted ->
            if (recordKey(target.staleAcceptanceName(accepted.proof.id)) !in required ||
                recordKey(target.copy(scope = accepted.commit.scope).commitName(accepted.commit.id)) !in required)
                throw SyncEpochRecoveryRequired()
        }
    }

    fun encode(): String = listOf("RLS-READ-1", origin.profileId, origin.epochId, readId,
        if (overflow) "1" else "0", required.sorted().joinToString(",")).joinToString("\n")
        .also { require(it.length <= SyncChainManifest.MAX_CHARS) }

    companion object {
        const val MAX_RECORDS = SyncEpochChain.MAX_CHAIN_COMMITS + SyncEpochChain.MAX_LINKS * (SyncRecoveryProof.MAX_PROOFS + 1) + SyncEpochChain.MAX_STALE_ACCEPTANCES
        private val digest = Regex("[0-9a-f]{64}")
        private fun recordKey(name: String) = syncBytesHash(name.toByteArray(Charsets.UTF_8))

        fun begin(origin: SyncScope, id: String) = SyncChainReadFence(origin, id, emptySet(), false)

        fun recordKeys(target: SyncRemoteTarget, chain: SyncEpochChain): Set<String> {
            require(chain.origin == target.scope)
            return buildSet {
                chain.histories.forEach { history -> history.forEach { commit ->
                    add(recordKey(target.copy(scope = commit.scope).commitName(commit.id)))
                } }
                chain.staleAcceptances.forEach { add(recordKey(target.staleAcceptanceName(it.proof.id))) }
                chain.ledgers.forEach { ledger ->
                    val link = ledger.transition.link
                    val prefix = "${target.prefix}${link.source.profileId}-${link.source.epochId}-"
                    add(recordKey("${prefix}checkpoint-${link.id}.bin"))
                    ledger.proofs.forEach { add(recordKey("${prefix}recovery-${it.id}.bin")) }
                }
            }
        }

        fun decode(raw: String): SyncChainReadFence {
            require(raw.length <= SyncChainManifest.MAX_CHARS)
            val lines = raw.split('\n')
            require(lines.size == 6 && lines[0] == "RLS-READ-1" && lines[4] in listOf("0", "1"))
            val ids = if (lines[5].isEmpty()) emptyList() else lines[5].split(',')
            require(ids.size <= MAX_RECORDS && ids == ids.distinct().sorted())
            return SyncChainReadFence(SyncScope(lines[1], lines[2]), lines[3], ids.toSet(), lines[4] == "1")
                .also { require(it.encode() == raw) }
        }
    }
}

/** A single tracked read. Start it durably before any network observation.
 * Local edits may advance the journal while the network is in flight, but a
 * newer read supersedes this ID. Neither this ticket nor listed names confer
 * permission to apply or acknowledge remote changes. */
internal data class SyncChainReadTicket(val target: SyncRemoteTarget, val replicaId: String, val id: String)
