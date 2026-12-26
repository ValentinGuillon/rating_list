package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal

@RunWith(AndroidJUnit4::class)
class CollectionRepositoryTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = FieldDraft("Name", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db)
    }
    @After fun close() { db.close() }

    @Test fun duplicateNamesKeepIndependentIdsValuesAndArchives() = runBlocking {
        val a = repo.createCollection(" Anime ", listOf(name, FieldDraft("Name", FieldType.TEXT), FieldDraft("Name", FieldType.TEXT)))
        val first = repo.snapshot(a)!!
        val optional = first.fields.filterNot { it.isPrimary }
        val card = repo.createCard(a, "Title", mapOf(optional[0].id to FieldValue.Text("One"), optional[1].id to FieldValue.Text("Two")))
        repo.setCollectionArchived(a, true)
        val b = repo.createCollection("anime", listOf(name))
        assertNotEquals(a, b)
        assertTrue(repo.snapshot(a)!!.collection.archived)
        repo.restoreArchivedCollection(a)
        val other = repo.createCard(a, " TITLE ")
        assertNotEquals(card, other)
        repo.createCard(b, "Title")
        assertEquals(listOf(2, 1), repo.collections.first().map { it.cardCount })
        val saved = repo.snapshot(a)!!
        assertEquals(3, saved.fields.size)
        assertEquals(mapOf(optional[0].id to "One", optional[1].id to "Two"), saved.values.associate { it.fieldId to it.textValue })
        repo.deleteCard(other)
        assertEquals(saved.values.toSet(), repo.snapshot(a)!!.values.toSet())
        repo.renameCollection(b, "ANIME")
        assertEquals(listOf(a, b), repo.collections.first().map { it.id })
    }

    @Test fun archiveRetainsValuesAndDeletionCascades() = runBlocking {
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.RATING), FieldDraft("Episodes", FieldType.NUMBER)))
        val snapshot = repo.snapshot(id)!!
        val primary = snapshot.fields.single { it.isPrimary }
        val rating = snapshot.fields.single { it.type == "RATING" }
        val number = snapshot.fields.single { it.type == "NUMBER" }
        val option = snapshot.ratingOptions.first()
        val card = repo.createCard(id, "Title", mapOf(rating.id to FieldValue.Rating(option.id), number.id to FieldValue.Number(BigDecimal("12.5"))))
        repo.updateCollectionSettings(id, rating.id, true, rating.id)
        repo.setFieldArchived(id, rating.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.collection.sortFieldId)
        assertNull(archived.collection.secondaryFieldId)
        assertEquals(2, archived.values.size)
        repo.updateCard(card, "New title", mapOf(number.id to FieldValue.Number(BigDecimal("13"))))
        repo.setFieldArchived(id, rating.id, false)
        assertEquals(option.id, repo.snapshot(id)!!.values.single { it.fieldId == rating.id }.ratingOptionId)
        repo.setFieldArchived(id, rating.id, true)
        repo.deleteCard(card)
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
        val card2 = repo.createCard(id, "Second", mapOf(number.id to FieldValue.Number(BigDecimal.ONE)))
        repo.setFieldArchived(id, rating.id, false)
        repo.updateCard(card2, "Second", mapOf(rating.id to FieldValue.Rating(option.id)))
        repo.deleteField(id, rating.id)
        assertEquals(1, repo.snapshot(id)!!.values.size)
        assertTrue(repo.snapshot(id)!!.ratingOptions.isEmpty())
        repo.deleteCollection(id)
        assertNull(repo.snapshot(id))
        assertNull(db.collectionDao().card(card2))
        assertTrue(db.collectionDao().values(id).isEmpty())
    }

    @Test fun invalidChangesRollback() = runBlocking {
        val id = repo.createCollection("Series", listOf(name, FieldDraft("Period", FieldType.YEAR_PERIOD)))
        val field = repo.snapshot(id)!!.fields.single { it.type == "YEAR_PERIOD" }
        try { repo.createCard(id, "Bad", mapOf(field.id to FieldValue.YearPeriod(2025, 2020))); fail("Invalid year period accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(id)!!.cards.isEmpty())
        val other = repo.createCollection("Films", listOf(name))
        try { repo.createCard(other, "Foreign", mapOf(field.id to FieldValue.YearPeriod(2020, 2025))); fail("Foreign field accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(other)!!.cards.isEmpty())
        try { repo.setFieldArchived(id, repo.snapshot(id)!!.fields.single { it.isPrimary }.id, true); fail("Primary archived") }
        catch (_: IllegalArgumentException) { }
        assertFalse(repo.snapshot(id)!!.fields.single { it.isPrimary }.archived)
    }

    @Test fun creationPersistsPreviewAndRestoresOriginalCollection() = runBlocking {
        val rating = FieldDraft("Rating", FieldType.RATING, ratingLabels = listOf("Great", "Good", "Poor"))
        val id = repo.createCollection("Anime", listOf(name, rating), secondaryFieldIndex = 1)
        val before = repo.snapshot(id)!!
        assertEquals(before.fields.last().id, before.collection.secondaryFieldId)
        assertEquals(before.fields.first().id, before.collection.sortFieldId)
        assertEquals(listOf("Great", "Good", "Poor"), before.ratingOptions.map { it.label })
        val cardId = repo.createCard(id, "Title", mapOf(before.fields.last().id to FieldValue.Rating(before.ratingOptions.first().id)))
        val saved = repo.snapshot(id)!!
        repo.setCollectionArchived(id, true)
        assertTrue(repo.snapshot(id)!!.collection.archived)
        repo.setCollectionArchived(id, false)
        assertEquals(saved, repo.snapshot(id))
        assertEquals(cardId, repo.snapshot(id)!!.cards.single().id)
        try {
            repo.createCollection("Invalid preview", listOf(name), secondaryFieldIndex = 0)
            fail("Primary field accepted as secondary")
        } catch (_: IllegalArgumentException) { }
        try {
            repo.createCollection("Invalid primary position", listOf(rating, name))
            fail("Primary field accepted outside first position")
        } catch (_: IllegalArgumentException) { }
        assertEquals(listOf(id), repo.collections.first().map { it.id })
    }

    @Test fun archivedDeletionIsScopedAndReleasesName() = runBlocking {
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.RATING)))
        val other = repo.createCollection("Films", listOf(name))
        val snapshot = repo.snapshot(id)!!
        val rating = snapshot.fields.single { it.type == "RATING" }
        val cardId = repo.createCard(id, "Title", mapOf(rating.id to FieldValue.Rating(snapshot.ratingOptions.first().id)))
        try {
            repo.deleteArchivedCollection(id)
            fail("Active collection deleted by archived-only action")
        } catch (_: IllegalArgumentException) { }
        assertNotNull(repo.snapshot(id))
        repo.setCollectionArchived(id, true)
        repo.deleteArchivedCollection(id)
        assertNull(repo.snapshot(id))
        assertNull(db.collectionDao().card(cardId))
        assertTrue(db.collectionDao().fields(id).isEmpty())
        assertTrue(db.collectionDao().values(id).isEmpty())
        assertTrue(db.collectionDao().options(id).isEmpty())
        assertNotNull(repo.snapshot(other))
        val recreated = repo.createCollection("anime", listOf(name))
        assertNotEquals(id, recreated)
    }

    @Test fun templateEditsKeepIdsAndValuesAcrossRenamesAndArchives() = runBlocking {
        val id = repo.createCollection("Edit test", listOf(name, FieldDraft("Episodes", FieldType.NUMBER),
            FieldDraft("Rating", FieldType.RATING, ratingLabels = listOf("A", "B", "C"))), secondaryFieldIndex = 2)
        val created = repo.snapshot(id)!!
        val primary = created.fields.first()
        val number = created.fields[1]
        val rating = created.fields[2]
        val option = created.ratingOptions.first()
        val cardId = repo.createCard(id, "Title", mapOf(number.id to FieldValue.Number(BigDecimal("12.5")), rating.id to FieldValue.Rating(option.id)))
        repo.updateCollectionSettings(id, rating.id, true, rating.id)
        val before = repo.snapshot(id)!!
        val rules = before.templateEditRules()
        val initial = rules.initial(before.collection.name, before.collection.secondaryFieldId)
        val changed = initial.copy(name = "Renamed", fields = initial.fields.map {
            when (it.id) { number.id -> it.copy(name = "Rating"); rating.id -> it.copy(name = "Episodes"); else -> it }
        }).move(rating.id, -1)
        repo.updateTemplate(before, changed)
        val after = repo.snapshot(id)!!
        assertEquals("Renamed", after.collection.name)
        assertEquals(listOf(primary.id, rating.id, number.id), after.fields.map { it.id })
        assertEquals(before.values.toSet(), after.values.toSet())
        assertEquals(rating.id, after.collection.secondaryFieldId)
        assertEquals(cardId, after.cards.single().id)
        val afterRules = after.templateEditRules()
        val archivedDraft = afterRules.remove(afterRules.initial(after.collection.name, after.collection.secondaryFieldId), rating.id, FieldRemoval.ARCHIVE)
        repo.updateTemplate(after, archivedDraft)
        val archived = repo.snapshot(id)!!
        assertTrue(archived.fields.single { it.id == rating.id }.archived)
        assertEquals(primary.id, archived.collection.sortFieldId)
        assertTrue(archived.collection.descending) // Reversed Rating becomes reversed Text.
        assertNull(archived.collection.secondaryFieldId)
        assertEquals(before.values.toSet(), archived.values.toSet())
        val restoreRules = archived.templateEditRules()
        val matchingDraft = restoreRules.initial(archived.collection.name, null).add().let {
            it.replace(it.fields.last().copy(name = " episodes ", type = FieldType.TEXT))
        }
        val restoredDraft = restoreRules.restoreInto(matchingDraft, matchingDraft.fields.last().id, rating.id)
        repo.updateTemplate(archived, restoredDraft)
        val restored = repo.snapshot(id)!!
        assertFalse(restored.fields.single { it.id == rating.id }.archived)
        assertEquals(FieldType.RATING.name, restored.fields.single { it.id == rating.id }.type)
        assertEquals(before.values.toSet(), restored.values.toSet())
        assertEquals(before.ratingOptions, restored.ratingOptions)
        val deleteRules = restored.templateEditRules()
        repo.updateTemplate(restored, deleteRules.remove(deleteRules.initial(restored.collection.name, null), rating.id, FieldRemoval.DELETE))
        val deleted = repo.snapshot(id)!!
        assertTrue(deleted.fields.none { it.id == rating.id })
        assertTrue(deleted.ratingOptions.isEmpty())
        assertEquals(number.id, deleted.values.single().fieldId)
    }

    @Test fun usedRatingScaleIsReadOnlyUntilNoCardUsesIt() = runBlocking {
        val id = repo.createCollection("Scales", listOf(name, FieldDraft("Rating", FieldType.RATING, ratingLabels = listOf("A", "B", "C"))))
        val created = repo.snapshot(id)!!
        val field = created.fields.last()
        val (a, b, c) = created.ratingOptions
        val firstCard = repo.createCard(id, "First", mapOf(field.id to FieldValue.Rating(a.id)))
        val secondCard = repo.createCard(id, "Second", mapOf(field.id to FieldValue.Rating(b.id)))
        val before = repo.snapshot(id)!!
        val initial = before.templateEditRules().initial(before.collection.name, null)
        val oldField = initial.fields.last()
        val scale = oldField.ratingEdit!!
        val originalIds = scale.options.map { it.id }.toSet()
        val newScale = RatingScaleEdit(listOf(RatingChoice(b.id, "Excellent"), RatingChoice(a.id, "B")), mapOf(c.id to null))
        for (invalid in listOf(scale.remove(a.id, null, originalIds), scale.remove(c.id, null, originalIds),
            scale.move(a.id, 1), newScale, scale.copy(options = scale.options + RatingChoice("new", "D")))) {
            try {
                repo.updateTemplate(before, initial.replace(oldField.copy(ratingEdit = invalid)))
                fail("Used rating scale was changed")
            } catch (_: IllegalArgumentException) { }
            assertEquals(before, repo.snapshot(id))
        }
        repo.updateCard(firstCard, "First", mapOf(field.id to null))
        repo.updateCard(secondCard, "Second", mapOf(field.id to null))
        val cleared = repo.snapshot(id)!!
        val clearedDraft = cleared.templateEditRules().initial(cleared.collection.name, null)
        repo.updateTemplate(cleared, clearedDraft.replace(clearedDraft.fields.last().copy(ratingEdit = newScale)))
        val changed = repo.snapshot(id)!!
        assertEquals(listOf(b.id, a.id), changed.ratingOptions.map { it.id })
        assertEquals(listOf("Excellent", "B"), changed.ratingOptions.map { it.label })
        assertTrue(changed.values.isEmpty())
    }

    @Test fun sortingPersistsAndFallsBackToPrimaryWithoutChangingPreview() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Rating", FieldType.RATING),
            FieldDraft("Release", FieldType.YEARS), FieldDraft("Review", FieldType.LONG_TEXT, sortable = false)), 1)
        val start = repo.snapshot(id)!!
        val primary = start.fields[0]; val rating = start.fields[1]; val release = start.fields[2]; val review = start.fields[3]
        repo.createCard(id, "Zulu", mapOf(release.id to FieldValue.Years(listOf(2001, 2004))))
        repo.createCard(id, "Alpha", mapOf(release.id to FieldValue.Years(listOf(2001, 2025))))
        repo.createCard(id, "Été", mapOf(release.id to FieldValue.Years(listOf(2002))))
        repo.createCard(id, "No date")
        repo.updateSorting(id, release.id, true)
        val sorted = repo.snapshot(id)!!
        assertEquals(release.id, sorted.collection.sortFieldId)
        assertTrue(sorted.collection.descending)
        assertEquals(rating.id, sorted.collection.secondaryFieldId)
        assertEquals(listOf("Été", "Alpha", "Zulu", "No date"), sorted.browseCards("").map { it.name })
        assertEquals(3, sorted.sortValueCount(release))
        assertEquals(listOf("Été"), sorted.browseCards("ETE").map { it.name })
        try { repo.updateSorting(id, review.id, false); fail("Non-sortable field accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(sorted, repo.snapshot(id))
        repo.setFieldArchived(id, release.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.sortField().id)
        assertFalse(archived.collection.descending)
        assertEquals(rating.id, archived.collection.secondaryFieldId)
    }

    @Test fun removingSortFieldPreservesRelativeDirectionMode() = runBlocking {
        val id = repo.createCollection("Sort mode", listOf(name, FieldDraft("Number", FieldType.NUMBER),
            FieldDraft("Rating", FieldType.RATING)))
        val start = repo.snapshot(id)!!
        val primary = start.fields[0]
        val number = start.fields[1]
        val rating = start.fields[2]
        // Ascending Number is Reverse mode. Archive must keep Reverse on Text.
        repo.updateSorting(id, number.id, false)
        repo.setFieldArchived(id, number.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.sortField().id)
        assertTrue(archived.collection.descending)
        // Highest Rating first uses ascending indices, i.e. Default mode.
        repo.updateSorting(id, rating.id, false)
        repo.deleteField(id, rating.id)
        val deleted = repo.snapshot(id)!!
        assertEquals(primary.id, deleted.sortField().id)
        assertFalse(deleted.collection.descending)
    }

    @Test fun templateValidationRejectsInvalidEditsWithoutChangingData() = runBlocking {
        val id = repo.createCollection("One", listOf(name, FieldDraft("Episodes", FieldType.NUMBER)))
        val archivedId = repo.createCollection("Reserved", listOf(name))
        repo.setCollectionArchived(archivedId, true)
        val before = repo.snapshot(id)!!
        val rules = before.templateEditRules()
        val initial = rules.initial(before.collection.name, null)
        try { repo.updateTemplate(before, initial.replace(initial.fields.last().copy(type = FieldType.TEXT))); fail("Changed existing type") }
        catch (_: IllegalArgumentException) { }
        assertEquals(before, repo.snapshot(id))
        repo.renameCollection(id, " reserved ")
        assertEquals("reserved", repo.snapshot(id)!!.collection.name)
        assertEquals(before.fields, repo.snapshot(id)!!.fields)
        assertTrue(repo.snapshot(archivedId)!!.collection.archived)
        repo.renameCollection(id, "Two")
        assertEquals("Two", repo.snapshot(id)!!.collection.name)
        assertTrue(repo.snapshot(archivedId)!!.collection.archived)
    }

    @Test fun multipleYearsAreTypedAndSurviveTemplateEdits() = runBlocking {
        val draft = TemplateCreationDraft.initial("Name", "Rating").copy(name = "Films").add().let {
            it.replace(it.fields.last().copy(name = "Release years", type = FieldType.YEARS))
        }
        val id = repo.createCollection(draft.name, draft.fields.map { it.toFieldDraft() }, draft.secondaryIndex())
        val created = repo.snapshot(id)!!
        val rating = created.fields.single { it.type == FieldType.RATING.name }
        val years = created.fields.single { it.type == FieldType.YEARS.name }
        assertEquals(rating.id, created.collection.secondaryFieldId)
        assertTrue(rating.sortable)
        assertEquals(CollectionRules.defaultRatings, created.ratingOptions.map { it.label })
        val card = repo.createCard(id, "Franchise", mapOf(years.id to FieldValue.Years(listOf(2010, 2001, 2004, 2001))))
        val saved = repo.snapshot(id)!!
        val value = saved.values.single()
        assertEquals("2001,2004,2010", value.textValue)
        assertEquals(listOf(2001, 2004, 2010), CollectionRules.decodeYears(value.textValue!!))
        try { repo.updateCard(card, "Invalid", mapOf(years.id to FieldValue.Years(listOf(0)))); fail("Invalid year accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(saved, repo.snapshot(id))
        try { repo.updateCard(card, "Invalid", mapOf(rating.id to FieldValue.Years(emptyList()))); fail("Wrong type accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(saved, repo.snapshot(id))
        val edit = saved.templateEditRules().initial(saved.collection.name, saved.collection.secondaryFieldId)
        repo.updateTemplate(saved, edit.replace(edit.fields.single { it.id == years.id }.copy(name = "Release dates")))
        assertEquals(value, repo.snapshot(id)!!.values.single())
        repo.updateCard(card, "Franchise", mapOf(years.id to FieldValue.Years(emptyList())))
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
    }

    @Test fun collectionsKeepOriginalOrderAfterRestoreAndRename() = runBlocking {
        val first = repo.createCollection("Zulu", listOf(name))
        val second = repo.createCollection("Alpha", listOf(name))
        val third = repo.createCollection("Middle", listOf(name))
        assertEquals(listOf(first, second, third), repo.collections.first().map { it.id })
        repo.setCollectionArchived(first, true)
        repo.renameCollection(second, "Zzz")
        assertEquals(listOf(second, third), repo.collections.first().filterNot { it.archived }.map { it.id })
        repo.setCollectionArchived(first, false)
        assertEquals(listOf(first, second, third), repo.collections.first().map { it.id })
        repo.deleteCollection(second)
        val fourth = repo.createCollection("Aaa", listOf(name))
        assertEquals(listOf(first, third, fourth), repo.collections.first().map { it.id })
        assertEquals(1L, repo.snapshot(first)!!.collection.creationOrder)
    }

    @Test fun cardDraftsSupportAllTypesAndKeepArchivedValuesWhenEdited() = runBlocking {
        val id = repo.createCollection("All types", listOf(name, FieldDraft("Text", FieldType.TEXT),
            FieldDraft("Review", FieldType.LONG_TEXT), FieldDraft("Episodes", FieldType.NUMBER),
            FieldDraft("Year", FieldType.YEAR), FieldDraft("Month Year", FieldType.MONTH_YEAR), FieldDraft("Years", FieldType.YEARS),
            FieldDraft("Period", FieldType.YEAR_PERIOD), FieldDraft("Rating", FieldType.RATING),
            FieldDraft("Status", FieldType.STATUS)))
        val initial = repo.snapshot(id)!!
        val fields = initial.fields.associateBy { it.name }
        val raw = mapOf("Text" to "Hi", "Review" to "First\nSecond", "Episodes" to "12.5", "Year" to "2020",
            "Month Year" to "2024-04", "Years" to "2001,2004,2010", "Period" to "2001:2010", "Rating" to initial.ratingOptions.first().id,
            "Status" to "ONGOING")
        val values = raw.map { (label, text) ->
            val field = fields.getValue(label)
            field.id to CardValueDraft.parse(FieldType.valueOf(field.type), text)
        }.toMap()
        assertEquals("2026:2026", initial.cardDraft(null, currentYear = 2026)[fields.getValue("Period").id])
        assertEquals("", initial.cardDraft(null, currentYear = 2026)[fields.getValue("Month Year").id])
        val emptyCard = repo.createCard(id, "No values")
        assertEquals("", repo.snapshot(id)!!.cardDraft(emptyCard)[fields.getValue("Period").id])
        try {
            repo.updateCard(emptyCard, "No values", mapOf(fields.getValue("Month Year").id to FieldValue.MonthYear(2024, 13)))
            fail("Invalid month accepted")
        } catch (_: IllegalArgumentException) { }
        val cardId = repo.createCard(id, "Franchise", values)
        val saved = repo.snapshot(id)!!
        val draft = saved.cardDraft(cardId)
        assertEquals("Franchise", draft[fields.getValue("Name").id])
        raw.forEach { (label, text) -> assertEquals(text, draft[fields.getValue(label).id]) }
        val review = fields.getValue("Review").id
        repo.setFieldArchived(id, review, true)
        assertFalse(repo.snapshot(id)!!.cardDraft(cardId).containsKey(review))
        repo.updateCard(cardId, "Renamed", mapOf(fields.getValue("Text").id to null))
        repo.setFieldArchived(id, review, false)
        val restored = repo.snapshot(id)!!.cardDraft(cardId)
        assertEquals("First\nSecond", restored[review])
        assertEquals("", restored[fields.getValue("Text").id])
        repo.deleteCard(cardId)
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
    }


    @Test fun statusFilterPersistsAndClearsWhenFieldArchived() = runBlocking {
        val id = repo.createCollection("Shows", listOf(name, FieldDraft("Status", FieldType.STATUS)))
        val initial = repo.snapshot(id)!!
        val primary = initial.fields[0]; val status = initial.fields[1]
        repo.createCard(id, "Watching", mapOf(status.id to FieldValue.Status(ItemStatus.ONGOING)))
        repo.createCard(id, "Finished", mapOf(status.id to FieldValue.Status(ItemStatus.COMPLETED)))
        repo.createCard(id, "No status")
        repo.updateSorting(id, status.id, false, ItemStatus.ONGOING)
        val filtered = repo.snapshot(id)!!
        assertEquals("ONGOING", filtered.collection.sortStatus)
        assertEquals(listOf("Watching"), filtered.browseCards("").map { it.name })
        assertEquals(3, filtered.cards.size)
        try { repo.updateSorting(id, primary.id, false, ItemStatus.CANCELED); fail("Status filter accepted for Text") }
        catch (_: IllegalArgumentException) { }
        assertEquals(filtered, repo.snapshot(id))
        repo.updateSorting(id, status.id, true)
        assertEquals(listOf("Watching", "Finished", "No status"), repo.snapshot(id)!!.browseCards("").map { it.name })
        repo.updateSorting(id, status.id, false, ItemStatus.ONGOING)
        repo.setFieldArchived(id, status.id, true)
        val restored = repo.snapshot(id)!!
        assertEquals(primary.id, restored.sortField().id)
        assertNull(restored.collection.sortStatus)
        assertEquals(3, restored.browseCards("").size)
    }

    @Test fun flexiblePeriodsRoundTripAndPreserveArchivedRanges() = runBlocking {
        val id = repo.createCollection("Ranges", listOf(name, FieldDraft("Run", FieldType.PERIOD), FieldDraft("Runs", FieldType.PERIOD)))
        val initial = repo.snapshot(id)!!
        val single = initial.fields.single { it.name == "Run" }
        val multiple = initial.fields.single { it.name == "Runs" }
        assertEquals("", initial.cardDraft(null, 2026)[single.id])
        assertEquals("", initial.cardDraft(null, 2026)[multiple.id])
        val ranges = "2001:2004,2024-02-29:2025-03"
        val cardId = repo.createCard(id, "Show", mapOf(single.id to FieldValue.Periods(PartialPeriod.decodeList("2024-04:2024-06-30")),
            multiple.id to FieldValue.Periods(PartialPeriod.decodeList(ranges))))
        assertEquals("2024-04:2024-06-30", repo.snapshot(id)!!.cardDraft(cardId)[single.id])
        assertEquals(ranges, repo.snapshot(id)!!.cardDraft(cardId)[multiple.id])
        repo.setFieldArchived(id, multiple.id, true)
        repo.updateCard(cardId, "Renamed", mapOf(single.id to null))
        repo.setFieldArchived(id, multiple.id, false)
        assertEquals(ranges, repo.snapshot(id)!!.cardDraft(cardId)[multiple.id])
        repo.updateCard(cardId, "Renamed", mapOf(multiple.id to FieldValue.Periods(emptyList())))
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
    }

    @Test fun ignoringArchivedFieldMatchCreatesIndependentFieldAndExplicitRestoreRetainsValues() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Review", FieldType.TEXT)))
        val before = repo.snapshot(id)!!
        val old = before.fields.last()
        val card = repo.createCard(id, "Film", mapOf(old.id to FieldValue.Text("Original")))
        repo.setFieldArchived(id, old.id, true)
        val archived = repo.snapshot(id)!!
        val rules = archived.templateEditRules()
        val draft = rules.initial(archived.collection.name, null).add().let {
            it.replace(it.fields.last().copy(name = "Review", type = FieldType.TEXT))
        }
        repo.updateTemplate(archived, draft) // Ignore: no explicit restoration ID.
        val separate = repo.snapshot(id)!!
        val new = separate.fields.single { !it.isPrimary && !it.archived }
        assertNotEquals(old.id, new.id)
        assertTrue(separate.fields.single { it.id == old.id }.archived)
        repo.updateCard(card, "Film", mapOf(new.id to FieldValue.Text("New")))
        val filled = repo.snapshot(id)!!
        val restore = filled.templateEditRules()
        val current = restore.initial(filled.collection.name, null)
        repo.updateTemplate(filled, restore.restore(current, old.id))
        val both = repo.snapshot(id)!!
        assertEquals(2, both.fields.count { it.nameKey == "review" && !it.archived })
        assertEquals(mapOf(old.id to "Original", new.id to "New"), both.values.associate { it.fieldId to it.textValue })
    }

    @Test fun allSortsIncludeEmptyValuesLast() = runBlocking {
        val id = repo.createCollection("Sort", listOf(name, FieldDraft("Other", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.fields
        val a = repo.createCard(id, "Alpha", mapOf(fields[1].id to FieldValue.Text("X")))
        val z = repo.createCard(id, "Zulu")
        // Future primary-field redesign permits blank values. Inject an empty
        // legacy/future row to verify the browsing rule independently of creation.
        val empty = CollectionRules.newId()
        db.collectionDao().insertCard(CardEntity(empty, id, "", ""))
        val snapshot = repo.snapshot(id)!!
        assertEquals(listOf(a, z, empty), snapshot.browseCards("", fields[0], false).map { it.id })
        assertEquals(listOf(z, a, empty), snapshot.browseCards("", fields[0], true).map { it.id })
        assertEquals(listOf(a, z, empty), snapshot.browseCards("", fields[1], false).map { it.id })
        assertEquals(listOf(a, z, empty), snapshot.browseCards("", fields[1], true).map { it.id })
        assertEquals(1, snapshot.sortValueCount(fields[1]))
        assertEquals(2, snapshot.sortValueCount(fields[0]))
    }
}
