package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.AddedTimestamp
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** UTF-8 JSON. Explicit fields and schema version; no serialization of SQLite internals. */
object ProfileBackupCodec {
    const val FORMAT = "rating-list-portable-profile"
    const val VERSION = 1
    const val MAX_BYTES = 32 * 1024 * 1024

    fun encode(profile: ProfileBackup): ByteArray {
        ProfileBackupValidation.validate(profile)
        val metadata = requireNotNull(profile.metadata) { "Missing backup identity" }
        val root = obj("format" to FORMAT, "version" to VERSION,
            "metadata" to obj("profileId" to metadata.head.profileId, "revision" to metadata.head.revision,
                "stateId" to metadata.head.stateId, "parentStateId" to metadata.head.parentStateId,
                "backupId" to metadata.backupId, "previousBackupId" to metadata.previousBackupId,
                "exportedAt" to AddedTimestamp.encode(metadata.exportedAt), "contentHash" to metadata.contentHash),
            "preferences" to obj("language" to profile.preferences.language.tag, "darkTheme" to profile.preferences.darkTheme,
                "use24HourClock" to profile.preferences.use24HourClock),
            "collections" to arr(profile.collections.map(::encodeCollection)))
        return root.toString(2).toByteArray(Charsets.UTF_8).also { if (it.size > MAX_BYTES) throw BackupSizeLimitExceeded() }
    }

