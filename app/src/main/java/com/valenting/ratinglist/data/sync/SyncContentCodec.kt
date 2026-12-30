package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules as Rules
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID

internal class SyncEncodingLimit : IllegalArgumentException("Sync snapshot too large")

/** Internal snapshot encoding, independent of portable backup format 19.
 * Full v1 bytes are unchanged. Delta v1 is a separate local storage format,
 * not a new causal identity or remote protocol. Only canonical shared columns
 * are encoded; normalized keys are derived. */
internal object SyncContentCodec {
    const val VERSION = 1
    const val MAX_BYTES = 32 * 1024 * 1024
    private const val MAGIC = 0x524C5343 // RLSC
    private const val DELTA_MAGIC = 0x524C5344 // RLSD
    private const val DELTA_VERSION = 1
    private val digest = Regex("[0-9a-f]{64}")

    private class BoundedOutput(private val destination: OutputStream?) : OutputStream() {
        var size = 0; private set
        private fun reserve(n: Int) {
            if (n < 0 || n > MAX_BYTES - size) throw SyncEncodingLimit()
            size += n
        }
        override fun write(b: Int) { reserve(1); destination?.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { reserve(len); destination?.write(b, off, len) }
    }

    private fun encodeBytes(write: (DataOutputStream) -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(BoundedOutput(bytes)).use(write)
        return bytes.toByteArray()
    }

    fun encode(content: SyncContent): ByteArray = encodeBytes { it.full(content) }

    /** Exact canonical size without allocating a second complete byte buffer. */
    fun encodedSize(content: SyncContent): Int {
        val counter = BoundedOutput(null)
        DataOutputStream(counter).use { it.full(content) }
        return counter.size
    }

    private fun DataOutputStream.full(content: SyncContent) {
        writeInt(MAGIC); writeInt(VERSION); writeInt(content.collections.size)
        for (s in content.collections) {
            collection(s.collection)
            writeInt(s.fields.size); s.fields.forEach { field(it) }
            writeInt(s.cards.size); s.cards.forEach { card(it) }
            writeInt(s.choiceOptions.size); s.choiceOptions.forEach { option(it) }
            writeInt(s.values.size); s.values.forEach { value(it) }
        }
    }

    fun decode(bytes: ByteArray): SyncContent {
        val input = checkedInput(bytes)
        require(input.readInt() == MAGIC && input.readInt() == VERSION) { "Unsupported sync snapshot" }
        val rows = input.rows(74) {
            val c = collection(); val id = c.id
            val fields = rows(57) { field(id) }
            val cards = rows(41) { card(id) }
            val options = rows(89) { option() }
            val values = rows(98) { value(id) }
            CollectionSnapshot(c, fields, cards, values, options)
        }
        require(input.available() == 0) { "Trailing sync snapshot data" }
        val canonical = SyncContent.capture(rows)
        require(canonical.collections == rows) { "Noncanonical sync snapshot" }
        return canonical
    }

    /** Returns the exact storage dependency, or null for a full v1 checkpoint.
     * This is not a causal parent declaration. The caller must resolve it from
     * the same validated journal, bound depth, and verify the resulting hash. */
    fun deltaBase(bytes: ByteArray): String? {
        val input = checkedInput(bytes)
        return when (input.readInt()) {
            MAGIC -> { require(input.readInt() == VERSION); null }
            DELTA_MAGIC -> {
                require(input.readInt() == DELTA_VERSION) { "Unsupported sync delta" }
                requireNotNull(input.text(64)).also { require(digest.matches(it)) }
            }
            else -> error("Unknown sync storage encoding")
        }
    }

