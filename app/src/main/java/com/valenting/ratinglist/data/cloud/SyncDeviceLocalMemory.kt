package com.valenting.ratinglist.data.cloud

import android.util.AtomicFile
import com.valenting.ratinglist.data.sync.SyncDeviceFence
import com.valenting.ratinglist.data.sync.SyncDeviceMemory
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** Separate from connection settings. An authorization retry does not erase
 * the installation identity or the observed registry fence. No OS backup. */
internal class SyncDeviceLocalMemory(file: File) : SyncDeviceMemory {
    private val disk = AtomicFile(file)
    private data class State(val installation: String, val fence: SyncDeviceFence?, val pendingDisconnection: String?)
    private var state: State = try {
        val p = disk.readFully().toString(Charsets.UTF_8).split('\n')
        require(p.size == 6 && p[0] == "1" && p[5].isEmpty() && UUID.fromString(p[1]).toString() == p[1])
        val pending = p[4].takeIf { it != "-" }?.also { require(UUID.fromString(it).toString() == it) }
        State(p[1], if (p[2] == "-" && p[3] == "-") null else SyncDeviceFence(p[2], p[3]), pending)
    } catch (e: FileNotFoundException) {
        if (file.exists() || File(file.path + ".bak").exists()) throw e
        State(UUID.randomUUID().toString(), null, null).also(::write)
    }
    override val installationId get() = state.installation
    override fun fence() = state.fence
    override fun remember(fence: SyncDeviceFence) {
        if (state.fence != fence) state.copy(fence = fence).also { write(it); state = it }
    }
    override fun pendingDisconnection() = state.pendingDisconnection
    override fun beginDisconnection(replicaId: String) {
        require(UUID.fromString(replicaId).toString() == replicaId)
        if (state.pendingDisconnection != replicaId) state.copy(pendingDisconnection = replicaId).also { write(it); state = it }
    }
    private fun write(next: State) {
        val bytes = listOf("1", next.installation, next.fence?.replicaId ?: "-", next.fence?.recordId ?: "-", next.pendingDisconnection ?: "-")
            .joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
        val stream = disk.startWrite()
        try { stream.write(bytes); disk.finishWrite(stream) }
        catch (e: Exception) { disk.failWrite(stream); throw e }
    }
}
