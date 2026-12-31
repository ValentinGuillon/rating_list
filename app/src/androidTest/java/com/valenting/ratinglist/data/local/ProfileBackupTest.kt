package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.images.AndroidImageStorage
import java.io.File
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
    private lateinit var imageRoot: File
    private lateinit var images: ImageBlobStore
    private val preferences = AppPreferences(AppLanguage.FRENCH, true, use24HourClock = false)
    private val primary = FieldDraft("Titre", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        imageRoot = File(context.cacheDir, "image-backup-test-${CollectionRules.newId()}")
        images = ImageBlobStore(File(imageRoot, "originals"), File(imageRoot, "drafts"), AndroidImageStorage::validate)
        repo = CollectionRepository(db, images)
    }
    @After fun close() { db.close(); imageRoot.deleteRecursively() }

    @Test fun roundTripRestoresAllContentAndSettingsMetadata() = runBlocking<Unit> {
        val collection = repo.createCollection("Cinéma", listOf(primary) + FieldType.selectable.map { FieldDraft(it.name, it) }, secondaryFieldIndex = FieldType.selectable.size)
        val s = repo.snapshot(collection)!!
        val options = s.choiceOptions
        val draft = CollectionRules.newId()
        val image = stageSyntheticImage(images, draft)
        val values = s.fields.filterNot { it.isPrimary }.associate { f -> f.id to when (FieldType.valueOf(f.type)) {
            FieldType.TEXT -> FieldValue.Text("L’été")
            FieldType.LONG_TEXT -> FieldValue.Text("A\nB \"quoted\"")
            FieldType.NUMBER -> FieldValue.Numbers(BigDecimal("1234567890.0000000000000001"))
            FieldType.DATE -> FieldValue.Dates(listOf(PartialDate(1998), PartialDate(2024, 2, 29), PartialDate(month = 2, day = 29), PartialDate(hour = 0, minute = 0), PartialDate(second = 0), PartialDate(0, 2, 29), PartialDate("100000000000000000000".toBigInteger())))
            FieldType.PERIOD -> FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))
            FieldType.DURATION -> FieldValue.Durations(StandaloneDuration.decodeList("::::135:,:::::0,::::135:"))
            FieldType.CHOICE -> FieldValue.Choice(options.first().id)
            FieldType.TAGS -> FieldValue.Tags(listOf("Drama", "Café, Paris"))
            FieldType.IMAGES -> FieldValue.Images(listOf(image))
        } }
        repo.createCard(collection, values + (s.primaryField().id to FieldValue.Text("Épisode")), draft)
        images.discard(draft)
        repo.setFieldArchived(collection, s.fields.single { it.type == "LONG_TEXT" }.id, true)
        repo.updateAdvancedSorting(collection, options.first().fieldId, true, "DEFAULT", SearchCodec.encode(mapOf(options.first().fieldId to SearchCriterion.Choices(setOf(options.first().id)))))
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
        repo.replaceProfileWithTestBackup(decoded)
        val restored = repo.exportProfile(preferences)
        assertEquals(original.collections.map { it.collection }, restored.collections.map { it.collection })
        original.collections.zip(restored.collections).forEach { (a, b) ->
            assertEquals(a.fields, b.fields); assertEquals(a.cards, b.cards)
            assertEquals(a.values.toSet(), b.values.toSet()); assertEquals(a.choiceOptions, b.choiceOptions)
        }
        assertEquals(listOf("Cinéma", "Archives"), repo.collections.first().map { it.name })
    }

    @Test fun initialPublicFormatRejectsOtherFormatsAndVersionsWithoutChangingData() = runBlocking<Unit> {
        val id = repo.createCollection("Keep", listOf(primary))
        repo.createNamedCard(id, "Keep me")
        val original = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(original).toString(Charsets.UTF_8)
        val current = org.json.JSONObject(encoded)
        assertEquals("rating-list-portable-profile", current.getString("format"))
        assertEquals(1, current.getInt("version"))
        for (version in listOf(0, 2, 19, 99)) {
            val json = org.json.JSONObject(encoded).put("version", version)
            assertTrue(runCatching { ProfileBackupCodec.decode(json.toString().toByteArray()) }.exceptionOrNull() is UnsupportedProfileVersion)
        }
        val development = org.json.JSONObject(encoded).put("format", "rating-list-profile").put("version", 1)
        assertTrue(runCatching { ProfileBackupCodec.decode(development.toString().toByteArray()) }.isFailure)
        assertSameProfileContent(original, repo.exportProfile(preferences))
    }

    @Test fun corruptUnsupportedOrInvalidProfilesNeverReplaceExistingData() = runBlocking<Unit> {
        val id = repo.createCollection("Keep", listOf(primary))
        repo.createNamedCard(id, "Keep me")
        val original = repo.exportProfile(preferences)
        val good = ProfileBackupCodec.encode(original).toString(Charsets.UTF_8)
        assertTrue(runCatching { ProfileBackupCodec.decode("{bad".toByteArray()) }.isFailure)
        assertTrue(runCatching { ProfileBackupCodec.decode((good + " {} ").toByteArray()) }.isFailure)
        val future = good.replace(Regex("\"version\"\\s*:\\s*${ProfileBackupCodec.VERSION}"), "\"version\": 99")
        assertTrue(runCatching { ProfileBackupCodec.decode(future.toByteArray()) }.exceptionOrNull() is UnsupportedProfileVersion)
        val invalidClock = org.json.JSONObject(good).apply {
            getJSONObject("preferences").put("use24HourClock", "false")
        }
        assertTrue(runCatching { ProfileBackupCodec.decode(invalidClock.toString().toByteArray()) }.isFailure)
        val invalid = original.copy(collections = original.collections + original.collections)
        assertTrue(runCatching { repo.replaceProfile(invalid) }.exceptionOrNull() is IllegalArgumentException)
        assertSameProfileContent(original, repo.exportProfile(preferences))
    }

    @Test fun validEmptyProfileCanReplaceAfterProtectedRepositoryCall() = runBlocking<Unit> {
        val id = repo.createCollection("Old", listOf(primary, FieldDraft("Rating", FieldType.CHOICE)))
        val s = repo.snapshot(id)!!
        val o = s.choiceOptions.first()
        repo.createNamedCard(id, "Old card", mapOf(o.fieldId to FieldValue.Choice(o.id)))
        repo.replaceProfileWithTestBackup(ProfileBackup(AppPreferences(), emptyList()))
        assertTrue(repo.collections.first().isEmpty())
        assertNull(repo.snapshot(id))
    }
    @Test fun currentRoundTripPreservesDuplicateNames() = runBlocking {
        val id = repo.createCollection("Same", listOf(primary, FieldDraft("Review", FieldType.TEXT), FieldDraft("Other", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.fields.filterNot { it.isPrimary }
        repo.createNamedCard(id, "Title", mapOf(fields[0].id to FieldValue.Text("First"), fields[1].id to FieldValue.Text("Second")))
        val snapshot = repo.snapshot(id)!!
        val draft = snapshot.templateEditRules().initial(snapshot.collection.name, null)
        repo.updateTemplate(snapshot, draft.replace(draft.fields.last().copy(name = "Review")))
        repo.createNamedCard(id, "title")
        val archived = repo.createCollection("same", listOf(primary))
        repo.setCollectionArchived(archived, true)
        val before = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(before)
        assertEquals(ProfileBackupCodec.VERSION, org.json.JSONObject(encoded.toString(Charsets.UTF_8)).getInt("version"))
        val decoded = ProfileBackupCodec.decode(encoded)
        assertEquals(before, decoded)
        repo.replaceProfileWithTestBackup(decoded)
        assertEquals(before.collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) },
            repo.exportProfile(preferences).collections.map { it.copy(values = it.values.sortedBy { v -> v.fieldId }) })
    }

    @Test fun currentFormatRoundTripsEveryTypedPrimaryIncludingEmptyPrimaryAndDuplicateCards() = runBlocking<Unit> {
        for (type in FieldType.selectable) {
            val id = repo.createCollection(type.name, listOf(FieldDraft("Primary", type, isPrimary = true), FieldDraft("Other", FieldType.TEXT)))
            val snapshot = repo.snapshot(id)!!
            val field = snapshot.primaryField()
            val draft = CollectionRules.newId()
            val raw = when (type) {
                FieldType.TEXT -> "Été"
                FieldType.LONG_TEXT -> "First\nSecond"
                FieldType.NUMBER -> "1234567890.000000001\n0\n-2.5\n0\n2/4\n-1/3"
                FieldType.DATE -> "2024-02-29,1999,2024-02-29"
                FieldType.PERIOD -> "2024-02-29:2025-03,1999:2000,2024-02-29:2025-03"
                FieldType.DURATION -> "::::135:,:::::0,::::135:"
                FieldType.CHOICE -> snapshot.choiceOptions.first().id
                FieldType.TAGS -> "Drama\nCafé, Paris"
                FieldType.IMAGES -> stageSyntheticImage(images, draft)
            }
            val value = CardValueDraft.parse(type, raw)
            repo.createCard(id, mapOf(field.id to value), draft)
            repo.createCard(id, mapOf(field.id to value), draft)
            images.discard(draft)
            repo.createCard(id, mapOf(snapshot.activeFields().last().id to FieldValue.Text("Missing primary")))
            if (type == FieldType.CHOICE) repo.setCollectionArchived(id, true)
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
        repo.replaceProfileWithTestBackup(decoded)
        assertSameProfileContent(profile, repo.exportProfile(preferences))
    }

    @Test fun malformedCurrentPayloadsAreRejectedBeforeReplacement() = runBlocking<Unit> {
        val id = repo.createCollection("Current", listOf(primary, FieldDraft("Choice", FieldType.CHOICE)))
        val before = repo.snapshot(id)!!
        repo.createCard(id, mapOf(before.primaryField().id to FieldValue.Text("Été"),
            before.choiceOptions.first().fieldId to FieldValue.Choice(before.choiceOptions.first().id)))
        val profile = repo.exportProfile(preferences)
        val encoded = ProfileBackupCodec.encode(profile).toString(Charsets.UTF_8)
        fun rejects(change: (org.json.JSONObject) -> Unit) {
            val json = org.json.JSONObject(encoded)
            change(json.getJSONArray("collections").getJSONObject(0))
            assertTrue(runCatching { ProfileBackupCodec.decode(json.toString().toByteArray()) }.isFailure)
        }
        rejects { it.getJSONArray("cards").getJSONObject(0).put("name", "Obsolete") }
        rejects { it.getJSONArray("fields").getJSONObject(0).put("position", 1) }
        rejects { it.getJSONArray("values").getJSONObject(0).put("status", "ONGOING") }
        rejects { it.getJSONArray("choiceOptions").getJSONObject(0).put("label", "-") }
        rejects { it.put("sortChoiceId", before.choiceOptions.first().id) }
        rejects { it.getJSONArray("values").getJSONObject(0).put("firstYear", org.json.JSONObject.NULL) }
        rejects { it.remove("searchCriteria") }
        val unknown = org.json.JSONObject(encoded).put("unknown", true)
        assertTrue(runCatching { ProfileBackupCodec.decode(unknown.toString().toByteArray()) }.isFailure)
        assertSameProfileContent(profile, repo.exportProfile(preferences))
    }

    @Test fun manualTestProfileImportsAndCoversEveryCurrentPrimaryType() = runBlocking<Unit> {
        // This is the exact JSON provided for manual testing, not production seed data.
        val profile = InstrumentationRegistry.getInstrumentation().context.assets
            .open("rating-list-test-profile.json").use(ProfileBackupCodec::read)
        assertEquals(12, profile.collections.size)
        assertEquals(115, profile.cardCount)
        assertEquals(1, profile.archivedCount)
        assertEquals(3, profile.collections.count { it.collection.name == "Test lab" })
        val lab = profile.collections.single { it.collection.creationOrder == 1L }
        assertEquals(FieldType.selectable.filterNot { it == FieldType.IMAGES }.associateWith { if (it == FieldType.CHOICE) 4 else 2 }, lab.activeFields().groupingBy { FieldType.valueOf(it.type) }.eachCount())
        assertEquals(3, lab.fields.count { it.archived })
        assertEquals(2, lab.activeFields().count { it.name == "Title" })
        val archivedFieldIds = lab.fields.filter { it.archived }.map { it.id }.toSet()
        assertTrue(lab.cards.any { card ->
            val rows = lab.values.filter { it.cardId == card.id }
            rows.isNotEmpty() && rows.all { it.fieldId in archivedFieldIds }
        })
        assertEquals(0, lab.values.count { v -> v.fieldId == lab.fields.single { it.name == "Spare rating" }.id })
        assertEquals(FieldType.selectable.filterNot { it == FieldType.IMAGES }.toSet(), profile.collections.filter { !it.collection.archived && it.cards.isNotEmpty() }
            .map { FieldType.valueOf(it.primaryField().type) }.toSet())
        repo.createCollection("Will be replaced", listOf(primary))
        repo.replaceProfileWithTestBackup(profile)
        val restored = repo.exportProfile(profile.preferences)
        assertSameProfileContent(profile, restored)
        assertEquals(restored, ProfileBackupCodec.decode(ProfileBackupCodec.encode(restored)))
        restored.collections.filter { it.cards.isNotEmpty() }.forEach { snapshot ->
            val primaryField = snapshot.primaryField()
            val filled = snapshot.browseWithInitialOptions(primaryField).filledIds.size
            assertTrue(filled in 1 until snapshot.cards.size)
            assertTrue(snapshot.cards.all { card -> snapshot.values.any { it.cardId == card.id } })
            val primaryType = FieldType.valueOf(primaryField.type)
            assertTrue(snapshot.cards.any { card ->
                snapshot.primaryDuplicateCount(card.id, CardValueDraft.parse(primaryType, snapshot.primaryRaw(card.id))) > 0
            })
            for (descending in listOf(false, true)) {
                val ordered = snapshot.browseWithInitialOptions(primaryField, descending, emptyMap()).cards
                assertEquals(snapshot.cards.size, ordered.size)
                assertTrue(ordered.take(filled).all { snapshot.primaryRaw(it.id).isNotBlank() })
                assertTrue(ordered.drop(filled).all { snapshot.primaryRaw(it.id).isBlank() })
            }
        }
        val advanced = restored.collections.single { it.collection.name == "Advanced search lab" }
        assertEquals(2, advanced.cards.count { it.addedAt == null })
        for (reverse in listOf(false, true)) {
            val added = advanced.advancedBrowse(ADDED_SORT, reverse, SortOptions.initial(FieldType.TEXT), emptyMap(),
                java.time.LocalDateTime.of(2026, 1, 1, 0, 0))
            assertEquals(12, added.randomCandidates.size)
            assertTrue(added.cards.take(12).all { it.addedAt != null })
            assertTrue(added.cards.takeLast(2).all { it.addedAt == null })
        }
        val periods = restored.collections.single { it.collection.name == "Period primary" }
        assertEquals(17, periods.cards.size)
        assertTrue(periods.values.any { it.textValue == "@1/2/1:@1/3" })
        assertTrue(periods.values.any { it.textValue == "2000:PRESENT" })
        val tags = restored.collections.single { it.collection.name == "Tags primary" }
        val selected = setOf("Com", "com")
        val field = tags.primaryField()
        for (requireAll in listOf(false, true)) {
            repo.updateAdvancedSorting(tags.collection.id, field.id, false, "DEFAULT", SearchCodec.encode(mapOf(field.id to SearchCriterion.Tags(selected, requireAll))))
            val filtered = repo.snapshot(tags.collection.id)!!
            assertEquals(mapOf(field.id to SearchCriterion.Tags(selected, requireAll)), filtered.savedSearch())
            assertEquals(if (requireAll) 1 else 3, filtered.browseWithInitialOptions().cards.size)
            val exported = repo.exportProfile(profile.preferences)
            assertEquals(exported, ProfileBackupCodec.decode(ProfileBackupCodec.encode(exported)))
        }
    }

    @Test fun addedTimestampsRoundTripAndRejectInvalidJson() = runBlocking<Unit> {
        val millis = AddedTimestamp.decode("2026-12-28T06:56:00.123Z")
        val timed = CollectionRepository(db) { millis }
        val id = timed.createCollection("Times", listOf(primary))
        val a = timed.createNamedCard(id, "A")
        val b = timed.createNamedCard(id, "B")
        val c = timed.createNamedCard(id, "C")
        timed.updateNamedCard(a, "Edited")
        val original = timed.exportProfile(preferences)
        val snapshot = original.collections.single()
        assertEquals(setOf(millis), snapshot.cards.map { it.addedAt }.toSet())
        val profile = original.copy(collections = listOf(snapshot.copy(cards = snapshot.cards.map { if (it.id == c) it.copy(addedAt = null) else it })))
        val bytes = ProfileBackupCodec.encode(profile)
        assertEquals(profile, ProfileBackupCodec.decode(bytes))
        timed.replaceProfileWithTestBackup(ProfileBackupCodec.decode(bytes))
        val restored = timed.snapshot(id)!!
        assertEquals(millis, restored.cards.single { it.id == a }.addedAt)
        assertEquals(millis, restored.cards.single { it.id == b }.addedAt)
        assertNull(restored.cards.single { it.id == c }.addedAt)
        for (invalid in listOf<Any>(123L, "bad", "2026-12-28T06:56:00.1234Z")) {
            val json = org.json.JSONObject(bytes.toString(Charsets.UTF_8))
            json.getJSONArray("collections").getJSONObject(0).getJSONArray("cards").getJSONObject(0).put("addedAt", invalid)
            assertTrue(runCatching { ProfileBackupCodec.decode(json.toString().toByteArray()) }.isFailure)
        }
        val missing = org.json.JSONObject(bytes.toString(Charsets.UTF_8))
        missing.getJSONArray("collections").getJSONObject(0).getJSONArray("cards").getJSONObject(0).remove("addedAt")
        assertTrue(runCatching { ProfileBackupCodec.decode(missing.toString().toByteArray()) }.isFailure)
        assertEquals(restored, timed.snapshot(id))
    }

    @Test fun relativeDateStrategiesPersistAndSurviveProfileRoundTrip() = runBlocking<Unit> {
        val collection = repo.createCollection("Dates", listOf(primary, FieldDraft("Release", FieldType.DATE)))
        val field = repo.snapshot(collection)!!.activeFields().single { it.type == FieldType.DATE.name }
        val past = repo.createNamedCard(collection, "Past", mapOf(field.id to FieldValue.Dates(PartialDate.decodeList("2020"))))
        val future = repo.createNamedCard(collection, "Future", mapOf(field.id to FieldValue.Dates(PartialDate.decodeList("2030,2031,2030"))))
        val clock = java.time.LocalDateTime.of(2026, 12, 28, 12, 0)
        for (entry in listOf(EntryOrder.FUTURE, EntryOrder.PAST)) {
            val strategy = SortOptions(entry)
            repo.updateAdvancedSorting(collection, field.id, true, strategy.encode())
            val saved = repo.exportProfile(preferences)
            val decoded = ProfileBackupCodec.decode(ProfileBackupCodec.encode(saved))
            assertEquals(saved, decoded)
            repo.replaceProfileWithTestBackup(decoded)
            val restored = repo.snapshot(collection)!!
            assertEquals(strategy, SortOptions.decode(FieldType.DATE, restored.collection.sortStrategy))
            assertEquals(listOf(if (entry == EntryOrder.FUTURE) future else past),
                restored.advancedBrowse(field.id, true, strategy, emptyMap(), clock).randomCandidates.map { it.id })
            assertEquals("2030,2031,2030", restored.values.single { it.cardId == future && it.fieldId == field.id }.textValue)
        }
    }

    @Test fun hiddenCollectionFlagSurvivesPortableRestoreAndRequiresBoolean() = runBlocking<Unit> {
        val normal = repo.createCollection("Normal", listOf(primary))
        val hidden = repo.createCollection("Hidden", listOf(primary), hidden = true)
        repo.createNamedCard(hidden, "Secret card")
        repo.setCollectionArchived(hidden, true)
        val original = repo.exportProfile(preferences)
        val bytes = ProfileBackupCodec.encode(original)
        val decoded = ProfileBackupCodec.decode(bytes)
        assertEquals(original, decoded)
        assertFalse(decoded.collections.single { it.collection.id == normal }.collection.hidden)
        assertTrue(decoded.collections.single { it.collection.id == hidden }.collection.hidden)
        assertTrue(decoded.collections.single { it.collection.id == hidden }.collection.archived)
        for (invalid in listOf(null, "true", 1)) {
            val json = org.json.JSONObject(bytes.toString(Charsets.UTF_8))
            val collection = json.getJSONArray("collections").getJSONObject(0)
            if (invalid == null) collection.remove("hidden") else collection.put("hidden", invalid)
            assertTrue(runCatching { ProfileBackupCodec.decode(json.toString().toByteArray()) }.isFailure)
        }
        repo.replaceProfileWithTestBackup(decoded)
        assertTrue(repo.snapshot(hidden)!!.collection.hidden)
        assertFalse(repo.snapshot(normal)!!.collection.hidden)
        assertTrue(repo.snapshot(hidden)!!.collection.archived)
        assertEquals("Secret card", repo.snapshot(hidden)!!.values.single().textValue)
    }

}