    /** A delta describes complete changed rows and explicit removals, never a
     * semantic merge or a reinterpretation of typed values. Whole collection
     * deletion is distinct from archive. Existing base rows remain immutable. */
    fun encodeDelta(base: SyncContent, target: SyncContent): ByteArray = encodeBytes { out ->
        val before = base.collections.associateBy { it.collection.id }
        val after = target.collections.associateBy { it.collection.id }
        out.writeInt(DELTA_MAGIC); out.writeInt(DELTA_VERSION); out.text(base.fingerprint)
        out.keys((before.keys - after.keys).sorted())
        val changed = target.collections.filter { before[it.collection.id] != it }
        out.writeInt(changed.size)
        for (s in changed) {
            val old = before[s.collection.id]
            out.collection(s.collection)
            out.changes(old?.fields.orEmpty(), s.fields, FieldEntity::id) { field(it) }
            out.changes(old?.cards.orEmpty(), s.cards, CardEntity::id) { card(it) }
            out.changes(old?.choiceOptions.orEmpty(), s.choiceOptions, ChoiceOptionEntity::id) { option(it) }
            out.changes(old?.values.orEmpty(), s.values, ::valueKey) { value(it) }
        }
    }

    fun decodeDelta(bytes: ByteArray, base: SyncContent): SyncContent {
        val input = checkedInput(bytes)
        require(input.readInt() == DELTA_MAGIC && input.readInt() == DELTA_VERSION)
        require(input.text(64) == base.fingerprint) { "Wrong delta base" }
        val before = base.collections.associateBy { it.collection.id }
        val removed = input.readKeys().toHashSet()
        require(before.keys.containsAll(removed)) { "Missing removed collection" }
        val changed = input.rows(74) {
            val c = collection(); val old = before[c.id]; val id = c.id
            require(id !in removed) { "Removed and changed collection" }
            val fields = changes(old?.fields.orEmpty(), 57, FieldEntity::id) { field(id) }
            val cards = changes(old?.cards.orEmpty(), 41, CardEntity::id) { card(id) }
            val options = changes(old?.choiceOptions.orEmpty(), 89, ChoiceOptionEntity::id) { option() }
            val values = changes(old?.values.orEmpty(), 98, ::valueKey) { value(id) }
            CollectionSnapshot(c, fields, cards, values, options).also { require(it != old) { "Redundant delta collection" } }
        }
        require(strictlySorted(changed.map { it.collection.id }) && input.available() == 0) { "Noncanonical delta collections" }
        val result = before.toMutableMap()
        removed.forEach(result::remove)
        changed.forEach { result[it.collection.id] = it }
        // Unlike a portable restore, all unmodified shared rows come from the
        // verified base. Validate the entire reconstructed profile, not only
        // each row change; e.g. option deletion must not strand a Choice value.
        val content = SyncContent.capture(result.values.toList())
        encodedSize(content) // Enforce the full snapshot size limit on a delta result.
        return content
    }

    private fun valueKey(row: FieldValueEntity) = "${row.cardId}:${row.fieldId}"
    private fun strictlySorted(keys: List<String>) = (1 until keys.size).all { keys[it - 1] < keys[it] }
    private fun DataOutputStream.keys(keys: List<String>) { writeInt(keys.size); keys.forEach { text(it) } }
    private fun DataInputStream.readKeys(): List<String> = rows(40) { requireNotNull(text(73)) }.also {
        require(strictlySorted(it)) { "Duplicate or unordered delta removal" }
    }
    private fun <T> DataOutputStream.changes(old: List<T>, target: List<T>, key: (T) -> String,
        writeRow: DataOutputStream.(T) -> Unit) {
        if (old == target) { writeInt(0); writeInt(0); return }
        val before = old.associateBy(key); val after = target.associateBy(key)
        keys((before.keys - after.keys).sorted())
        val changed = target.filter { before[key(it)] != it }
        writeInt(changed.size); changed.forEach { writeRow(it) }
    }
    private fun <T> DataInputStream.changes(old: List<T>, minBytes: Int, key: (T) -> String,
        readRow: DataInputStream.() -> T): List<T> {
        val removed = readKeys().toHashSet()
        val updates = rows(minBytes, readRow)
        if (removed.isEmpty() && updates.isEmpty()) return old
        val keys = updates.map(key)
        val before = old.associateBy(key)
        require(before.keys.containsAll(removed) && strictlySorted(keys) && keys.none { it in removed } &&
            updates.none { before[key(it)] == it }) { "Invalid delta row changes" }
        val result = before.toMutableMap()
        removed.forEach(result::remove)
        updates.forEach { result[key(it)] = it }
        return result.values.sortedBy(key)
    }

