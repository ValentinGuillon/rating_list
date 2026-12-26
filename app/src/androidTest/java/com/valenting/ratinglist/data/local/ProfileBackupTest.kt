package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.backup.UnsupportedProfileVersion
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.math.BigDecimal

@RunWith(AndroidJUnit4::class)
class ProfileBackupTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private val preferences = AppPreferences(AppLanguage.FRENCH, true)
    private val primary = FieldDraft("Titre", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db)
    }
    @After fun close() { db.close() }

    @Test fun roundTripRestoresAllContentAndSettingsMetadata() = runBlocking {
        val collection = repo.createCollection("Cinéma", listOf(primary) + FieldType.selectable.map { FieldDraft(it.name, it) }, secondaryFieldIndex = FieldType.selectable.size)
        val s = repo.snapshot(collection)!!
        val options = s.ratingOptions
        val values = s.fields.filterNot { it.isPrimary }.associate { f -> f.id to when (FieldType.valueOf(f.type)) {
            FieldType.TEXT -> FieldValue.Text("L’été")
            FieldType.LONG_TEXT -> FieldValue.Text("A\nB \"quoted\"")
            FieldType.NUMBER -> FieldValue.Number(BigDecimal("1234567890.0000000000000001"))
            FieldType.YEAR -> FieldValue.Year(2020)
            FieldType.MONTH_YEAR -> FieldValue.MonthYear(2024, 4)
            FieldType.YEARS -> FieldValue.Years(listOf(1998, 2012, 2024))
            FieldType.DATE -> FieldValue.Dates(listOf(PartialDate(1998), PartialDate(2024, 2, 29)))
            FieldType.DATES -> FieldValue.Dates(listOf(PartialDate(1998), PartialDate(2012, 4), PartialDate(2024, 2, 29)))
            FieldType.YEAR_PERIOD -> FieldValue.YearPeriod(2001, 2025)
            FieldType.PERIOD -> FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))
            FieldType.PERIODS -> FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))
            FieldType.RATING -> FieldValue.Rating(options.first().id)
            FieldType.STATUS -> FieldValue.Status(ItemStatus.ONGOING)
        } }
        repo.createNamedCard(collection, "Épisode", values)
        repo.setFieldArchived(collection, s.fields.single { it.type == "LONG_TEXT" }.id, true)
        repo.updateSorting(collection, s.fields.single { it.type == "STATUS" }.id, true, ItemStatus.ONGOING)
        val archived = repo.createCollection("Archives", listOf(primary))
        repo.createNamedCard(archived, "Ancien")
        repo.setCollectionArchived(archived, true)
        val original = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(original)
        val decoded = ProfileBackupCodec.read(ByteArrayInputStream(encoded))
        assertEquals(original, decoded)
        assertEquals(2, decoded.cardCount)
        assertEquals(1, decoded.archivedCount)
        repo.createCollection("Temporary", listOf(primary))
        repo.replaceProfile(decoded)
        val restored = repo.exportProfile(preferences)
        assertEquals(original.collections.map { it.collection }, restored.collections.map { it.collection })
        original.collections.zip(restored.collections).forEach { (a, b) ->
            assertEquals(a.fields, b.fields); assertEquals(a.cards, b.cards)
            assertEquals(a.values.toSet(), b.values.toSet()); assertEquals(a.ratingOptions, b.ratingOptions)
        }
        assertEquals(listOf("Cinéma", "Archives"), repo.collections.first().map { it.name })
        Unit
    }

    private fun legacyJson(profile: ProfileBackup, version: Int): org.json.JSONObject {
        val json = org.json.JSONObject(ProfileBackupCodec.encode(profile).toString(Charsets.UTF_8)).put("version", version)
        val collections = json.getJSONArray("collections")
        profile.collections.forEachIndexed { index, snapshot ->
            val collection = collections.getJSONObject(index)
            val cards = collection.getJSONArray("cards")
            for (i in 0 until cards.length()) {
                val card = cards.getJSONObject(i)
                card.put("name", snapshot.primaryRaw(card.getString("id")))
            }
            val primary = snapshot.primaryField().id
            val values = collection.getJSONArray("values")
            val legacyValues = org.json.JSONArray()
            for (i in 0 until values.length()) if (values.getJSONObject(i).getString("fieldId") != primary)
                legacyValues.put(values.getJSONObject(i))
            collection.put("values", legacyValues)
        }
        return json
    }

    @Test fun versionOneBackupStillImportsWithUnifiedDates() = runBlocking {
        val id = repo.createCollection("Legacy", listOf(primary, FieldDraft("Release", FieldType.YEAR)))
        val field = repo.snapshot(id)!!.fields.single { !it.isPrimary }
        repo.createNamedCard(id, "Film", mapOf(field.id to FieldValue.Year(2020)))
        val legacy = repo.exportProfile(preferences)
        val json = legacyJson(legacy, 1)
        val collection = json.getJSONArray("collections").getJSONObject(0)
        val fields = collection.getJSONArray("fields")
        for (i in 0 until fields.length()) if (fields.getJSONObject(i).getString("id") == field.id) fields.getJSONObject(i).put("type", "YEAR")
        collection.getJSONArray("values").getJSONObject(0).put("text", org.json.JSONObject.NULL).put("firstYear", 2020)
        val imported = ProfileBackupCodec.decode(json.toString().toByteArray())
        assertEquals("DATE", imported.collections.single().fields.single { it.id == field.id }.type)
        assertEquals("2020", imported.collections.single().values.single { it.fieldId == field.id }.textValue)
        repo.replaceProfile(imported)
        assertEquals("DATE", repo.snapshot(id)!!.fields.single { it.id == field.id }.type)
        Unit
    }

    @Test fun versionTwoBackupConvertsLegacyPeriod() = runBlocking {
        val id = repo.createCollection("Legacy periods", listOf(primary, FieldDraft("Release", FieldType.YEAR_PERIOD)))
        val field = repo.snapshot(id)!!.fields.single { !it.isPrimary }
        repo.createNamedCard(id, "Film", mapOf(field.id to FieldValue.YearPeriod(2001, 2004)))
        val json = legacyJson(repo.exportProfile(preferences), 2)
        val collection = json.getJSONArray("collections").getJSONObject(0)
        val fields = collection.getJSONArray("fields")
        for (i in 0 until fields.length()) if (fields.getJSONObject(i).getString("id") == field.id) fields.getJSONObject(i).put("type", "YEAR_PERIOD")
        collection.getJSONArray("values").getJSONObject(0).put("text", org.json.JSONObject.NULL).put("firstYear", 2001).put("latestYear", 2004)
        val decoded = ProfileBackupCodec.decode(json.toString().toByteArray())
        repo.replaceProfile(decoded)
        val saved = repo.snapshot(id)!!
        assertEquals("PERIOD", saved.fields.single { it.id == field.id }.type)
        assertEquals("2001:2004", saved.values.single { it.fieldId == field.id }.textValue)
        assertNull(saved.values.single { it.fieldId == field.id }.firstYear)
        assertNull(saved.values.single { it.fieldId == field.id }.latestYear)
        Unit
    }

    @Test fun versionThreeBackupMergesPluralTypes() = runBlocking {
        val id = repo.createCollection("Legacy plural", listOf(primary, FieldDraft("Releases", FieldType.DATES), FieldDraft("Runs", FieldType.PERIODS)))
        val before = repo.snapshot(id)!!
        val dates = before.fields.single { it.type == "DATES" }
        val periods = before.fields.single { it.type == "PERIODS" }
        repo.createNamedCard(id, "Show", mapOf(dates.id to FieldValue.Dates(PartialDate.decodeList("2001,2024-04")),
            periods.id to FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))))
        repo.setFieldArchived(id, periods.id, true)
        val original = repo.exportProfile(preferences)
        val json = legacyJson(original, 3)
        val fields = json.getJSONArray("collections").getJSONObject(0).getJSONArray("fields")
        for (i in 0 until fields.length()) {
            val f = fields.getJSONObject(i)
            if (f.getString("id") == dates.id) f.put("type", "DATES")
            if (f.getString("id") == periods.id) f.put("type", "PERIODS")
        }
        val decoded = ProfileBackupCodec.decode(json.toString().toByteArray())
        repo.replaceProfile(decoded)
        val saved = repo.snapshot(id)!!
        assertEquals("DATE", saved.fields.single { it.id == dates.id }.type)
        assertEquals("PERIOD", saved.fields.single { it.id == periods.id }.type)
        assertTrue(saved.fields.single { it.id == periods.id }.archived)
        assertEquals(original.collections.single().values.toSet(), saved.values.toSet())
        Unit
    }

    @Test fun corruptUnsupportedOrInvalidProfilesNeverReplaceExistingData() = runBlocking {
        val id = repo.createCollection("Keep", listOf(primary))
        repo.createNamedCard(id, "Keep me")
        val original = repo.exportProfile(preferences)
        val good = ProfileBackupCodec.encode(original).toString(Charsets.UTF_8)
        assertTrue(runCatching { ProfileBackupCodec.decode("{bad".toByteArray()) }.isFailure)
        assertTrue(runCatching { ProfileBackupCodec.decode((good + " {} ").toByteArray()) }.isFailure)
        val future = good.replace(Regex("\"version\"\\s*:\\s*${ProfileBackupCodec.VERSION}"), "\"version\": 99")
        assertTrue(runCatching { ProfileBackupCodec.decode(future.toByteArray()) }.exceptionOrNull() is UnsupportedProfileVersion)
        val invalid = original.copy(collections = original.collections + original.collections)
        assertTrue(runCatching { repo.replaceProfile(invalid) }.isFailure)
        assertEquals(original, repo.exportProfile(preferences))
        Unit
    }

    @Test fun validEmptyProfileCanReplaceAfterExplicitRepositoryCall() = runBlocking {
        val id = repo.createCollection("Old", listOf(primary, FieldDraft("Rating", FieldType.RATING)))
        val s = repo.snapshot(id)!!
        val o = s.ratingOptions.first()
        repo.createNamedCard(id, "Old card", mapOf(o.fieldId to FieldValue.Rating(o.id)))
        repo.replaceProfile(ProfileBackup(AppPreferences(), emptyList()))
        assertTrue(repo.collections.first().isEmpty())
        assertNull(repo.snapshot(id))
        Unit
    }
    @Test fun versionSixRoundTripPreservesDuplicateNamesAndVersionsFourAndFiveStillRead() = runBlocking {
        val id = repo.createCollection("Same", listOf(primary, FieldDraft("Review", FieldType.TEXT), FieldDraft("Other", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.fields.filterNot { it.isPrimary }
        repo.createNamedCard(id, "Title", mapOf(fields[0].id to FieldValue.Text("First"), fields[1].id to FieldValue.Text("Second")))
        val originalUnique = repo.exportProfile(preferences)
        val v4 = legacyJson(originalUnique, 4)
        assertEquals(originalUnique, ProfileBackupCodec.decode(v4.toString().toByteArray()))
        val snapshot = repo.snapshot(id)!!
        val draft = snapshot.templateEditRules().initial(snapshot.collection.name, null)
        repo.updateTemplate(snapshot, draft.replace(draft.fields.last().copy(name = "Review")))
        repo.createNamedCard(id, "title")
        val archived = repo.createCollection("same", listOf(primary))
        repo.setCollectionArchived(archived, true)
        val before = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(before)
        assertEquals(6, org.json.JSONObject(encoded.toString(Charsets.UTF_8)).getInt("version"))
        assertEquals(before, ProfileBackupCodec.decode(legacyJson(before, 5).toString().toByteArray()))
        val decoded = ProfileBackupCodec.decode(encoded)
        assertEquals(before, decoded)
        repo.replaceProfile(decoded)
        assertEquals(before.collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) },
            repo.exportProfile(preferences).collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) })
    }

    @Test fun versionSixRoundTripsEveryTypedPrimaryIncludingEmptyPrimaryAndDuplicateCards() = runBlocking {
        for (type in FieldType.selectable) {
            val id = repo.createCollection(type.name, listOf(FieldDraft("Primary", type, isPrimary = true), FieldDraft("Other", FieldType.TEXT)))
            val snapshot = repo.snapshot(id)!!
            val field = snapshot.primaryField()
            val raw = when (type) {
                FieldType.TEXT -> "Été"
                FieldType.LONG_TEXT -> "First\nSecond"
                FieldType.NUMBER -> "1234567890.000000001"
                FieldType.DATE -> "2024-02-29"
                FieldType.PERIOD -> "2024-02-29:2025-03"
                FieldType.RATING -> snapshot.ratingOptions.first().id
                FieldType.STATUS -> "COMPLETED"
                else -> error("Unexpected type")
            }
            val value = CardValueDraft.parse(type, raw)
            repo.createCard(id, mapOf(field.id to value))
            repo.createCard(id, mapOf(field.id to value))
            repo.createCard(id, mapOf(snapshot.activeFields().last().id to FieldValue.Text("Missing primary")))
            if (type == FieldType.RATING) repo.setCollectionArchived(id, true)
        }
        val profile = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(profile)
        val json = org.json.JSONObject(encoded.toString(Charsets.UTF_8))
        val collections = json.getJSONArray("collections")
        for (i in 0 until collections.length()) {
            val cards = collections.getJSONObject(i).getJSONArray("cards")
            for (j in 0 until cards.length()) assertFalse(cards.getJSONObject(j).has("name"))
        }
        val decoded = ProfileBackupCodec.decode(encoded)
        assertEquals(profile, decoded)
        repo.replaceProfile(decoded)
        assertEquals(profile, repo.exportProfile(preferences))
        Unit
    }

    @Test fun legacyPrimaryReorderingAndInvalidOldOrNewPayloadsAreHandledBeforeReplacement() = runBlocking {
        val id = repo.createCollection("Legacy", listOf(primary, FieldDraft("Notes", FieldType.LONG_TEXT)))
        val before = repo.snapshot(id)!!
        val primaryId = before.primaryField().id
        val cardId = repo.createCard(id, mapOf(primaryId to FieldValue.Text("Été")))
        repo.setCollectionArchived(id, true)
        val profile = repo.exportProfile(preferences)
        val legacy = legacyJson(profile, 5)
        val oldCollection = legacy.getJSONArray("collections").getJSONObject(0)
        val fields = oldCollection.getJSONArray("fields")
        fields.getJSONObject(0).put("position", 1)
        fields.getJSONObject(1).put("position", 0)
        val decoded = ProfileBackupCodec.decode(legacy.toString().toByteArray())
        val restored = decoded.collections.single()
        assertEquals(primaryId, restored.fields.first().id)
        assertEquals("Été", restored.primaryRaw(cardId))
        assertTrue(restored.collection.archived)
        // Contradictory old primary payload must be rejected, never overwrite the title.
        oldCollection.getJSONArray("values").put(org.json.JSONObject().put("cardId", cardId).put("fieldId", primaryId)
            .put("text", "Conflict").put("number", org.json.JSONObject.NULL).put("firstYear", org.json.JSONObject.NULL)
            .put("latestYear", org.json.JSONObject.NULL).put("ratingOptionId", org.json.JSONObject.NULL).put("status", org.json.JSONObject.NULL))
        assertTrue(runCatching { ProfileBackupCodec.decode(legacy.toString().toByteArray()) }.isFailure)
        val newJson = org.json.JSONObject(ProfileBackupCodec.encode(profile).toString(Charsets.UTF_8))
        newJson.getJSONArray("collections").getJSONObject(0).getJSONArray("cards").getJSONObject(0).put("name", "Obsolete")
        assertTrue(runCatching { ProfileBackupCodec.decode(newJson.toString().toByteArray()) }.isFailure)
        assertEquals(profile, repo.exportProfile(preferences))
        Unit
    }


    @Test fun manualTestProfileImportsAndCoversEveryCurrentPrimaryType() = runBlocking {
        // This is the exact JSON provided for manual testing, not production seed data.
        val profile = InstrumentationRegistry.getInstrumentation().context.assets
            .open("rating-list-test-profile.json").use(ProfileBackupCodec::read)
        assertEquals(9, profile.collections.size)
        assertEquals(51, profile.cardCount)
        assertEquals(1, profile.archivedCount)
        assertEquals(3, profile.collections.count { it.collection.name == "Test lab" })
        val lab = profile.collections.single { it.collection.creationOrder == 1L }
        assertEquals(FieldType.selectable.associateWith { 2 }, lab.activeFields().groupingBy { FieldType.valueOf(it.type) }.eachCount())
        assertEquals(3, lab.fields.count { it.archived })
        assertEquals(2, lab.activeFields().count { it.name == "Title" })
        val archivedFieldIds = lab.fields.filter { it.archived }.map { it.id }.toSet()
        assertTrue(lab.cards.any { card ->
            val rows = lab.values.filter { it.cardId == card.id }
            rows.isNotEmpty() && rows.all { it.fieldId in archivedFieldIds }
        })
        assertEquals(0, lab.values.count { v -> v.fieldId == lab.fields.single { it.name == "Spare rating" }.id })
        assertEquals(FieldType.selectable.toSet(), profile.collections.filter { !it.collection.archived && it.cards.isNotEmpty() }
            .map { FieldType.valueOf(it.primaryField().type) }.toSet())
        repo.createCollection("Will be replaced", listOf(primary))
        repo.replaceProfile(profile)
        val restored = repo.exportProfile(profile.preferences)
        assertEquals(profile, restored)
        assertEquals(restored, ProfileBackupCodec.decode(ProfileBackupCodec.encode(restored)))
        restored.collections.filter { it.cards.isNotEmpty() }.forEach { snapshot ->
            val primaryField = snapshot.primaryField()
            val filled = snapshot.sortValueCount(primaryField)
            assertTrue(filled in 1 until snapshot.cards.size)
            assertTrue(snapshot.cards.all { card -> snapshot.values.any { it.cardId == card.id } })
            val primaryType = FieldType.valueOf(primaryField.type)
            assertTrue(snapshot.cards.any { card ->
                snapshot.primaryDuplicateCount(card.id, CardValueDraft.parse(primaryType, snapshot.primaryRaw(card.id))) > 0
            })
            for (descending in listOf(false, true)) {
                val ordered = snapshot.browseCards("", primaryField, descending, null)
                assertEquals(snapshot.cards.size, ordered.size)
                assertTrue(ordered.take(filled).all { snapshot.primaryRaw(it.id).isNotBlank() })
                assertTrue(ordered.drop(filled).all { snapshot.primaryRaw(it.id).isBlank() })
            }
        }
        Unit
    }

}
