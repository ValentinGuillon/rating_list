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
        repo.createCard(collection, "Épisode", values)
        repo.setFieldArchived(collection, s.fields.single { it.type == "LONG_TEXT" }.id, true)
        repo.updateSorting(collection, s.fields.single { it.type == "STATUS" }.id, true, ItemStatus.ONGOING)
        val archived = repo.createCollection("Archives", listOf(primary))
        repo.createCard(archived, "Ancien")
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

    @Test fun versionOneBackupStillImportsWithUnifiedDates() = runBlocking {
        val id = repo.createCollection("Legacy", listOf(primary, FieldDraft("Release", FieldType.YEAR)))
        val field = repo.snapshot(id)!!.fields.single { !it.isPrimary }
        repo.createCard(id, "Film", mapOf(field.id to FieldValue.Year(2020)))
        val legacy = repo.exportProfile(preferences)
        val json = org.json.JSONObject(ProfileBackupCodec.encode(legacy).toString(Charsets.UTF_8))
        json.put("version", 1)
        val collection = json.getJSONArray("collections").getJSONObject(0)
        val fields = collection.getJSONArray("fields")
        for (i in 0 until fields.length()) if (fields.getJSONObject(i).getString("id") == field.id) fields.getJSONObject(i).put("type", "YEAR")
        collection.getJSONArray("values").getJSONObject(0).put("text", org.json.JSONObject.NULL).put("firstYear", 2020)
        val imported = ProfileBackupCodec.decode(json.toString().toByteArray())
        assertEquals("DATE", imported.collections.single().fields.single { it.id == field.id }.type)
        assertEquals("2020", imported.collections.single().values.single().textValue)
        repo.replaceProfile(imported)
        assertEquals("DATE", repo.snapshot(id)!!.fields.single { it.id == field.id }.type)
        Unit
    }

    @Test fun versionTwoBackupConvertsLegacyPeriod() = runBlocking {
        val id = repo.createCollection("Legacy periods", listOf(primary, FieldDraft("Release", FieldType.YEAR_PERIOD)))
        val field = repo.snapshot(id)!!.fields.single { !it.isPrimary }
        repo.createCard(id, "Film", mapOf(field.id to FieldValue.YearPeriod(2001, 2004)))
        val json = org.json.JSONObject(ProfileBackupCodec.encode(repo.exportProfile(preferences)).toString(Charsets.UTF_8))
        json.put("version", 2)
        val collection = json.getJSONArray("collections").getJSONObject(0)
        val fields = collection.getJSONArray("fields")
        for (i in 0 until fields.length()) if (fields.getJSONObject(i).getString("id") == field.id) fields.getJSONObject(i).put("type", "YEAR_PERIOD")
        collection.getJSONArray("values").getJSONObject(0).put("text", org.json.JSONObject.NULL).put("firstYear", 2001).put("latestYear", 2004)
        val decoded = ProfileBackupCodec.decode(json.toString().toByteArray())
        repo.replaceProfile(decoded)
        val saved = repo.snapshot(id)!!
        assertEquals("PERIOD", saved.fields.single { it.id == field.id }.type)
        assertEquals("2001:2004", saved.values.single().textValue)
        assertNull(saved.values.single().firstYear)
        assertNull(saved.values.single().latestYear)
        Unit
    }

    @Test fun versionThreeBackupMergesPluralTypes() = runBlocking {
        val id = repo.createCollection("Legacy plural", listOf(primary, FieldDraft("Releases", FieldType.DATES), FieldDraft("Runs", FieldType.PERIODS)))
        val before = repo.snapshot(id)!!
        val dates = before.fields.single { it.type == "DATES" }
        val periods = before.fields.single { it.type == "PERIODS" }
        repo.createCard(id, "Show", mapOf(dates.id to FieldValue.Dates(PartialDate.decodeList("2001,2024-04")),
            periods.id to FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))))
        repo.setFieldArchived(id, periods.id, true)
        val original = repo.exportProfile(preferences)
        val json = org.json.JSONObject(ProfileBackupCodec.encode(original).toString(Charsets.UTF_8))
        json.put("version", 3)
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
        repo.createCard(id, "Keep me")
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
        repo.createCard(id, "Old card", mapOf(o.fieldId to FieldValue.Rating(o.id)))
        repo.replaceProfile(ProfileBackup(AppPreferences(), emptyList()))
        assertTrue(repo.collections.first().isEmpty())
        assertNull(repo.snapshot(id))
        Unit
    }
    @Test fun versionFiveRoundTripPreservesDuplicateNamesAndVersionFourStillReads() = runBlocking {
        val id = repo.createCollection("Same", listOf(primary, FieldDraft("Review", FieldType.TEXT), FieldDraft("Other", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.fields.filterNot { it.isPrimary }
        repo.createCard(id, "Title", mapOf(fields[0].id to FieldValue.Text("First"), fields[1].id to FieldValue.Text("Second")))
        val originalUnique = repo.exportProfile(preferences)
        val v4 = org.json.JSONObject(ProfileBackupCodec.encode(originalUnique).toString(Charsets.UTF_8)).put("version", 4)
        assertEquals(originalUnique, ProfileBackupCodec.decode(v4.toString().toByteArray()))
        val snapshot = repo.snapshot(id)!!
        val draft = snapshot.templateEditRules().initial(snapshot.collection.name, null)
        repo.updateTemplate(snapshot, draft.replace(draft.fields.last().copy(name = "Review")))
        repo.createCard(id, "title")
        val archived = repo.createCollection("same", listOf(primary))
        repo.setCollectionArchived(archived, true)
        val before = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(before)
        assertEquals(5, org.json.JSONObject(encoded.toString(Charsets.UTF_8)).getInt("version"))
        val decoded = ProfileBackupCodec.decode(encoded)
        assertEquals(before, decoded)
        repo.replaceProfile(decoded)
        assertEquals(before.collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) },
            repo.exportProfile(preferences).collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) })
    }
}