    fun read(input: InputStream): ProfileBackup {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size == -1) break
            if (size > MAX_BYTES - bytes.size()) throw BackupSizeLimitExceeded()
            bytes.write(buffer, 0, size)
        }
        return decode(bytes.toByteArray())
    }

    fun decode(bytes: ByteArray): ProfileBackup {
        if (bytes.size > MAX_BYTES) throw BackupSizeLimitExceeded()
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        checkDepth(text)
        val tokener = JSONTokener(text)
        val root = tokener.nextValue() as? JSONObject ?: error("Expected profile object")
        require(tokener.nextClean() == '\u0000') { "Trailing data" }
        require(root.str("format") == FORMAT) { "Unknown backup format" }
        val version = root.long("version")
        if (version != VERSION.toLong()) throw UnsupportedProfileVersion()
        root.requireKeys("format", "version", "metadata", "preferences", "collections")
        val prefs = root.getJSONObject("preferences").apply { requireKeys("language", "darkTheme", "use24HourClock") }
        val lang = AppLanguage.entries.singleOrNull { it.tag == prefs.str("language") } ?: error("Unknown language")
        val profile = ProfileBackup(AppPreferences(lang, prefs.optional("darkTheme")?.let { it as? Boolean ?: error("Invalid theme") },
            use24HourClock = prefs.bool("use24HourClock")),
            root.objects("collections").map(::decodeCollection), decodeMetadata(root.getJSONObject("metadata")))
        ProfileBackupValidation.validate(profile)
        return profile
    }

    private fun decodeMetadata(j: JSONObject): ProfileBackupMetadata {
        j.requireKeys("profileId", "revision", "stateId", "parentStateId", "backupId", "previousBackupId", "exportedAt", "contentHash")
        return ProfileBackupMetadata(
            ProfileHead(j.str("profileId"), j.long("revision"), j.str("stateId"), j.nullStr("parentStateId")),
            j.str("backupId"), j.nullStr("previousBackupId"), AddedTimestamp.decode(j.str("exportedAt")), j.str("contentHash"))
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
        return obj("id" to c.id, "name" to c.name, "archived" to c.archived, "hidden" to c.hidden,
            "creationOrder" to c.creationOrder, "sortFieldId" to c.sortFieldId, "descending" to c.descending,
            "secondaryFieldId" to c.secondaryFieldId, "sortStrategy" to c.sortStrategy, "searchCriteria" to c.searchCriteria,
            "fields" to arr(s.fields.map { f -> obj("id" to f.id, "name" to f.name, "type" to f.type, "position" to f.position,
                "sortable" to f.sortable, "primary" to f.isPrimary, "archived" to f.archived) }),
            "cards" to arr(s.cards.map { k -> obj("id" to k.id, "addedAt" to k.addedAt?.let(AddedTimestamp::encode)) }),
            "choiceOptions" to arr(s.choiceOptions.map { o -> obj("id" to o.id, "fieldId" to o.fieldId, "label" to o.label, "position" to o.position) }),
            "values" to arr(s.values.map { v -> obj("cardId" to v.cardId, "fieldId" to v.fieldId, "text" to v.textValue,
                "number" to v.numberValue,
                "choiceOptionId" to v.choiceOptionId,
                "dateEntries" to v.dateEntryMetadata?.let { raw -> arr(DateEntryMetadataCodec.decode(raw).map { entry ->
                    obj("id" to entry.id, "reminder" to entry.reminder?.let { r -> obj(
                        "pattern" to r.pattern.encode(), "repeat" to r.repeat, "offsetSeconds" to r.offsetSeconds,
                        "enabled" to r.enabled, "onceAt" to r.onceAt?.toString()) })
                }) }) }))
    }

    private fun decodeCollection(j: JSONObject): CollectionSnapshot {
        j.requireKeys("id", "name", "archived", "hidden", "creationOrder", "sortFieldId", "descending", "secondaryFieldId", "sortStrategy", "searchCriteria", "fields", "cards", "choiceOptions", "values")
        val id = j.str("id"); val name = j.str("name")
        val c = CollectionEntity(id, name, Rules.nameKey(name), j.bool("archived"), j.nullStr("sortFieldId"),
            j.bool("descending"), j.nullStr("secondaryFieldId"), j.long("creationOrder"), j.str("sortStrategy"), j.nullStr("searchCriteria"), hidden = j.bool("hidden"))
        val fields = j.objects("fields").map { f ->
            f.requireKeys("id", "name", "type", "position", "sortable", "primary", "archived")
            val n = f.str("name")
            FieldEntity(f.str("id"), id, n, Rules.nameKey(n), f.str("type"), f.int("position"), f.bool("sortable"), f.bool("primary"), f.bool("archived"))
        }
        val cards = j.objects("cards").map { k ->
            k.requireKeys("id", "addedAt")
            CardEntity(k.str("id"), id, k.nullStr("addedAt")?.let(AddedTimestamp::decode))
        }
        val options = j.objects("choiceOptions").map { o ->
            o.requireKeys("id", "fieldId", "label", "position")
            val n = o.str("label"); ChoiceOptionEntity(o.str("id"), o.str("fieldId"), n, Rules.nameKey(n), o.int("position"))
        }
        val values = j.objects("values").map { v ->
            v.requireKeys("cardId", "fieldId", "text", "number", "choiceOptionId", "dateEntries")
            FieldValueEntity(v.str("cardId"), v.str("fieldId"), id,
                v.nullStr("text"), v.nullStr("number"), v.nullStr("choiceOptionId"),
                v.optional("dateEntries")?.let { raw ->
                    val entries = raw as? JSONArray ?: error("Invalid date entries")
                    DateEntryMetadataCodec.encode(List(entries.length()) { index ->
                        val e = entries.getJSONObject(index)
                        e.requireKeys("id", "reminder")
                        val reminder = e.optional("reminder")?.let { item ->
                            val r = item as? JSONObject ?: error("Invalid reminder")
                            r.requireKeys("pattern", "repeat", "offsetSeconds", "enabled", "onceAt")
                            DateReminder(PartialDate.decode(r.str("pattern")), r.bool("repeat"), r.long("offsetSeconds"),
                                r.bool("enabled"), r.nullStr("onceAt")?.let { value -> LocalDateTime.parse(value).also { require(it.toString() == value) } })
                        }
                        DateEntryMetadata(e.str("id"), reminder)
                    })
                })
        }
        return CollectionSnapshot(c, fields, cards, values, options)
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
    /** Versioned records are exact: do not silently discard unknown content. */
    private fun JSONObject.requireKeys(vararg expected: String) {
        require(length() == expected.size && expected.all(::has)) { "Unexpected or missing profile property" }
    }
}

class UnsupportedProfileVersion : IllegalArgumentException("Unsupported profile version")