    private fun checkedInput(bytes: ByteArray): DataInputStream {
        require(bytes.size in 12..MAX_BYTES) { "Invalid sync snapshot size" }
        return DataInputStream(ByteArrayInputStream(bytes))
    }

    private fun DataOutputStream.collection(c: CollectionEntity) {
        text(c.id); text(c.name); writeBoolean(c.archived); writeLong(c.creationOrder); text(c.secondaryFieldId)
    }
    private fun DataInputStream.collection(): CollectionEntity {
        val id = requiredId(); val name = requiredText()
        return CollectionEntity(id, name, Rules.nameKey(name), archived = flag(), creationOrder = readLong(), secondaryFieldId = text())
    }
    private fun DataOutputStream.field(f: FieldEntity) {
        text(f.id); text(f.name); text(f.type); writeInt(f.position)
        writeBoolean(f.sortable); writeBoolean(f.isPrimary); writeBoolean(f.archived)
    }
    private fun DataInputStream.field(id: String): FieldEntity {
        val fieldId = requiredId(); val label = requiredText()
        return FieldEntity(fieldId, id, label, Rules.nameKey(label), requiredText(), readInt(), flag(), flag(), flag())
    }
    private fun DataOutputStream.card(k: CardEntity) { text(k.id); writeBoolean(k.addedAt != null); k.addedAt?.let(::writeLong) }
    private fun DataInputStream.card(id: String) = CardEntity(requiredId(), id, if (flag()) readLong() else null)
    private fun DataOutputStream.option(o: ChoiceOptionEntity) { text(o.id); text(o.fieldId); text(o.label); writeInt(o.position) }
    private fun DataInputStream.option(): ChoiceOptionEntity {
        val optionId = requiredId(); val fieldId = requiredId(); val label = requiredText()
        return ChoiceOptionEntity(optionId, fieldId, label, Rules.nameKey(label), readInt())
    }
    private fun DataOutputStream.value(v: FieldValueEntity) {
        text(v.cardId); text(v.fieldId); text(v.textValue); text(v.numberValue)
        optionalInt(v.firstYear); optionalInt(v.latestYear); text(v.choiceOptionId); text(v.dateEntryMetadata)
    }
    private fun DataInputStream.value(id: String) = FieldValueEntity(requiredId(), requiredId(), id, text(), text(), optionalInt(), optionalInt(), text(), text())

    private fun DataOutputStream.text(value: String?) {
        if (value == null) { writeInt(-1); return }
        require(value.length <= MAX_BYTES)
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES && bytes.toString(Charsets.UTF_8) == value)
        writeInt(bytes.size); write(bytes)
    }
    private fun DataOutputStream.optionalInt(value: Int?) { writeBoolean(value != null); value?.let(::writeInt) }
    private fun DataInputStream.text(maxBytes: Int = MAX_BYTES): String? {
        val n = readInt()
        if (n == -1) return null
        require(n in 0..minOf(available(), maxBytes)) { "Invalid sync string length" }
        val bytes = ByteArray(n); readFully(bytes)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
    private fun DataInputStream.requiredText(): String = requireNotNull(text())
    private fun DataInputStream.requiredId(): String = requireNotNull(text(36)).also {
        require(it.length == 36 && UUID.fromString(it).toString() == it) { "Invalid sync entity ID" }
    }
    private fun DataInputStream.flag(): Boolean = when (readUnsignedByte()) {
        0 -> false; 1 -> true; else -> error("Invalid sync boolean")
    }
    private fun DataInputStream.optionalInt(): Int? = if (flag()) readInt() else null
    private inline fun <T> DataInputStream.rows(minBytes: Int, readRow: DataInputStream.() -> T): List<T> {
        val n = readInt()
        require(n in 0..available() / minBytes) { "Invalid sync row count" }
        val result = ArrayList<T>(minOf(n, 1024))
        repeat(n) { result.add(readRow()) }
        return result
    }
}

internal fun syncBytesHash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 255) }
