package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules
import org.junit.Assert.*
import org.junit.Test

class SyncDependencyReviewTest {
    private val base = syncCollection()
    private val title = base.fields[0].id
    private val notes = base.fields[1].id
    private val card = base.cards.single().id
    private val scope = SyncScope(syncId(1), syncId(2))
    private fun conflict(before: CollectionSnapshot, vararg branches: CollectionSnapshot): SyncPlan.Conflicted {
        val root = SyncCommit.create(scope, emptyList(), shared(before))
        val edits = branches.map { SyncCommit.create(scope, listOf(root.id), shared(it)) }
        return SyncHistory.plan(scope, listOf(root) + edits) as SyncPlan.Conflicted
    }
    private fun resolve(plan: SyncPlan.Conflicted, keep: Boolean): CollectionSnapshot {
        val item = plan.reviewItems()!!.single()
        val chosen = item.alternatives.single { (it.display.structure != null) == keep }
        return (SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(item.conflict to chosen.inputIndex)) as SyncMergeResult.Merged).content.collections.single()
    }
    private fun CollectionSnapshot.removeField(id: String) = copy(collection = collection.copy(
        secondaryFieldId = collection.secondaryFieldId?.takeUnless { it == id }),
        fields = fields.filter { it.id != id }.sortedBy { it.position }.mapIndexed { i, f -> f.copy(position = i) },
        values = values.filter { it.fieldId != id }, choiceOptions = choiceOptions.filter { it.fieldId != id })

    @Test fun fieldDependencyChoicesRetainIndependentCardAndTemplateChanges() {
        val extra = FieldEntity(syncId(300), base.collection.id, "Extra", "extra", "TEXT", 2, true)
        val before = base.copy(fields = base.fields + extra, collection = base.collection.copy(secondaryFieldId = notes))
        val removed = before.removeField(notes).text(title, "Independent title").copy(fields = before.removeField(notes).fields.map {
            if (it.id == extra.id) it.copy(name = "Renamed extra", nameKey = "renamed extra") else it
        })
        val edited = before.text(notes, "Edited notes").rename("New collection name")
        val plan = conflict(before, removed, edited)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.FIELD, item.conflict.target)
        assertEquals(notes, item.before.structure!!.dependencyFieldId)
        for (keep in listOf(false, true)) {
            val result = resolve(plan, keep)
            assertEquals("Independent title", result.values.single { it.fieldId == title }.textValue)
            assertEquals("New collection name", result.collection.name)
            assertEquals("Renamed extra", result.fields.single { it.id == extra.id }.name)
            assertEquals(if (keep) notes else null, result.collection.secondaryFieldId)
            assertEquals(keep, result.fields.any { it.id == notes })
            assertEquals(if (keep) "Edited notes" else null, result.values.singleOrNull { it.fieldId == notes }?.textValue)
            assertEquals(if (keep) 2 else 1, result.fields.single { it.id == extra.id }.position)
        }
        assertEquals(plan.reviewItems(), conflict(before, edited, removed).reviewItems())
    }

    @Test fun deletingChoiceFieldVersusAddingOptionIsAWholeFieldDecision() {
        val field = base.fields[1].copy(type = "CHOICE")
        val one = ChoiceOptionEntity(syncId(301), notes, "A", "a", 0)
        val two = ChoiceOptionEntity(syncId(302), notes, "B", "b", 1)
        val before = base.copy(fields = listOf(base.fields.first(), field), choiceOptions = listOf(one),
            values = base.values.map { if (it.fieldId == notes) it.copy(textValue = null, choiceOptionId = one.id) else it })
        val edited = before.copy(choiceOptions = listOf(one, two))
        val plan = conflict(before, before.removeField(notes), edited)
        assertEquals(SyncTarget.FIELD, plan.reviewItems()!!.single().conflict.target)
        assertEquals(setOf(one.id, two.id), resolve(plan, true).choiceOptions.map { it.id }.toSet())
        assertTrue(resolve(plan, false).choiceOptions.isEmpty())
    }

    @Test fun fieldDependencyIncludesNewCardValueAndOriginalImageWithoutDroppingNewCard() {
        val hash = "a".repeat(64); val addedHash = "b".repeat(64)
        val image = base.fields[1].copy(type = "IMAGES", archived = true)
        val before = base.copy(fields = listOf(base.fields.first(), image), values = base.values.map {
            if (it.fieldId == notes) it.copy(textValue = hash) else it })
        val added = CardEntity(syncId(700), base.collection.id)
        val edited = before.copy(cards = before.cards + added, values = before.values + listOf(
            FieldValueEntity(added.id, title, base.collection.id, textValue = "New card"),
            FieldValueEntity(added.id, notes, base.collection.id, textValue = addedHash)))
        val plan = conflict(before, before.removeField(notes), edited)
        val item = plan.reviewItems()!!.single()
        val kept = item.alternatives.single { it.display.structure != null }.display.structure!!
        assertEquals(setOf(hash, addedHash), kept.imageHashes)
        assertTrue(kept.snapshot.fields.single { it.id == notes }.archived)
        for (keep in listOf(false, true)) {
            val result = resolve(plan, keep)
            assertEquals(setOf(card, added.id), result.cards.map { it.id }.toSet())
            assertEquals(if (keep) setOf(hash, addedHash) else emptySet<String>(), shared(result).imageHashes)
        }
    }

    @Test fun fieldDependencyBlocksEmptyCardsMultipleSurvivorsAndUnrelatedConflicts() {
        val removed = base.removeField(notes)
        val added = CardEntity(syncId(701), base.collection.id)
        val onlyNote = base.copy(cards = base.cards + added, values = base.values + FieldValueEntity(added.id, notes, base.collection.id, textValue = "Only value"))
        assertNull(conflict(base, removed, onlyNote).reviewItems())
        assertNull(conflict(base, removed, base.text(notes, "A"), base.text(notes, "B")).reviewItems())
        assertNull(conflict(base, removed.text(title, "A"), base.text(notes, "Edited").text(title, "B")).reviewItems())
    }

    private val rating = base.fields[1].copy(type = "CHOICE", name = "Rating", nameKey = "rating")
    private val a = ChoiceOptionEntity(syncId(501), notes, "A", "a", 0)
    private val b = ChoiceOptionEntity(syncId(502), notes, "B", "b", 1)
    private val c = ChoiceOptionEntity(syncId(503), notes, "C", "c", 2)
    private fun choices(option: String?): CollectionSnapshot = base.copy(fields = listOf(base.fields.first(), rating),
        choiceOptions = listOf(a,b,c), values = base.values.filter { it.fieldId != notes } + listOfNotNull(option?.let {
            FieldValueEntity(card, notes, base.collection.id, choiceOptionId = it)
        }))
    private fun CollectionSnapshot.removeOption(): CollectionSnapshot = copy(choiceOptions = choiceOptions.filter { it.id != a.id }
        .sortedBy { it.position }.mapIndexed { i, o -> o.copy(position = i) }, values = values.filter { it.choiceOptionId != a.id })

    @Test fun optionDependencyKeepsOrRemovesNewSelectionAndPreservesPreviousOtherOption() {
        for (initial in listOf(null, b.id)) {
            val before = choices(initial)
            val deleted = before.removeOption().text(title, "Independent title")
            val selected = choices(a.id).rename("Updated films")
            val plan = conflict(before, deleted, selected)
            val item = plan.reviewItems()!!.single()
            assertEquals(SyncTarget.OPTION, item.conflict.target)
            assertEquals(a.id, item.before.structure!!.dependencyOptionId)
            for (keep in listOf(false, true)) {
                val result = resolve(plan, keep)
                assertEquals("Independent title", result.values.single { it.fieldId == title }.textValue)
                assertEquals("Updated films", result.collection.name)
                assertEquals(if (keep) a.id else initial, result.values.singleOrNull { it.fieldId == notes }?.choiceOptionId)
                assertEquals(if (keep) listOf(a.id,b.id,c.id) else listOf(b.id,c.id), result.choiceOptions.sortedBy { it.position }.map { it.id })
            }
        }
    }

    @Test fun optionDependencyRetainsRenameAndOtherOptionLabelEdits() {
        val before = choices(a.id)
        val deleted = before.removeOption().copy(choiceOptions = before.removeOption().choiceOptions.map {
            if (it.id == b.id) it.copy(label = "Great", labelKey = "great") else it
        })
        val renamed = before.copy(choiceOptions = before.choiceOptions.map { if (it.id == a.id) it.copy(label = "Top", labelKey = "top") else it })
        val plan = conflict(before, deleted, renamed)
        assertEquals("Top", resolve(plan, true).choiceOptions.single { it.id == a.id }.label)
        for (keep in listOf(false, true)) assertEquals("Great", resolve(plan, keep).choiceOptions.single { it.id == b.id }.label)
        assertNull(resolve(plan, false).values.singleOrNull { it.fieldId == notes })
    }

    @Test fun optionDependencyDoesNotEraseIndependentReassignmentOrGuessCompetingScaleOrder() {
        val before = choices(a.id)
        val deleted = before.removeOption().copy(values = before.removeOption().values + FieldValueEntity(card, notes, base.collection.id, choiceOptionId = c.id))
        val renamed = before.copy(choiceOptions = before.choiceOptions.map { if (it.id == a.id) it.copy(label = "Top", labelKey = "top") else it })
        assertNull(conflict(before, deleted, renamed).reviewItems())
        val reordered = renamed.copy(choiceOptions = listOf(c.copy(position = 0), b, renamed.choiceOptions.first().copy(position = 2)))
        assertNull(conflict(before, before.removeOption(), reordered).reviewItems())
    }

    @Test fun dependencySelectionCannotChooseUnchangedThirdBranchOrFabricatedScope() {
        val plan = conflict(base, base.removeField(notes), base.text(notes, "Edited"), base.rename("Unchanged field"))
        val item = plan.reviewItems()!!.single()
        val unchanged = plan.tips.indexOfFirst { it.content == shared(base.rename("Unchanged field")) }
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(item.conflict to unchanged)) }.exceptionOrNull() is SyncResolutionInvalid)
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(item.conflict.copy(fieldId = title) to item.alternatives.first().inputIndex)) }.exceptionOrNull() is SyncResolutionInvalid)
    }
}
