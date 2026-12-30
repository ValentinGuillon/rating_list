package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.RatingListDatabase
import java.util.WeakHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An interactive staged editor must not be invalidated by an incoming write.
 * This gate is shared by every repository for the same Room instance. No
 * database, network or image-store lock is held for the life of an editor.
 * The check is made INSIDE the remote content transaction: an editor registers
 * before reading its snapshot, so if application has already begun, that read
 * is serialized after it by Room and sees the new coherent base. */
internal class SyncEditorGate {
    private var count = 0
    private val _open = MutableStateFlow(false)
    val open = _open.asStateFlow()

    @Synchronized fun enter(): AutoCloseable {
        count++
        _open.value = true
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    check(count > 0)
                    count--
                    _open.value = count != 0
                }
            }
        }
    }

    @Synchronized fun requireApplicationAllowed() {
        if (count != 0) throw SyncEditorOpen()
    }

    companion object {
        private val databases = WeakHashMap<RatingListDatabase, SyncEditorGate>()
        @Synchronized fun forDatabase(db: RatingListDatabase): SyncEditorGate =
            databases.getOrPut(db) { SyncEditorGate() }
    }
}

internal class SyncEditorOpen : IllegalStateException("A staged editor is open")

/** A tiny saveable identity, not a second serialized copy of the user's
 * collection. The screen must not bind a restored draft to a different shared
 * base. Ordinary local-only editors retain their existing behavior. */
internal data class SyncEditorRead(val snapshot: CollectionSnapshot?, val stamp: String) {
    companion object {
        const val LOCAL = "local"
        fun sharedStamp(profileId: String, snapshot: CollectionSnapshot?): String =
            "$profileId/${snapshot?.let { SyncContent.capture(listOf(it)).fingerprint } ?: "missing"}"
    }
}
