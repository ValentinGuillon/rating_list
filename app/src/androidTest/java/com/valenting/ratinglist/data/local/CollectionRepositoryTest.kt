package com.valenting.ratinglist.data.local

import android.content.Context
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.images.AndroidImageStorage
import java.io.File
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
    private lateinit var imageRoot: File
    private lateinit var images: ImageBlobStore
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = FieldDraft("Name", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        var clock = 1L
        imageRoot = File(context.cacheDir, "image-repository-test-${CollectionRules.newId()}")
        images = ImageBlobStore(File(imageRoot, "originals"), File(imageRoot, "drafts"), AndroidImageStorage::validate)
        repo = CollectionRepository(db, images) { clock++ }
    }
    @After fun close() { db.close(); imageRoot.deleteRecursively() }

    @Test fun duplicateNamesKeepIndependentIdsValuesAndArchives() = runBlocking {
        val a = repo.createCollection(" Anime ", listOf(name, FieldDraft("Name", FieldType.TEXT), FieldDraft("Name", FieldType.TEXT)))
        val first = repo.snapshot(a)!!
        val optional = first.fields.filterNot { it.isPrimary }
        val card = repo.createNamedCard(a, "Title", mapOf(optional[0].id to FieldValue.Text("One"), optional[1].id to FieldValue.Text("Two")))
        repo.setCollectionArchived(a, true)
        val b = repo.createCollection("anime", listOf(name))
        assertNotEquals(a, b)
        assertTrue(repo.snapshot(a)!!.collection.archived)
        repo.restoreArchivedCollection(a)
        val other = repo.createNamedCard(a, " TITLE ")
        assertNotEquals(card, other)
        repo.createNamedCard(b, "Title")
        assertEquals(listOf(1, 2), repo.collections.first().map { it.cardCount })
        val saved = repo.snapshot(a)!!
        assertEquals(3, saved.fields.size)
        assertEquals(mapOf(optional[0].id to "One", optional[1].id to "Two"), saved.values.filter { it.fieldId in optional.map { f -> f.id } }.associate { it.fieldId to it.textValue })
        assertEquals("Title", saved.primaryRaw(card))
        assertEquals("TITLE", saved.primaryRaw(other))
        repo.deleteCard(other)
        assertEquals(saved.values.filterNot { it.cardId == other }.toSet(), repo.snapshot(a)!!.values.toSet())
        repo.renameCollection(b, "ANIME")
        assertEquals(listOf(b, a), repo.collections.first().map { it.id })
    }

    @Test fun archiveRetainsValuesAndDeletionCascades() = runBlocking {
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.CHOICE), FieldDraft("Episodes", FieldType.NUMBER)))
        val snapshot = repo.snapshot(id)!!
        val primary = snapshot.fields.single { it.isPrimary }
        val rating = snapshot.fields.single { it.type == "CHOICE" }
        val number = snapshot.fields.single { it.type == "NUMBER" }
        val option = snapshot.choiceOptions.first()
        val card = repo.createNamedCard(id, "Title", mapOf(rating.id to FieldValue.Choice(option.id), number.id to FieldValue.Numbers(BigDecimal("12.5"))))
        val withCard = repo.snapshot(id)!!
        repo.updateTemplate(withCard, withCard.templateEditRules().initial(withCard.collection.name, rating.id))
        repo.updateAdvancedSorting(id, rating.id, true, "DEFAULT")
        repo.setFieldArchived(id, rating.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.collection.sortFieldId)
        assertNull(archived.collection.secondaryFieldId)
        assertEquals(3, archived.values.size)
        repo.updateNamedCard(card, "New title", mapOf(number.id to FieldValue.Numbers(BigDecimal("13"))))
        repo.setFieldArchived(id, rating.id, false)
        assertEquals(option.id, repo.snapshot(id)!!.values.single { it.fieldId == rating.id }.choiceOptionId)
        repo.setFieldArchived(id, rating.id, true)
        repo.deleteCard(card)
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
        val card2 = repo.createNamedCard(id, "Second", mapOf(number.id to FieldValue.Numbers(BigDecimal.ONE)))
        repo.setFieldArchived(id, rating.id, false)
        repo.updateNamedCard(card2, "Second", mapOf(rating.id to FieldValue.Choice(option.id)))
        repo.deleteField(id, rating.id)
        assertEquals(2, repo.snapshot(id)!!.values.size)
        assertTrue(repo.snapshot(id)!!.choiceOptions.isEmpty())
        repo.deleteCollection(id)
        assertNull(repo.snapshot(id))
        assertNull(db.collectionDao().card(card2))
        assertTrue(db.collectionDao().values(id).isEmpty())
    }

    @Test fun invalidChangesRollback() = runBlocking {
        val id = repo.createCollection("Series", listOf(name, FieldDraft("Period", FieldType.PERIOD)))
        val field = repo.snapshot(id)!!.fields.single { it.type == "PERIOD" }
        try { repo.createNamedCard(id, "Bad", mapOf(field.id to FieldValue.Periods(listOf(PartialPeriod(PartialDate(2025), PartialDate(2020)))))); fail("Invalid year period accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(id)!!.cards.isEmpty())
        val other = repo.createCollection("Films", listOf(name))
        try { repo.createNamedCard(other, "Foreign", mapOf(field.id to FieldValue.Periods(listOf(PartialPeriod(PartialDate(2020), PartialDate(2025)))))); fail("Foreign field accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(other)!!.cards.isEmpty())
        try { repo.setFieldArchived(id, repo.snapshot(id)!!.fields.single { it.isPrimary }.id, true); fail("Primary archived") }
        catch (_: IllegalArgumentException) { }
        assertFalse(repo.snapshot(id)!!.fields.single { it.isPrimary }.archived)
    }

    @Test fun creationPersistsPreviewAndRestoresOriginalCollection() = runBlocking {
        val rating = FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("Great", "Good", "Poor"))
        val id = repo.createCollection("Anime", listOf(name, rating), secondaryFieldIndex = 1)
        val before = repo.snapshot(id)!!
        assertEquals(before.fields.last().id, before.collection.secondaryFieldId)
        assertEquals(before.fields.first().id, before.collection.sortFieldId)
        assertEquals(listOf("Great", "Good", "Poor"), before.choiceOptions.map { it.label })
        val cardId = repo.createNamedCard(id, "Title", mapOf(before.fields.last().id to FieldValue.Choice(before.choiceOptions.first().id)))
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
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.CHOICE)))
        val other = repo.createCollection("Films", listOf(name))
        val snapshot = repo.snapshot(id)!!
        val rating = snapshot.fields.single { it.type == "CHOICE" }
        val cardId = repo.createNamedCard(id, "Title", mapOf(rating.id to FieldValue.Choice(snapshot.choiceOptions.first().id)))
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
            FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("A", "B", "C"))), secondaryFieldIndex = 2)
        val created = repo.snapshot(id)!!
        val primary = created.fields.first()
        val number = created.fields[1]
        val rating = created.fields[2]
        val option = created.choiceOptions.first()
        val cardId = repo.createNamedCard(id, "Title", mapOf(number.id to FieldValue.Numbers(BigDecimal("12.5")), rating.id to FieldValue.Choice(option.id)))
        repo.updateAdvancedSorting(id, rating.id, true, "DEFAULT")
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
        assertEquals(FieldType.CHOICE.name, restored.fields.single { it.id == rating.id }.type)
        assertEquals(before.values.toSet(), restored.values.toSet())
        assertEquals(before.choiceOptions, restored.choiceOptions)
        val deleteRules = restored.templateEditRules()
        repo.updateTemplate(restored, deleteRules.remove(deleteRules.initial(restored.collection.name, null), rating.id, FieldRemoval.DELETE))
        val deleted = repo.snapshot(id)!!
        assertTrue(deleted.fields.none { it.id == rating.id })
        assertTrue(deleted.choiceOptions.isEmpty())
        assertEquals(before.values.filterNot { it.fieldId == rating.id }.toSet(), deleted.values.toSet())
    }

    @Test fun usedChoicesRetainIdsAndClearOnlyRemovedSelections() = runBlocking {
        val id = repo.createCollection("Choices", listOf(name, FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("A", "B", "C")), FieldDraft("Hidden", FieldType.TEXT)))
        val created = repo.snapshot(id)!!
        val field = created.fields[1]; val hidden = created.fields[2]
        val (a, b, c) = created.choiceOptions
        val firstCard = repo.createNamedCard(id, "First", mapOf(field.id to FieldValue.Choice(a.id)))
        val secondCard = repo.createNamedCard(id, "Second", mapOf(field.id to FieldValue.Choice(b.id)))
        val onlyChoice = repo.createCard(id, mapOf(field.id to FieldValue.Choice(a.id)))
        val archivedOnly = repo.createCard(id, mapOf(field.id to FieldValue.Choice(a.id), hidden.id to FieldValue.Text("keep")))
        repo.setFieldArchived(id, hidden.id, true)
        repo.updateAdvancedSorting(id, field.id, true, "DEFAULT", SearchCodec.encode(mapOf(field.id to SearchCriterion.Choices(setOf(a.id)))))
        val before = repo.snapshot(id)!!
        val rules = before.templateEditRules(); val initial = rules.initial(before.collection.name, null)
        val oldField = initial.fields.last(); val scale = requireNotNull(oldField.choiceEdit)
        val added = ChoiceOption(CollectionRules.newId(), "New")
        val renamed = scale.copy(options = listOf(ChoiceOption(b.id, "A"), ChoiceOption(a.id, "B"), ChoiceOption(c.id, "C"), added))
        repo.updateTemplate(before, initial.replace(oldField.copy(choiceEdit = renamed)))
        val changed = repo.snapshot(id)!!
        assertEquals(listOf(b.id, a.id, c.id, added.id), changed.choiceOptions.map { it.id })
        assertEquals(listOf("A", "B", "C", "New"), changed.choiceOptions.map { it.label })
        assertEquals(before.values, changed.values)
        assertEquals(mapOf(field.id to SearchCriterion.Choices(setOf(a.id))), changed.savedSearch())
        assertEquals(setOf(firstCard, onlyChoice, archivedOnly), changed.browseWithInitialOptions().cards.map { it.id }.toSet())
        val editedRules = changed.templateEditRules(); val draft = editedRules.initial(changed.collection.name, null)
        val row = draft.fields.last(); val edit = requireNotNull(row.choiceEdit)
        val removal = draft.replace(row.copy(choiceEdit = edit.remove(a.id, null, edit.options.map { it.id }.toSet())))
        assertEquals(setOf(onlyChoice), editedRules.cardsEmptiedByDeletion(removal))
        repo.updateTemplate(changed, removal)
        val saved = repo.snapshot(id)!!
        assertEquals(listOf(b.id, c.id, added.id), saved.choiceOptions.map { it.id })
        assertTrue(saved.savedSearch().isEmpty())
        assertTrue(saved.collection.descending)
        assertTrue(saved.cards.none { it.id == onlyChoice })
        assertTrue(saved.cards.any { it.id == archivedOnly })
        assertEquals("keep", saved.values.single { it.cardId == archivedOnly }.textValue)
        assertEquals(b.id, saved.values.single { it.cardId == secondCard && it.fieldId == field.id }.choiceOptionId)
        assertEquals("First", saved.primaryRaw(firstCard))
        assertTrue(saved.values.none { it.choiceOptionId == a.id })
        assertTrue(runCatching { repo.updateCard(firstCard, mapOf(field.id to FieldValue.Choice(a.id))) }.isFailure)
        assertEquals(saved, repo.snapshot(id))
    }

    @Test fun choicesMustBelongToTheirOwnFieldAndKeepAtLeastOneOption() = runBlocking<Unit> {
        val id = repo.createCollection("Choices", listOf(name, FieldDraft("A", FieldType.CHOICE, choiceLabels = listOf("Yes")), FieldDraft("B", FieldType.CHOICE, choiceLabels = listOf("Yes"))))
        val snapshot = repo.snapshot(id)!!
        val f = snapshot.fields[1]; val other = snapshot.choiceOptions.single { it.fieldId == snapshot.fields[2].id }
        assertTrue(runCatching { repo.createCard(id, mapOf(f.id to FieldValue.Choice(other.id))) }.isFailure)
        // Current search sanitizes selections that do not belong to the requested field.
        repo.updateSearch(id, SearchCodec.encode(mapOf(f.id to SearchCriterion.Choices(setOf(other.id)))))
        assertTrue(repo.snapshot(id)!!.savedSearch().isEmpty())
        val clean = repo.snapshot(id)!!
        val rules = clean.templateEditRules(); val draft = rules.initial(clean.collection.name, null)
        val row = draft.fields[1]
        assertTrue(runCatching { repo.updateTemplate(clean, draft.replace(row.copy(choiceEdit = ChoiceScaleEdit(emptyList())))) }.isFailure)
        assertEquals(clean, repo.snapshot(id))
        assertTrue(runCatching { repo.createCollection("Invalid", listOf(FieldDraft("Choice", FieldType.CHOICE, isPrimary = true, choiceLabels = listOf("-")))) }.isFailure)
    }

    @Test fun sortingPersistsAndFallsBackToPrimaryWithoutChangingPreview() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Rating", FieldType.CHOICE),
            FieldDraft("Release", FieldType.DATE), FieldDraft("Review", FieldType.LONG_TEXT, sortable = false)), 1)
        val start = repo.snapshot(id)!!
        val primary = start.fields[0]; val rating = start.fields[1]; val release = start.fields[2]; val review = start.fields[3]
        repo.createNamedCard(id, "Zulu", mapOf(release.id to FieldValue.Dates(listOf(2001, 2004).map { PartialDate(it) })))
        repo.createNamedCard(id, "Alpha", mapOf(release.id to FieldValue.Dates(listOf(2001, 2025).map { PartialDate(it) })))
        repo.createNamedCard(id, "Été", mapOf(release.id to FieldValue.Dates(listOf(2002).map { PartialDate(it) })))
        repo.createNamedCard(id, "No date")
        repo.updateAdvancedSorting(id, release.id, true, "DEFAULT", "")
        val sorted = repo.snapshot(id)!!
        assertEquals(release.id, sorted.collection.sortFieldId)
        assertTrue(sorted.collection.descending)
        assertEquals(rating.id, sorted.collection.secondaryFieldId)
        assertEquals(listOf("Été", "Alpha", "Zulu", "No date"), sorted.browseWithInitialOptions().cards.map { sorted.primaryRaw(it.id) })
        assertEquals(3, sorted.browseWithInitialOptions(release).filledIds.size)
        assertEquals(listOf("Été"), sorted.browseWithInitialOptions(criteria = mapOf(primary.id to SearchCriterion.Text("ETE"))).cards.map { sorted.primaryRaw(it.id) })
        try { repo.updateAdvancedSorting(id, review.id, false, "DEFAULT", ""); fail("Non-sortable field accepted") }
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
            FieldDraft("Rating", FieldType.CHOICE)))
        val start = repo.snapshot(id)!!
        val primary = start.fields[0]
        val number = start.fields[1]
        val rating = start.fields[2]
        // Ascending Number is Reverse mode. Archive must keep Reverse on Text.
        repo.updateAdvancedSorting(id, number.id, false, "DEFAULT", "")
        repo.setFieldArchived(id, number.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.sortField().id)
        assertTrue(archived.collection.descending)
        // Highest Rating first uses ascending indices, i.e. Default mode.
        repo.updateAdvancedSorting(id, rating.id, false, "DEFAULT", "")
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
            it.replace(it.fields.last().copy(name = "Release years", type = FieldType.DATE))
        }
        val id = repo.createCollection(draft.name, draft.fields.map { it.toFieldDraft() }, draft.secondaryIndex())
        val created = repo.snapshot(id)!!
        val rating = created.fields.single { it.type == FieldType.CHOICE.name }
        val years = created.fields.single { it.type == FieldType.DATE.name }
        assertEquals(rating.id, created.collection.secondaryFieldId)
        assertTrue(rating.sortable)
        assertEquals(CollectionRules.defaultRatings, created.choiceOptions.map { it.label })
        val card = repo.createNamedCard(id, "Franchise", mapOf(years.id to FieldValue.Dates(listOf(2010, 2001, 2004, 2001).map { PartialDate(it) })))
        val saved = repo.snapshot(id)!!
        val value = saved.values.single { it.fieldId == years.id }
        assertEquals("2010,2001,2004,2001", value.textValue)
        assertEquals(listOf(2010, 2001, 2004, 2001).map { it.toBigInteger() }, PartialDate.decodeList(value.textValue!!).map { it.year })
        try { repo.updateNamedCard(card, "Invalid", mapOf(years.id to FieldValue.Dates(listOf(PartialDate(2023, 2, 29))))); fail("Invalid calendar date accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(saved, repo.snapshot(id))
        try { repo.updateNamedCard(card, "Invalid", mapOf(rating.id to FieldValue.Dates(emptyList()))); fail("Wrong type accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(saved, repo.snapshot(id))
        val edit = saved.templateEditRules().initial(saved.collection.name, saved.collection.secondaryFieldId)
        repo.updateTemplate(saved, edit.replace(edit.fields.single { it.id == years.id }.copy(name = "Release dates")))
        assertEquals(value, repo.snapshot(id)!!.values.single { it.fieldId == years.id })
        repo.updateNamedCard(card, "Franchise", mapOf(years.id to FieldValue.Dates(emptyList())))
        assertEquals("Franchise", repo.snapshot(id)!!.values.single().textValue)
    }

    @Test fun restoredAndNewCollectionsAppendWithoutRenamingReorderingThem() = runBlocking {
        val first = repo.createCollection("Zulu", listOf(name))
        val second = repo.createCollection("Alpha", listOf(name))
        val third = repo.createCollection("Middle", listOf(name))
        assertEquals(listOf(first, second, third), repo.collections.first().map { it.id })
        repo.setCollectionArchived(first, true)
        repo.renameCollection(second, "Zzz")
        assertEquals(listOf(second, third), repo.collections.first().filterNot { it.archived }.map { it.id })
        repo.setCollectionArchived(first, false)
        assertEquals(listOf(second, third, first), repo.collections.first().map { it.id })
        repo.deleteCollection(second)
        val fourth = repo.createCollection("Aaa", listOf(name))
        assertEquals(listOf(third, first, fourth), repo.collections.first().map { it.id })
        assertEquals(4L, repo.snapshot(first)!!.collection.creationOrder)
    }

    @Test fun reorderCollectionsPreservesDataArchivesAndProfileOrder() = runBlocking {
        val first = repo.createCollection("Same", listOf(name))
        val archived = repo.createCollection("Archived", listOf(name))
        val second = repo.createCollection("Same", listOf(name))
        val third = repo.createCollection("Other", listOf(name))
        repo.createNamedCard(first, "Keep me")
        repo.setCollectionArchived(archived, true)
        val before = listOf(first, archived, second, third).associateWith { repo.snapshot(it)!! }
        val original = listOf(first, second, third)
        val ordered = listOf(third, first, second)
        repo.reorderCollections(original, ordered)
        assertEquals(ordered, repo.collections.first().filterNot { it.archived }.map { it.id })
        for ((id, snapshot) in before) {
            val actual = repo.snapshot(id)!!
            assertEquals(snapshot, actual.copy(collection = actual.collection.copy(creationOrder = snapshot.collection.creationOrder)))
        }
        assertEquals(before.getValue(archived), repo.snapshot(archived))
        val saved = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        repo.replaceProfileWithTestBackup(saved)
        assertEquals(ordered, repo.collections.first().filterNot { it.archived }.map { it.id })
        repo.restoreArchivedCollection(archived)
        val new = repo.createCollection("New", listOf(name))
        assertEquals(ordered + archived + new, repo.collections.first().map { it.id })
    }

    @Test fun invalidOrStaleCollectionReorderDoesNotWriteAnything() = runBlocking {
        val first = repo.createCollection("First", listOf(name))
        val second = repo.createCollection("Second", listOf(name))
        val third = repo.createCollection("Third", listOf(name))
        val original = listOf(first, second, third)
        val before = db.collectionDao().allCollections()
        for (requested in listOf(listOf(first, first, third), listOf(first, second), listOf(first, second, "foreign"))) {
            try { repo.reorderCollections(original, requested); fail("Invalid order accepted") }
            catch (_: IllegalArgumentException) { }
            assertEquals(before, db.collectionDao().allCollections())
        }
        repo.reorderCollections(original, original)
        assertEquals(before, db.collectionDao().allCollections())
        repo.setCollectionArchived(second, true)
        val afterArchive = db.collectionDao().allCollections()
        try { repo.reorderCollections(original, original.reversed()); fail("Stale order accepted") }
        catch (_: IllegalArgumentException) { }
        assertEquals(afterArchive, db.collectionDao().allCollections())
    }

    @Test fun collectionAppendCompactsExhaustedOrderSlotsWithoutChangingRelativeOrder() = runBlocking {
        val first = repo.createCollection("First", listOf(name))
        val second = repo.createCollection("Second", listOf(name))
        val third = repo.createCollection("Third", listOf(name))
        repo.setCollectionArchived(second, true)
        db.collectionDao().updateCollectionOrder(first, Long.MAX_VALUE - 3)
        db.collectionDao().updateCollectionOrder(second, Long.MAX_VALUE - 2)
        db.collectionDao().updateCollectionOrder(third, Long.MAX_VALUE - 1)
        repo.restoreArchivedCollection(second)
        val fourth = repo.createCollection("Fourth", listOf(name))
        assertEquals(listOf(first, third, second, fourth), repo.collections.first().map { it.id })
        val keys = db.collectionDao().allCollections().map { it.creationOrder }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { it > 0 && it < Long.MAX_VALUE })
        com.valenting.ratinglist.data.backup.ProfileBackupValidation.validate(
            repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences()))
    }

    @Test fun cardDraftsSupportAllTypesAndKeepArchivedValuesWhenEdited() = runBlocking {
        val id = repo.createCollection("All types", listOf(name, FieldDraft("Text", FieldType.TEXT),
            FieldDraft("Review", FieldType.LONG_TEXT), FieldDraft("Episodes", FieldType.NUMBER),
            FieldDraft("Year", FieldType.DATE), FieldDraft("Month Year", FieldType.DATE), FieldDraft("Years", FieldType.DATE),
            FieldDraft("Period", FieldType.PERIOD), FieldDraft("Rating", FieldType.CHOICE),
            FieldDraft("Status", FieldType.CHOICE, choiceLabels = listOf("Completed", "Ongoing"))))
        val initial = repo.snapshot(id)!!
        val fields = initial.fields.associateBy { it.name }
        val raw = mapOf("Text" to "Hi", "Review" to "First\nSecond", "Episodes" to "12.5", "Year" to "2020",
            "Month Year" to "2024-04", "Years" to "2001,2004,2010", "Period" to "2001:2010",
            "Rating" to initial.choiceOptions.first { it.fieldId == fields.getValue("Rating").id }.id,
            "Status" to initial.choiceOptions.first { it.fieldId == fields.getValue("Status").id && it.label == "Ongoing" }.id)
        val values = raw.map { (label, text) ->
            val field = fields.getValue(label)
            field.id to CardValueDraft.parse(FieldType.valueOf(field.type), text)
        }.toMap()
        assertEquals("", initial.cardDraft(null)[fields.getValue("Period").id])
        assertEquals("", initial.cardDraft(null)[fields.getValue("Month Year").id])
        val emptyCard = repo.createNamedCard(id, "No values")
        assertEquals("", repo.snapshot(id)!!.cardDraft(emptyCard)[fields.getValue("Period").id])
        try {
            repo.updateNamedCard(emptyCard, "No values", mapOf(fields.getValue("Month Year").id to FieldValue.Dates(listOf(PartialDate(2024, 13)))))
            fail("Invalid month accepted")
        } catch (_: IllegalArgumentException) { }
        val cardId = repo.createNamedCard(id, "Franchise", values)
        val saved = repo.snapshot(id)!!
        val draft = saved.cardDraft(cardId)
        assertEquals("Franchise", draft[fields.getValue("Name").id])
        raw.forEach { (label, text) -> assertEquals(text, draft[fields.getValue(label).id]) }
        val review = fields.getValue("Review").id
        repo.setFieldArchived(id, review, true)
        assertFalse(repo.snapshot(id)!!.cardDraft(cardId).containsKey(review))
        repo.updateNamedCard(cardId, "Renamed", mapOf(fields.getValue("Text").id to null))
        repo.setFieldArchived(id, review, false)
        val restored = repo.snapshot(id)!!.cardDraft(cardId)
        assertEquals("First\nSecond", restored[review])
        assertEquals("", restored[fields.getValue("Text").id])
        repo.deleteCard(cardId)
        assertEquals(emptyCard, repo.snapshot(id)!!.values.single().cardId)
    }

    @Test fun choiceSearchPersistsAndClearsWhenFieldArchived() = runBlocking {
        val id = repo.createCollection("Shows", listOf(name, FieldDraft("Status", FieldType.CHOICE, choiceLabels = listOf("Canceled", "Completed", "Ongoing"))))
        val initial = repo.snapshot(id)!!
        val primary = initial.fields[0]; val status = initial.fields[1]
        val ongoing = initial.choiceOptions.single { it.label == "Ongoing" }.id
        val completed = initial.choiceOptions.single { it.label == "Completed" }.id
        repo.createNamedCard(id, "Watching", mapOf(status.id to FieldValue.Choice(ongoing)))
        repo.createNamedCard(id, "Finished", mapOf(status.id to FieldValue.Choice(completed)))
        repo.createNamedCard(id, "No status")
        repo.updateAdvancedSorting(id, status.id, false, "DEFAULT", SearchCodec.encode(mapOf(status.id to SearchCriterion.Choices(setOf(ongoing)))))
        val filtered = repo.snapshot(id)!!
        assertEquals(mapOf(status.id to SearchCriterion.Choices(setOf(ongoing))), filtered.savedSearch())
        assertEquals(listOf("Watching"), filtered.browseWithInitialOptions().cards.map { filtered.primaryRaw(it.id) })
        assertEquals(3, filtered.cards.size)
        assertTrue(filtered.sanitizedSearch(mapOf(primary.id to SearchCriterion.Choices(setOf(ongoing)))).isEmpty())
        // Direction changes retain the selected Choice criterion.
        repo.updateAdvancedSorting(id, status.id, true, "DEFAULT")
        assertEquals(filtered.savedSearch(), repo.snapshot(id)!!.savedSearch())
        repo.updateSearch(id, "")
        assertEquals(listOf("Watching", "Finished", "No status"), repo.snapshot(id)!!.let { s -> s.browseWithInitialOptions().cards.map { s.primaryRaw(it.id) } })
        repo.updateAdvancedSorting(id, status.id, false, "DEFAULT", SearchCodec.encode(mapOf(status.id to SearchCriterion.Choices(setOf(ongoing)))))
        repo.setFieldArchived(id, status.id, true)
        val restored = repo.snapshot(id)!!
        assertEquals(primary.id, restored.sortField().id)
        assertTrue(restored.savedSearch().isEmpty())
        assertEquals(3, restored.browseWithInitialOptions().cards.size)
    }

    @Test fun flexiblePeriodsRoundTripAndPreserveArchivedRanges() = runBlocking {
        val id = repo.createCollection("Ranges", listOf(name, FieldDraft("Run", FieldType.PERIOD), FieldDraft("Runs", FieldType.PERIOD)))
        val initial = repo.snapshot(id)!!
        val single = initial.fields.single { it.name == "Run" }
        val multiple = initial.fields.single { it.name == "Runs" }
        assertEquals("", initial.cardDraft(null)[single.id])
        assertEquals("", initial.cardDraft(null)[multiple.id])
        val ranges = "2001:2004,2024-02-29:2025-03"
        val cardId = repo.createNamedCard(id, "Show", mapOf(single.id to FieldValue.Periods(PartialPeriod.decodeList("2024-04:2024-06-30")),
            multiple.id to FieldValue.Periods(PartialPeriod.decodeList(ranges))))
        assertEquals("2024-04:2024-06-30", repo.snapshot(id)!!.cardDraft(cardId)[single.id])
        assertEquals(ranges, repo.snapshot(id)!!.cardDraft(cardId)[multiple.id])
        repo.setFieldArchived(id, multiple.id, true)
        repo.updateNamedCard(cardId, "Renamed", mapOf(single.id to null))
        repo.setFieldArchived(id, multiple.id, false)
        assertEquals(ranges, repo.snapshot(id)!!.cardDraft(cardId)[multiple.id])
        repo.updateNamedCard(cardId, "Renamed", mapOf(multiple.id to FieldValue.Periods(emptyList())))
        assertEquals("Renamed", repo.snapshot(id)!!.values.single().textValue)
    }

    @Test fun ignoringArchivedFieldMatchCreatesIndependentFieldAndExplicitRestoreRetainsValues() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Review", FieldType.TEXT)))
        val before = repo.snapshot(id)!!
        val old = before.fields.last()
        val card = repo.createNamedCard(id, "Film", mapOf(old.id to FieldValue.Text("Original")))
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
        repo.updateNamedCard(card, "Film", mapOf(new.id to FieldValue.Text("New")))
        val filled = repo.snapshot(id)!!
        val restore = filled.templateEditRules()
        val current = restore.initial(filled.collection.name, null)
        repo.updateTemplate(filled, restore.restore(current, old.id))
        val both = repo.snapshot(id)!!
        assertEquals(2, both.fields.count { it.nameKey == "review" && !it.archived })
        assertEquals(mapOf(old.id to "Original", new.id to "New"), both.values.filterNot { it.fieldId == both.primaryField().id }.associate { it.fieldId to it.textValue })
    }

    @Test fun allSortsIncludeEmptyValuesLast() = runBlocking {
        val id = repo.createCollection("Sort", listOf(name, FieldDraft("Other", FieldType.TEXT), FieldDraft("Note", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.fields
        val a = repo.createNamedCard(id, "Alpha", mapOf(fields[1].id to FieldValue.Text("X")))
        val z = repo.createNamedCard(id, "Zulu")
        val empty = repo.createCard(id, mapOf(fields[2].id to FieldValue.Text("Missing primary and sort value")))
        val snapshot = repo.snapshot(id)!!
        assertEquals(listOf(a, z, empty), snapshot.browseWithInitialOptions(fields[0], false).cards.map { it.id })
        assertEquals(listOf(z, a, empty), snapshot.browseWithInitialOptions(fields[0], true).cards.map { it.id })
        assertEquals(listOf(a, z, empty), snapshot.browseWithInitialOptions(fields[1], false).cards.map { it.id })
        assertEquals(listOf(a, z, empty), snapshot.browseWithInitialOptions(fields[1], true).cards.map { it.id })
        assertEquals(1, snapshot.browseWithInitialOptions(fields[1]).filledIds.size)
        assertEquals(2, snapshot.browseWithInitialOptions(fields[0]).filledIds.size)
    }

    @Test fun everySelectableTypeCanStoreAndClearPrimaryValuesWithoutEmptyCards() = runBlocking {
        for (type in FieldType.selectable) {
            val id = repo.createCollection(type.name, listOf(FieldDraft("Primary", type, isPrimary = true),
                FieldDraft("Other", FieldType.TEXT)))
            val start = repo.snapshot(id)!!
            val primary = start.primaryField()
            val other = start.activeFields().last()
            val draft = CollectionRules.newId()
            val value = when (type) {
                FieldType.TEXT -> FieldValue.Text("Été")
                FieldType.LONG_TEXT -> FieldValue.Text("Line one\nLine two")
                FieldType.NUMBER -> FieldValue.Numbers(BigDecimal("12345678901234567890.25"))
                FieldType.DATE -> FieldValue.Dates(PartialDate.decodeList("2001,2024-02-29"))
                FieldType.PERIOD -> FieldValue.Periods(PartialPeriod.decodeList("2001:2004,2024-02-29:2025-03"))
                FieldType.DURATION -> FieldValue.Durations(StandaloneDuration.decodeList("::::135:,:::::0,::::135:"))
                FieldType.CHOICE -> FieldValue.Choice(start.choiceOptions.first().id)
                FieldType.TAGS -> FieldValue.Tags(listOf("Horror", "Comedy"))
                FieldType.IMAGES -> FieldValue.Images(listOf(stageSyntheticImage(images, draft)))
            }
            assertEquals(type.defaultSortDescending(), start.collection.descending)
            assertEquals(setOf(primary.id, other.id), start.cardDraft(null).keys)
            assertTrue(start.cardDraft(null).values.all { it.isEmpty() })
            assertTrue(runCatching { repo.createCard(id) }.isFailure)
            val empty = repo.createCard(id, mapOf(other.id to FieldValue.Text("Missing primary")))
            val filled = repo.createCard(id, mapOf(primary.id to value, other.id to FieldValue.Text("retained")), draft)
            val duplicate = repo.createCard(id, mapOf(primary.id to value), draft)
            images.discard(draft)
            val snapshot = repo.snapshot(id)!!
            assertEquals(3, snapshot.cards.size)
            assertEquals("", snapshot.primaryRaw(empty))
            assertEquals("Missing primary", snapshot.cardDraft(empty)[other.id])
            assertEquals(primaryEqualityKey(value), primaryEqualityKey(CardValueDraft.parse(type, snapshot.primaryRaw(filled))))
            assertEquals(1, snapshot.primaryDuplicateCount(filled, value))
            assertEquals(0, snapshot.primaryDuplicateCount(empty, null))
            assertEquals(2, snapshot.browseWithInitialOptions(primary).filledIds.size)
            for (direction in listOf(false, true)) assertEquals(empty, snapshot.browseWithInitialOptions(primary, direction).cards.last().id)
            repo.updateCard(filled, mapOf(primary.id to null))
            val cleared = repo.snapshot(id)!!
            assertEquals("", cleared.primaryRaw(filled))
            assertEquals("retained", cleared.cardDraft(filled)[other.id])
            assertEquals(duplicate, cleared.browseWithInitialOptions().cards.first().id)
            assertEquals(1, cleared.browseWithInitialOptions(primary).filledIds.size)
            repo.updateCard(empty, mapOf(primary.id to value))
            assertEquals(1, repo.snapshot(id)!!.primaryDuplicateCount(empty, value))
            repo.deleteCard(duplicate)
            assertEquals(2, repo.snapshot(id)!!.cards.size)
            repo.deleteCollection(id)
            assertTrue(db.collectionDao().values(id).isEmpty())
        }
    }

    @Test fun primarySwitchPreservesAllValuesAndReferencesAndFormerPrimaryCanBeArchivedOrDeleted() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Number", FieldType.NUMBER, sortable = false),
            FieldDraft("Rating", FieldType.CHOICE), FieldDraft("Notes", FieldType.LONG_TEXT)), 1)
        val start = repo.snapshot(id)!!
        val old = start.primaryField()
        val number = start.fields[1]; val rating = start.fields[2]; val notes = start.fields[3]
        val card = repo.createCard(id, mapOf(old.id to FieldValue.Text("Film"), number.id to FieldValue.Numbers(BigDecimal.TEN),
            rating.id to FieldValue.Choice(start.choiceOptions.first().id), notes.id to FieldValue.Text("Line 1\nLine 2")))
        repo.createCard(id, mapOf(notes.id to FieldValue.Text("Only archived content")))
        repo.setFieldArchived(id, notes.id, true)
        repo.updateAdvancedSorting(id, old.id, true, "DEFAULT", "") // Text Reverse must become Number Reverse.
        val before = repo.snapshot(id)!!
        val rules = before.templateEditRules()
        assertEquals(1, rules.stored(old.id)!!.valueCount)
        val draft = rules.initial(before.collection.name, before.collection.secondaryFieldId).selectPrimary(number.id)
        assertEquals(before, repo.snapshot(id)) // Staging is pure.
        repo.updateTemplate(before, draft)
        val switched = repo.snapshot(id)!!
        assertEquals(listOf(number.id, old.id, rating.id), switched.activeFields().map { it.id })
        assertEquals(number.id, switched.primaryField().id)
        assertEquals(number.id, switched.sortField().id)
        assertFalse(switched.collection.descending)
        assertNull(switched.collection.secondaryFieldId)
        assertEquals(before.cards, switched.cards)
        assertEquals(before.values.toSet(), switched.values.toSet())
        assertEquals(before.choiceOptions, switched.choiceOptions)
        assertEquals("Film", switched.cardDraft(card)[old.id])
        assertEquals("10", switched.primaryRaw(card))
        assertTrue(runCatching { repo.updateTemplate(before, draft) }.isFailure)
        assertEquals(switched, repo.snapshot(id))
        repo.updateAdvancedSorting(id, rating.id, false, "DEFAULT", "")
        val withSort = repo.snapshot(id)!!
        val edit = withSort.templateEditRules()
        val archive = edit.remove(edit.initial(withSort.collection.name, null).selectPrimary(rating.id), old.id, FieldRemoval.ARCHIVE)
        repo.updateTemplate(withSort, archive)
        val archived = repo.snapshot(id)!!
        assertEquals(rating.id, archived.primaryField().id)
        assertEquals(rating.id, archived.sortField().id)
        assertTrue(archived.fields.single { it.id == old.id }.archived)
        assertFalse(archived.fields.single { it.id == old.id }.isPrimary)
        assertEquals(before.values.toSet(), archived.values.toSet())
        val recovery = archived.templateEditRules()
        repo.updateTemplate(archived, recovery.restore(recovery.initial(archived.collection.name, null), old.id).selectPrimary(old.id))
        val restored = repo.snapshot(id)!!
        assertEquals(old.id, restored.primaryField().id)
        assertEquals("Film", restored.primaryRaw(card))
        assertEquals(before.values.toSet(), restored.values.toSet())
        val removal = restored.templateEditRules()
        repo.updateTemplate(restored, removal.remove(removal.initial(restored.collection.name, null).selectPrimary(number.id), old.id, FieldRemoval.DELETE))
        val deleted = repo.snapshot(id)!!
        assertTrue(deleted.fields.none { it.id == old.id })
        assertEquals(before.values.filterNot { it.fieldId == old.id }.toSet(), deleted.values.toSet())
        assertEquals(before.cards, deleted.cards)
    }

    @Test fun independentSortAndChoiceSearchSurvivePrimaryChange() = runBlocking {
        val id = repo.createCollection("Films", listOf(name, FieldDraft("Number", FieldType.NUMBER), FieldDraft("Status", FieldType.CHOICE, choiceLabels = listOf("Canceled", "Completed", "Ongoing"))))
        val start = repo.snapshot(id)!!
        val number = start.fields[1]; val status = start.fields[2]
        val completed = start.choiceOptions.single { it.label == "Completed" }.id
        repo.updateAdvancedSorting(id, status.id, true, "DEFAULT", SearchCodec.encode(mapOf(status.id to SearchCriterion.Choices(setOf(completed)))))
        val before = repo.snapshot(id)!!
        repo.updateTemplate(before, before.templateEditRules().initial(before.collection.name, null).selectPrimary(number.id))
        val saved = repo.snapshot(id)!!
        assertEquals(number.id, saved.primaryField().id)
        assertEquals(status.id, saved.sortField().id)
        assertTrue(saved.collection.descending)
        assertEquals(mapOf(status.id to SearchCriterion.Choices(setOf(completed))), saved.savedSearch())
    }


    @Test fun createRejectsEmptyValuesAndClearingLastValueDeletesCardAtomically() = runBlocking {
        val id = repo.createCollection("Nonempty", listOf(name, FieldDraft("Number", FieldType.NUMBER), FieldDraft("Date", FieldType.DATE)))
        val s = repo.snapshot(id)!!
        val p = s.primaryField().id
        val n = s.fields[1].id
        val d = s.fields[2].id
        for (values in listOf(emptyMap(), mapOf(p to null), mapOf(p to FieldValue.Text("  ")), mapOf(d to FieldValue.Dates(emptyList())))) {
            assertTrue(runCatching { repo.createCard(id, values) }.isFailure)
            assertEquals(s, repo.snapshot(id))
        }
        val card = repo.createCard(id, mapOf(n to FieldValue.Numbers(BigDecimal.ZERO)))
        assertTrue(repo.updateCard(card, mapOf(p to FieldValue.Text("Film"))))
        assertTrue(repo.updateCard(card, mapOf(p to null)))
        assertFalse(repo.updateCard(card, mapOf(n to null)))
        assertTrue(repo.snapshot(id)!!.cards.isEmpty())
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
    }

    @Test fun clearingActiveValuesKeepsArchivedOnlyCardsUntilExplicitDeletion() = runBlocking {
        val id = repo.createCollection("Archive", listOf(name, FieldDraft("Hidden", FieldType.LONG_TEXT)))
        val s = repo.snapshot(id)!!
        val p = s.primaryField().id
        val h = s.fields.last().id
        val card = repo.createCard(id, mapOf(p to FieldValue.Text("Visible"), h to FieldValue.Text("Hidden value")))
        repo.setFieldArchived(id, h, true)
        assertTrue(repo.updateCard(card, mapOf(p to null)))
        val kept = repo.snapshot(id)!!
        assertEquals(listOf(card), kept.cards.map { it.id })
        assertEquals("Hidden value", kept.values.single().textValue)
        assertTrue(kept.cardDraft(card).values.all { it.isEmpty() })
        repo.deleteCard(card)
        assertTrue(repo.snapshot(id)!!.cards.isEmpty())
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
    }

    @Test fun deletingLastValuedFieldsDeletesOnlyCardsListedBySummary() = runBlocking {
        val id = repo.createCollection("Removal", listOf(name, FieldDraft("One", FieldType.TEXT), FieldDraft("Two", FieldType.TEXT)))
        val start = repo.snapshot(id)!!
        val p = start.primaryField().id; val a = start.fields[1].id; val b = start.fields[2].id
        val onlyA = repo.createCard(id, mapOf(a to FieldValue.Text("A")))
        val both = repo.createCard(id, mapOf(a to FieldValue.Text("A"), b to FieldValue.Text("B")))
        val protected = repo.createCard(id, mapOf(p to FieldValue.Text("Keep"), a to FieldValue.Text("A")))
        val onlyB = repo.createCard(id, mapOf(b to FieldValue.Text("B")))
        repo.setFieldArchived(id, b, true)
        val s = repo.snapshot(id)!!
        val rules = s.templateEditRules()
        val initial = rules.initial(s.collection.name, null)
        val draft = rules.remove(initial, a, FieldRemoval.DELETE)
        assertEquals(setOf(onlyA), rules.cardsEmptiedByDeletion(draft))
        repo.updateTemplate(s, draft)
        assertEquals(setOf(both, protected, onlyB), repo.snapshot(id)!!.cards.map { it.id }.toSet())
        repo.deleteField(id, b)
        assertEquals(listOf(protected), repo.snapshot(id)!!.cards.map { it.id })
        assertEquals("Keep", repo.snapshot(id)!!.values.single().textValue)
    }

    @Test fun tagsPreserveCaseWithinEachFieldAndOnlySavedValuesDefineVocabulary() = runBlocking {
        val id = repo.createCollection("Tags", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
            FieldDraft("Tags", FieldType.TAGS), FieldDraft("Tags", FieldType.TAGS)))
        val start = repo.snapshot(id)!!
        val (title, first, second) = start.activeFields()
        val a = repo.createCard(id, mapOf(title.id to FieldValue.Text("A"), first.id to FieldValue.Tags(listOf(" Horror ", "Drama")), second.id to FieldValue.Tags(listOf("horror"))))
        val b = repo.createCard(id, mapOf(title.id to FieldValue.Text("B"), first.id to FieldValue.Tags(listOf("HORROR", "Science fiction"))))
        var snapshot = repo.snapshot(id)!!
        assertEquals(listOf("Drama", "HORROR", "Horror", "Science fiction"), snapshot.tagVocabulary(first.id))
        assertEquals(listOf("horror"), snapshot.tagVocabulary(second.id))
        assertEquals("HORROR\nScience fiction", snapshot.cardDraft(b)[first.id])
        assertTrue(runCatching { repo.updateCard(a, mapOf(first.id to FieldValue.Tags(listOf("Drama", "Drama")))) }.isFailure)
        assertEquals(snapshot, repo.snapshot(id))
        repo.updateCard(a, mapOf(first.id to FieldValue.Tags(listOf("Drama", "drama", "Thriller"))))
        snapshot = repo.snapshot(id)!!
        assertEquals(listOf("Drama", "drama", "HORROR", "Science fiction", "Thriller"), snapshot.tagVocabulary(first.id))
        assertEquals("Drama\ndrama\nThriller", snapshot.cardDraft(a)[first.id])
        repo.updateCard(a, mapOf(first.id to FieldValue.Tags(listOf("Drama", "Thriller"))))
        snapshot = repo.snapshot(id)!!
        assertEquals("HORROR\nScience fiction", snapshot.cardDraft(b)[first.id])
        repo.deleteCard(b)
        snapshot = repo.snapshot(id)!!
        assertEquals(listOf("Drama", "Thriller"), snapshot.tagVocabulary(first.id))
        assertEquals(listOf("horror"), snapshot.tagVocabulary(second.id))
        repo.setFieldArchived(id, first.id, true)
        assertEquals(listOf("Drama", "Thriller"), repo.snapshot(id)!!.tagVocabulary(first.id))
        repo.setFieldArchived(id, first.id, false)
        assertEquals("Drama\nThriller", repo.snapshot(id)!!.cardDraft(a)[first.id])
    }

    @Test fun tagFiltersPersistUseAnyOrAllAndPruneUnusedKeys() = runBlocking {
        val id = repo.createCollection("Filter tags", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Tags", FieldType.TAGS)))
        val (title, tags) = repo.snapshot(id)!!.activeFields()
        val a = repo.createCard(id, mapOf(title.id to FieldValue.Text("A"), tags.id to FieldValue.Tags(listOf("Horror", "Drama"))))
        val b = repo.createCard(id, mapOf(title.id to FieldValue.Text("B"), tags.id to FieldValue.Tags(listOf("Comedy"))))
        val c = repo.createCard(id, mapOf(title.id to FieldValue.Text("C")))
        val d = repo.createCard(id, mapOf(tags.id to FieldValue.Tags(listOf("Thriller"))))
        val filter = SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("Horror", "Comedy"))))
        repo.updateAdvancedSorting(id, tags.id, false, "DEFAULT", filter)
        var snapshot = repo.snapshot(id)!!
        assertEquals(filter, snapshot.collection.searchCriteria)
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        val restored = com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(profile))
        assertEquals(profile, restored)
        repo.replaceProfileWithTestBackup(restored)
        assertEquals(snapshot, repo.snapshot(id))
        assertEquals(setOf(a, b), snapshot.browseWithInitialOptions().cards.map { it.id }.toSet())
        assertEquals(listOf(a), snapshot.browseWithInitialOptions(criteria = snapshot.savedSearch() + (title.id to SearchCriterion.Text("A"))).cards.map { it.id })
        assertTrue(snapshot.sanitizedSearch(mapOf(tags.id to SearchCriterion.Tags(setOf("unknown")))).isEmpty())
        assertEquals(snapshot, repo.snapshot(id))
        repo.updateAdvancedSorting(id, tags.id, false, "DEFAULT", SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("Horror", "Drama"), true))))
        snapshot = repo.snapshot(id)!!
        assertTrue((snapshot.savedSearch().getValue(tags.id) as SearchCriterion.Tags).all)
        assertEquals(listOf(a), snapshot.browseWithInitialOptions().cards.map { it.id })
        val allProfile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        repo.replaceProfileWithTestBackup(com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(allProfile)))
        assertEquals(snapshot, repo.snapshot(id))
        repo.updateAdvancedSorting(id, tags.id, false, "DEFAULT", SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("Horror", "Comedy"), true))))
        assertTrue(repo.snapshot(id)!!.browseWithInitialOptions().cards.isEmpty())
        repo.updateCard(a, mapOf(tags.id to FieldValue.Tags(listOf("Drama"))))
        snapshot = repo.snapshot(id)!!
        assertEquals(setOf("Comedy"), (snapshot.savedSearch().getValue(tags.id) as SearchCriterion.Tags).keys)
        assertTrue((snapshot.savedSearch().getValue(tags.id) as SearchCriterion.Tags).all)
        assertEquals(listOf(b), snapshot.browseWithInitialOptions().cards.map { it.id })
        repo.deleteCard(b)
        snapshot = repo.snapshot(id)!!
        assertTrue(snapshot.savedSearch().isEmpty())
        assertEquals(setOf(a, c, d), snapshot.browseWithInitialOptions().cards.map { it.id }.toSet())
        assertEquals(c, snapshot.browseWithInitialOptions().cards.last().id)
        repo.updateAdvancedSorting(id, tags.id, true, "DEFAULT", SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("Drama")))))
        repo.setFieldArchived(id, tags.id, true)
        snapshot = repo.snapshot(id)!!
        assertTrue(snapshot.savedSearch().isEmpty())
        assertEquals(title.id, snapshot.sortField().id)
        assertTrue(snapshot.cards.any { it.id == d }) // archived tag-only card is retained
    }

    @Test fun repeatedOrderedEntriesPersistThroughEditsArchivesAndProfileReplacement() = runBlocking<Unit> {
        val id = repo.createCollection("Ordered entries", listOf(name, FieldDraft("Numbers", FieldType.NUMBER),
            FieldDraft("Dates", FieldType.DATE), FieldDraft("Periods", FieldType.PERIOD)))
        val fields = repo.snapshot(id)!!.activeFields()
        val number = fields[1].id; val date = fields[2].id; val period = fields[3].id
        val card = repo.createCard(id, mapOf(fields.first().id to FieldValue.Text("Ordered"),
            number to CardValueDraft.parse(FieldType.NUMBER, "3\n-2,5\n3"),
            date to CardValueDraft.parse(FieldType.DATE, "2025,1999,2025"),
            period to CardValueDraft.parse(FieldType.PERIOD, "2024:2025,1999:2000,2024:2025")))
        val original = repo.snapshot(id)!!
        assertEquals("3\n-2.5\n3", original.cardDraft(card)[number])
        assertEquals("2025,1999,2025", original.cardDraft(card)[date])
        assertEquals("2024:2025,1999:2000,2024:2025", original.cardDraft(card)[period])
        assertTrue(repo.updateCard(card, mapOf(number to CardValueDraft.parse(FieldType.NUMBER, "3\n3\n-2.5"))))
        assertEquals("3\n3\n-2.5", repo.snapshot(id)!!.cardDraft(card)[number])
        repo.setFieldArchived(id, date, true)
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        repo.replaceProfileWithTestBackup(profile)
        val restored = repo.snapshot(id)!!
        assertEquals("2025,1999,2025", restored.values.single { it.fieldId == date }.textValue)
        assertEquals("2024:2025,1999:2000,2024:2025", restored.cardDraft(card)[period])
        assertTrue(repo.updateCard(card, mapOf(number to FieldValue.Numbers(emptyList()), period to FieldValue.Periods(emptyList()))))
        assertNull(repo.snapshot(id)!!.values.firstOrNull { it.fieldId == number })
        assertNull(repo.snapshot(id)!!.values.firstOrNull { it.fieldId == period })
        assertEquals(1, repo.snapshot(id)!!.cards.size)
    }
    @Test fun exactFractionsPersistAndCompareWithDecimalsWithoutChangingTheirLabels() = runBlocking<Unit> {
        val id = repo.createCollection("Fractions", listOf(FieldDraft("Number", FieldType.NUMBER, isPrimary = true)))
        val field = repo.snapshot(id)!!.primaryField()
        fun value(raw: String) = CardValueDraft.parse(FieldType.NUMBER, raw)
        val fraction = repo.createCard(id, mapOf(field.id to value("2/4")))
        val decimal = repo.createCard(id, mapOf(field.id to value("0.5")))
        val half = repo.createCard(id, mapOf(field.id to value("1/2")))
        val third = repo.createCard(id, mapOf(field.id to value("1/3")))
        val below = repo.createCard(id, mapOf(field.id to value("0.3333333333333333333333333333")))
        val above = repo.createCard(id, mapOf(field.id to value("0.3333333333333333333333333334")))
        val snapshot = repo.snapshot(id)!!
        assertEquals("2/4", snapshot.primaryRaw(fraction))
        assertEquals(0, snapshot.primaryDuplicateCount(fraction, value("2/4")))
        assertEquals(1, snapshot.primaryDuplicateCount(fraction, value("1/2")))
        assertEquals(1, snapshot.primaryDuplicateCount(fraction, value("0.5")))
        assertEquals(0, snapshot.primaryDuplicateCount(fraction, value("3/6")))
        assertEquals(1, snapshot.newPrimaryDuplicateCount(fraction, value("1/2")))
        val ascending = listOf(below, third, above, fraction, half, decimal)
        assertEquals(ascending, snapshot.browseWithInitialOptions(descending = false).cards.map { it.id })
        assertEquals(ascending.reversed(), snapshot.browseWithInitialOptions(descending = true).cards.map { it.id })
        assertTrue(repo.updateCard(fraction, mapOf(field.id to value("1/2"))))
        val updated = repo.snapshot(id)!!
        assertEquals("1/2", updated.primaryRaw(fraction))
        assertEquals(1, updated.primaryDuplicateCount(fraction, value("1/2")))
        assertEquals(0, updated.newPrimaryDuplicateCount(fraction, value("1/2")))
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        repo.replaceProfileWithTestBackup(profile)
        assertSameProfileContent(profile, repo.exportProfile(profile.preferences))
        assertEquals("1/3", repo.snapshot(id)!!.primaryRaw(third))
    }

    @Test fun extendedDatesPreservePrecisionThroughStorageSortingArchivesAndBackup() = runBlocking<Unit> {
        val id = repo.createCollection("Dates", listOf(FieldDraft("Date", FieldType.DATE, isPrimary = true),
            FieldDraft("Other dates", FieldType.DATE), FieldDraft("Note", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.activeFields()
        val primary = fields[0].id; val archived = fields[1].id; val note = fields[2].id
        fun value(raw: String) = CardValueDraft.parse(FieldType.DATE, raw)
        val year = repo.createCard(id, mapOf(primary to value("2024")))
        val month = repo.createCard(id, mapOf(primary to value("@1/2/29")))
        val early = repo.createCard(id, mapOf(primary to value("@3/0/0")))
        val later = repo.createCard(id, mapOf(primary to value("@3/15/30"),
            archived to value("@5/0,@1/2/29,@5/0")))
        val second = repo.createCard(id, mapOf(primary to value("@5/0")))
        val empty = repo.createCard(id, mapOf(note to FieldValue.Text("No primary")))
        val snapshot = repo.snapshot(id)!!
        assertEquals("@1/2/29", snapshot.primaryRaw(month))
        assertEquals(listOf(year, month, early, later, second, empty), snapshot.browseWithInitialOptions(descending = false).cards.map { it.id })
        assertEquals(listOf(year, month, later, early, second, empty), snapshot.browseWithInitialOptions(descending = true).cards.map { it.id })
        assertEquals(1, snapshot.primaryDuplicateCount(null, value("@5/0")))
        assertEquals(0, snapshot.primaryDuplicateCount(null, value("@4/0/0")))
        repo.setFieldArchived(id, archived, true)
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences(use24HourClock = false))
        val decoded = com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(profile))
        assertEquals(profile, decoded)
        repo.replaceProfileWithTestBackup(decoded)
        assertEquals("@5/0,@1/2/29,@5/0", repo.snapshot(id)!!.values.single { it.fieldId == archived }.textValue)
        assertEquals("@3/15/30", repo.snapshot(id)!!.primaryRaw(later))
    }

    @Test fun arbitraryYearsSurviveRoomAndSortAcrossTheEraBoundary() = runBlocking<Unit> {
        val id = repo.createCollection("Chronology", listOf(FieldDraft("Date", FieldType.DATE, isPrimary = true)))
        val field = repo.snapshot(id)!!.primaryField()
        val values = listOf("@0/-64999999", "@0/-1", "@0/0", "1", "2017", "@0/1000000000000000000000000000000000000000")
        val ids = values.map { raw -> repo.createCard(id, mapOf(field.id to CardValueDraft.parse(FieldType.DATE, raw))) }
        val snapshot = repo.snapshot(id)!!
        assertEquals(ids, snapshot.browseWithInitialOptions(descending = false).cards.map { it.id })
        assertEquals(ids.reversed(), snapshot.browseWithInitialOptions(descending = true).cards.map { it.id })
        assertEquals(values, ids.map { snapshot.primaryRaw(it) })
        assertEquals(1, snapshot.primaryDuplicateCount(null, FieldValue.Dates(listOf(PartialDate(0)))))
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        val restored = com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(profile))
        assertEquals(profile, restored)
        repo.replaceProfileWithTestBackup(restored)
        val reopened = repo.snapshot(id)!!
        assertEquals(values, ids.map { reopened.primaryRaw(it) })
    }

    @Test fun extendedPeriodsPreserveRangesPresentDuplicatesAndArchivedValues() = runBlocking<Unit> {
        val id = repo.createCollection("Periods", listOf(FieldDraft("Period", FieldType.PERIOD, isPrimary = true),
            FieldDraft("Other periods", FieldType.PERIOD), FieldDraft("Note", FieldType.TEXT)))
        val fields = repo.snapshot(id)!!.activeFields()
        val primary = fields[0].id; val archived = fields[1].id; val note = fields[2].id
        fun value(raw: String) = CardValueDraft.parse(FieldType.PERIOD, raw)
        val bc = repo.createCard(id, mapOf(primary to value("@0/0:1")))
        val present = repo.createCard(id, mapOf(primary to value("2000:PRESENT")))
        val months = repo.createCard(id, mapOf(primary to value("@1/2/1:@1/3")))
        val wrapped = "@3/23/0:@3/2/0"
        val times = repo.createCard(id, mapOf(primary to value(wrapped), archived to value("2000:PRESENT,$wrapped,2000:PRESENT")))
        val seconds = repo.createCard(id, mapOf(primary to value("@5/59:@5/0")))
        val empty = repo.createCard(id, mapOf(note to FieldValue.Text("No primary")))
        val snapshot = repo.snapshot(id)!!
        assertEquals(listOf(bc, present, months, times, seconds, empty), snapshot.browseWithInitialOptions(descending = false).cards.map { it.id })
        assertEquals(listOf(present, bc, months, times, seconds, empty), snapshot.browseWithInitialOptions(descending = true).cards.map { it.id })
        assertEquals(1, snapshot.primaryDuplicateCount(null, value("2000:PRESENT")))
        assertEquals(0, snapshot.newPrimaryDuplicateCount(present, value("2000:PRESENT")))
        assertEquals(0, snapshot.primaryDuplicateCount(null, value("2000:2026")))
        repo.setFieldArchived(id, archived, true)
        assertTrue(repo.updateCard(times, mapOf(primary to null)))
        val archivedOnly = repo.snapshot(id)!!
        assertTrue(archivedOnly.cards.any { it.id == times })
        assertEquals("2000:PRESENT,$wrapped,2000:PRESENT", archivedOnly.values.single { it.cardId == times }.textValue)
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences(use24HourClock = false))
        val decoded = com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(profile))
        assertEquals(profile, decoded)
        repo.replaceProfileWithTestBackup(decoded)
        repo.setFieldArchived(id, archived, false)
        val restored = repo.snapshot(id)!!
        assertEquals("2000:PRESENT,$wrapped,2000:PRESENT", restored.cardDraft(times)[archived])
        assertEquals("2000:PRESENT", restored.primaryRaw(present))
    }

    @Test fun standaloneDurationsPreserveRepresentationAcrossSortingArchivesAndBackup() = runBlocking<Unit> {
        val id = repo.createCollection("Durations", listOf(FieldDraft("Duration", FieldType.DURATION, isPrimary = true),
            FieldDraft("Other durations", FieldType.DURATION), FieldDraft("Note", FieldType.TEXT)), secondaryFieldIndex = 1)
        val fields = repo.snapshot(id)!!.activeFields()
        val primary = fields[0].id; val archived = fields[1].id; val note = fields[2].id
        fun value(raw: String) = CardValueDraft.parse(FieldType.DURATION, raw)
        val repeated = "::::90:,:::::0,::::90:"
        val a = repo.createCard(id, mapOf(primary to value("::::90:"), archived to value(repeated)))
        val b = repo.createCard(id, mapOf(primary to value(":::1:30:")))
        val c = repo.createCard(id, mapOf(primary to value(":::::0")))
        val missing = repo.createCard(id, mapOf(note to FieldValue.Text("No primary")))
        val snapshot = repo.snapshot(id)!!
        assertEquals(setOf(a, b), snapshot.browseWithInitialOptions().cards.take(2).map { it.id }.toSet())
        assertEquals(listOf(c, missing), snapshot.browseWithInitialOptions().cards.takeLast(2).map { it.id })
        assertEquals(c, snapshot.browseWithInitialOptions(descending = false).cards.first().id)
        assertEquals(missing, snapshot.browseWithInitialOptions(descending = false).cards.last().id)
        assertEquals(1, snapshot.primaryDuplicateCount(null, value("::::90:")))
        assertEquals(1, snapshot.primaryDuplicateCount(null, value(":::1:30:")))
        assertEquals(0, snapshot.newPrimaryDuplicateCount(a, value("::::90:")))
        assertEquals(1, snapshot.newPrimaryDuplicateCount(a, value(":::1:30:")))
        assertEquals(repeated, snapshot.cardDraft(a)[archived])
        assertTrue(runCatching { repo.updateCard(a, mapOf(note to value(":::::1"))) }.isFailure)
        assertEquals(snapshot, repo.snapshot(id))
        repo.setFieldArchived(id, archived, true)
        assertTrue(repo.updateCard(a, mapOf(primary to FieldValue.Durations(emptyList()))))
        assertEquals(repeated, repo.snapshot(id)!!.values.single { it.cardId == a }.textValue)
        val profile = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
        val decoded = com.valenting.ratinglist.data.backup.ProfileBackupCodec.decode(
            com.valenting.ratinglist.data.backup.ProfileBackupCodec.encode(profile))
        assertEquals(profile, decoded)
        repo.replaceProfileWithTestBackup(decoded)
        repo.setFieldArchived(id, archived, false)
        assertEquals(repeated, repo.snapshot(id)!!.cardDraft(a)[archived])
        assertEquals(":::1:30:", repo.snapshot(id)!!.primaryRaw(b))
    }

    @Test fun advancedSearchRetainsValidCriteriaAndPrunesUnusedTags() = runBlocking<Unit> {
        val id = repo.createCollection("Search", listOf(name, FieldDraft("Tags", FieldType.TAGS), FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("S", "A", "B"))))
        val s = repo.snapshot(id)!!
        val primary = s.primaryField()
        val tags = s.fields.single { it.type == "TAGS" }
        val choice = s.fields.single { it.type == "CHOICE" }
        val options = s.choiceOptions.sortedBy { it.position }
        val a = repo.createNamedCard(id, "First", mapOf(tags.id to FieldValue.Tags(listOf("Unique", "Comedy")), choice.id to FieldValue.Choice(options.first().id)))
        val b = repo.createNamedCard(id, "Second", mapOf(tags.id to FieldValue.Tags(listOf("Comedy")), choice.id to FieldValue.Choice(options.last().id)))
        val criteria = mapOf(tags.id to SearchCriterion.Tags(setOf("Unique", "Comedy")), choice.id to SearchCriterion.Choices(setOf(options.first().id, options.last().id)))
        repo.updateSearch(id, SearchCodec.encode(criteria))
        repo.updateAdvancedSorting(id, ADDED_SORT, false, "DEFAULT")
        assertEquals(criteria, repo.snapshot(id)!!.savedSearch())
        repo.deleteCard(a)
        val after = repo.snapshot(id)!!
        assertEquals(criteria + (tags.id to SearchCriterion.Tags(setOf("Comedy"))), after.savedSearch())
        val c = repo.createNamedCard(id, "Third")
        assertTrue(requireNotNull(repo.snapshot(id)!!.cards.single { it.id == c }.addedAt) > requireNotNull(after.cards.single { it.id == b }.addedAt))
        repo.setFieldArchived(id, tags.id, true)
        assertEquals(mapOf(choice.id to criteria.getValue(choice.id)), repo.snapshot(id)!!.savedSearch())
        repo.updateSearch(id, SearchCodec.encode(mapOf(primary.id to SearchCriterion.Text("Second"))))
        repo.updateAdvancedSorting(id, primary.id, false, "DEFAULT")
        assertTrue(repo.snapshot(id)!!.savedSearch().isEmpty())
    }

    @Test fun bulkDeletionIsScopedAtomicAndPrunesSearch() = runBlocking<Unit> {
        val id = repo.createCollection("Selection", listOf(name, FieldDraft("Tags", FieldType.TAGS)))
        val tags = repo.snapshot(id)!!.fields.single { it.type == "TAGS" }
        val a = repo.createNamedCard(id, "A", mapOf(tags.id to FieldValue.Tags(listOf("Unique"))))
        val b = repo.createNamedCard(id, "B")
        val c = repo.createNamedCard(id, "C", mapOf(tags.id to FieldValue.Tags(listOf("Keep"))))
        val other = repo.createCollection("Other", listOf(name))
        val foreign = repo.createNamedCard(other, "Foreign")
        repo.updateSearch(id, SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("Unique", "Keep")))))
        val before = repo.snapshot(id)!!
        assertTrue(runCatching { repo.deleteCards(id, setOf(a, foreign)) }.isFailure)
        assertTrue(runCatching { repo.deleteCards(id, setOf(a, "missing")) }.isFailure)
        assertEquals(before, repo.snapshot(id))
        repo.deleteCards(id, setOf(a, b))
        val after = repo.snapshot(id)!!
        assertEquals(listOf(c), after.cards.map { it.id })
        assertTrue(after.values.all { it.cardId == c })
        assertEquals(mapOf(tags.id to SearchCriterion.Tags(setOf("Keep"))), after.savedSearch())
        assertEquals(listOf(foreign), repo.snapshot(other)!!.cards.map { it.id })
    }

    @Test fun hiddenCollectionsPreserveOrderDuringNormalReorderingAndArchives() = runBlocking<Unit> {
        val first = repo.createCollection("First", listOf(name))
        val hidden = repo.createCollection("Secret", listOf(name), hidden = true)
        val second = repo.createCollection("Second", listOf(name))
        val card = repo.createNamedCard(hidden, "Secret card")
        val original = repo.snapshot(hidden)!!
        assertTrue(repo.collections.first().single { it.id == hidden }.hidden)
        repo.reorderCollections(listOf(first, second), listOf(second, first), includeHidden = false)
        assertEquals(listOf(second, hidden, first), repo.collections.first().map { it.id })
        assertEquals(original, repo.snapshot(hidden))
        assertTrue(runCatching { repo.reorderCollections(listOf(second, hidden, first), listOf(first, hidden, second), includeHidden = false) }.isFailure)
        repo.reorderCollections(listOf(second, hidden, first), listOf(hidden, first, second))
        assertEquals(listOf(hidden, first, second), repo.collections.first().map { it.id })
        repo.setCollectionArchived(hidden, true)
        assertTrue(repo.snapshot(hidden)!!.collection.hidden)
        repo.restoreArchivedCollection(hidden)
        val restored = repo.snapshot(hidden)!!
        assertTrue(restored.collection.hidden)
        assertEquals(card, restored.cards.single().id)
        assertEquals(listOf(first, second, hidden), repo.collections.first().map { it.id })
    }

    @Test fun visibilityChangesCommitImmediatelyWithoutChangingOtherContentOrOrder() = runBlocking<Unit> {
        val first = repo.createCollection("First", listOf(name))
        val second = repo.createCollection("Second", listOf(name), hidden = true)
        val card = repo.createNamedCard(first, "Keep this card")
        val original = repo.snapshot(first)!!
        val originalSecond = repo.snapshot(second)!!
        val before = repo.initializeProfileState()
        repo.setCollectionHidden(first, true)
        val hiddenState = repo.initializeProfileState()
        assertEquals(before.revision + 1, hiddenState.revision)
        assertEquals(original.copy(collection = original.collection.copy(hidden = true)), repo.snapshot(first))
        assertEquals(originalSecond, repo.snapshot(second))
        assertEquals(listOf(first, second), repo.collections.first().map { it.id })
        assertTrue(repo.collections.first().all { it.hidden })
        repo.setCollectionHidden(first, true)
        assertEquals(hiddenState, repo.initializeProfileState())
        repo.setCollectionHidden(second, false)
        repo.setCollectionHidden(first, false)
        assertEquals(hiddenState.revision + 2, repo.initializeProfileState().revision)
        assertEquals(original, repo.snapshot(first))
        assertEquals(originalSecond.copy(collection = originalSecond.collection.copy(hidden = false)), repo.snapshot(second))
        assertEquals(card, repo.snapshot(first)!!.cards.single().id)
        repo.setCollectionArchived(second, true)
        val archivedState = repo.initializeProfileState()
        val archived = repo.snapshot(second)!!
        assertTrue(runCatching { repo.setCollectionHidden(second, true) }.isFailure)
        assertTrue(runCatching { repo.setCollectionHidden("missing", true) }.isFailure)
        assertEquals(archivedState, repo.initializeProfileState())
        assertEquals(archived, repo.snapshot(second))
        repo.restoreArchivedCollection(second)
        assertFalse(repo.snapshot(second)!!.collection.hidden)
    }

}
