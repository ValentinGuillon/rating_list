package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** UTF-8 JSON. Explicit fields and schema version; no serialization of SQLite internals. */
object ProfileBackupCodec {
    const val FORMAT = "rating-list-profile"
    const val VERSION = 6
    const val MAX_BYTES = 32 * 1024 * 1024

    fun encode(profile: ProfileBackup): ByteArray {
        ProfileBackupValidation.validate(profile)
        val unified = profile.withUnifiedDates()
        ProfileBackupValidation.validate(unified)
        val root = obj("format" to FORMAT, "version" to VERSION,
            "preferences" to obj("language" to profile.preferences.language.tag, "darkTheme" to profile.preferences.darkTheme),
            "collections" to arr(unified.collections.map(::encodeCollection)))
        return root.toString(2).toByteArray(Charsets.UTF_8).also { require(it.size <= MAX_BYTES) { "Backup too large" } }
    }

    fun read(input: InputStream): ProfileBackup {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size == -1) break
            require(bytes.size() + size <= MAX_BYTES) { "Backup too large" }
            bytes.write(buffer, 0, size)
        }
        return decode(bytes.toByteArray())
    }

    fun decode(bytes: ByteArray): ProfileBackup {
        require(bytes.size <= MAX_BYTES)
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        checkDepth(text)
        val tokener = JSONTokener(text)
        val root = tokener.nextValue() as? JSONObject ?: error("Expected profile object")
        require(tokener.nextClean() == '\u0000') { "Trailing data" }
        require(root.str("format") == FORMAT) { "Unknown backup format" }
        val version = root.long("version")
        if (version !in 1L..VERSION.toLong()) throw UnsupportedProfileVersion()
        val prefs = root.getJSONObject("preferences")
        val lang = AppLanguage.entries.singleOrNull { it.tag == prefs.str("language") } ?: error("Unknown language")
        val profile = ProfileBackup(AppPreferences(lang, prefs.optional("darkTheme")?.let { it as? Boolean ?: error("Invalid theme") }),
            root.objects("collections").map { decodeCollection(it, version) })
        ProfileBackupValidation.validate(profile)
        return profile.withUnifiedDates().also(ProfileBackupValidation::validate)
    }

    private fun checkDepth(text: String) {
        var depth = 0; var quote = false; var escape = false
        for (c in text) {
            if (quote) {
                if (escape) escape = false else if (c == '\\') escape = true else if (c == '"') quote = false
            } else when (c) {
                '"' -> quote = true
                '{', '[' -> { depth++; require(depth <= 32) { "Excessive nesting" } }
                '}', ']' -> { depth--; require(depth >= 0) }
                '\'' -> error("Expected JSON double quotes")
                '\u0000' -> error("Invalid JSON")
            }
        }
        require(depth == 0 && !quote)
    }

    private fun encodeCollection(s: CollectionSnapshot): JSONObject {
        val c = s.collection
        return obj("id" to c.id, "name" to c.name, "archived" to c.archived,
            "creationOrder" to c.creationOrder, "sortFieldId" to c.sortFieldId, "descending" to c.descending,
            "secondaryFieldId" to c.secondaryFieldId, "sortStatus" to c.sortStatus,
            "fields" to arr(s.fields.map { f -> obj("id" to f.id, "name" to f.name, "type" to f.type, "position" to f.position,
                "sortable" to f.sortable, "primary" to f.isPrimary, "archived" to f.archived) }),
            "cards" to arr(s.cards.map { k -> obj("id" to k.id) }),
            "ratingOptions" to arr(s.ratingOptions.map { o -> obj("id" to o.id, "fieldId" to o.fieldId, "label" to o.label, "position" to o.position) }),
            "values" to arr(s.values.map { v -> obj("cardId" to v.cardId, "fieldId" to v.fieldId, "text" to v.textValue,
                "number" to v.numberValue, "firstYear" to v.firstYear, "latestYear" to v.latestYear,
                "ratingOptionId" to v.ratingOptionId, "status" to v.statusValue) }))
    }

    private fun decodeCollection(j: JSONObject, version: Long): CollectionSnapshot {
        val id = j.str("id"); val name = j.str("name")
        val c = CollectionEntity(id, name, Rules.nameKey(name), j.bool("archived"), j.nullStr("sortFieldId"),
            j.bool("descending"), j.nullStr("secondaryFieldId"), j.long("creationOrder"), j.nullStr("sortStatus"))
        val fields = j.objects("fields").map { f ->
            val n = f.str("name")
            FieldEntity(f.str("id"), id, n, Rules.nameKey(n), f.str("type"), f.int("position"), f.bool("sortable"), f.bool("primary"), f.bool("archived"))
        }
        val cardRows = j.objects("cards")
        val cards = cardRows.map { k -> CardEntity(k.str("id"), id) }
        val options = j.objects("ratingOptions").map { o -> val n = o.str("label"); RatingOptionEntity(o.str("id"), o.str("fieldId"), n, Rules.nameKey(n), o.int("position")) }
        val values = j.objects("values").map { v -> FieldValueEntity(v.str("cardId"), v.str("fieldId"), id,
            v.nullStr("text"), v.nullStr("number"), v.nullInt("firstYear"), v.nullInt("latestYear"), v.nullStr("ratingOptionId"), v.nullStr("status")) }
        if (version >= 6) {
            require(cardRows.none { it.has("name") }) { "Obsolete card name in typed profile" }
            return CollectionSnapshot(c, fields, cards, values, options)
        }
        val primary = fields.singleOrNull { it.isPrimary } ?: error("Invalid legacy primary field")
        require(!primary.archived && primary.sortable && primary.type == "TEXT")
        require(values.none { it.fieldId == primary.id }) { "Conflicting legacy primary value" }
        val primaryValues = cardRows.zip(cards).map { (row, card) ->
            val legacyName = row.str("name")
            require(Rules.name(legacyName) == legacyName) { "Invalid legacy card name" }
            FieldValueEntity(card.id, primary.id, id, textValue = legacyName)
        }
        // Old backups permitted moving the primary. Keep every other field in its old relative order.
        require(fields.all { it.position >= 0 })
        val ordered = if (primary.position == 0 && fields.none { !it.isPrimary && it.position == 0 }) fields
            else (listOf(primary) + fields.filterNot { it.isPrimary }.sortedWith(compareBy({ it.position }, { it.id })))
                .mapIndexed { index, f -> f.copy(position = index) }
        return CollectionSnapshot(c, ordered, cards.sortedBy { it.id },
            (values + primaryValues).sortedWith(compareBy({ it.cardId }, { it.fieldId })), options)
    }

    private fun obj(vararg values: Pair<String, Any?>) = JSONObject().apply { values.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }
    private fun arr(values: List<JSONObject>) = JSONArray().apply { values.forEach { put(it) } }
    private fun JSONObject.objects(key: String) = getJSONArray(key).let { a -> List(a.length()) { a.getJSONObject(it) } }
    private fun JSONObject.optional(key: String): Any? = get(key).let { if (it === JSONObject.NULL) null else it }
    private fun JSONObject.str(key: String): String = get(key) as? String ?: error("Expected string: $key")
    private fun JSONObject.nullStr(key: String): String? = optional(key)?.let { it as? String ?: error("Expected string: $key") }
    private fun JSONObject.bool(key: String): Boolean = get(key) as? Boolean ?: error("Expected boolean: $key")
    private fun integer(value: Any): Long = when (value) {
        is Int -> value.toLong(); is Long -> value; else -> error("Expected integer")
    }
    private fun JSONObject.long(key: String): Long = integer(get(key))
    private fun checkedInt(value: Long) = value.also { require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) }.toInt()
    private fun JSONObject.int(key: String): Int = checkedInt(long(key))
    private fun JSONObject.nullInt(key: String): Int? = optional(key)?.let { checkedInt(integer(it)) }
}

class UnsupportedProfileVersion : IllegalArgumentException("Unsupported profile version")
