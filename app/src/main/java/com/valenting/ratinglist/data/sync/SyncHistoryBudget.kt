package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.BackupLimits

/** Shared logical replay budget. A decoder must account for reconstructed
 * content, not merely the compressed/delta wire bytes. Once exhausted, it
 * cannot accept later inputs. */
internal class SyncHistoryBudget {
    private val seen = mutableSetOf<String>()
    private val images = mutableSetOf<String>()
    private var bytes = 0L
    private var rows = 0L
    private var exhausted = false
    fun add(content: SyncContent): Boolean {
        if (exhausted) return false
        if (!seen.add(content.fingerprint)) return true
        bytes += try { SyncContentCodec.encodedSize(content).toLong() }
        catch (_: SyncEncodingLimit) { exhausted = true; return false }
        images.addAll(content.imageHashes)
        rows += content.collections.sumOf { 1L + it.fields.size + it.cards.size + it.choiceOptions.size + it.values.size }
        exhausted = bytes > 128L * 1024 * 1024 || rows > 1_000_000L || images.size > BackupLimits.MAX_IMAGE_COUNT
        return !exhausted
    }
}

internal fun syncHistoryWithinBudget(commits: Collection<SyncCommit>): Boolean {
    val budget = SyncHistoryBudget()
    return commits.all { budget.add(it.content) }
}
