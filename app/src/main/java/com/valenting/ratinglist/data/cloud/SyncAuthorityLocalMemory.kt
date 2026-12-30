package com.valenting.ratinglist.data.cloud

import android.util.AtomicFile
import com.valenting.ratinglist.data.sync.SyncAuthorityMemory
import com.valenting.ratinglist.data.sync.SyncAuthorityWitness
import java.io.File
import java.io.FileNotFoundException

/** Per-account/variant authority witness, in noBackupFilesDir. Never cleared
 * by disconnect or credential refresh; never written into portable exports. */
internal class SyncAuthorityLocalMemory(file: File) : SyncAuthorityMemory {
    private val disk = AtomicFile(file)
    private var state: SyncAuthorityWitness? = try {
        val p = disk.readFully().toString(Charsets.UTF_8).split('\n')
        require(p.size == 8 && p[0] == "1" && p[7].isEmpty() && p[6] in setOf("0", "1"))
        SyncAuthorityWitness(p[1], p[2], p[3].toLong(), p[4], p[5], p[6] == "1")
    } catch (e: FileNotFoundException) {
        if (file.exists() || File(file.path + ".bak").exists()) throw e
        null
    }
    override fun witness() = state
    override fun remember(value: SyncAuthorityWitness) {
        if (state == value) return
        state?.let {
            require(it.rootId == value.rootId && it.rootHash == value.rootHash && value.sequence >= it.sequence &&
                (value.sequence != it.sequence || it.copy(pending = false) == value.copy(pending = false)) &&
                (it.pending || !value.pending))
        }
        val bytes = listOf("1", value.rootId, value.rootHash, value.sequence.toString(), value.nextSlotId,
            value.previousHash, if (value.pending) "1" else "0").joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
        val stream = disk.startWrite()
        try { stream.write(bytes); disk.finishWrite(stream) }
        catch (e: Exception) { disk.failWrite(stream); throw e }
        state = value
    }
}
