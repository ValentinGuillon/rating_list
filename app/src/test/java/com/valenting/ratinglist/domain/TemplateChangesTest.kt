package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class TemplateChangesTest {
    private val scale = ChoiceScaleEdit(listOf(ChoiceOption("a", "A"), ChoiceOption("b", "B"), ChoiceOption("c", "C")))
    private val primary = StoredTemplateField(CreationField("p", "Name", primary = true), false, 4)
    private val number = StoredTemplateField(CreationField("n", "Score", FieldType.NUMBER, sortable = false), false, 2)
    private val duplicate = StoredTemplateField(CreationField("d", "Score", FieldType.NUMBER), false, 3)
    private val rating = StoredTemplateField(CreationField("r", "Rating", FieldType.CHOICE,
        choiceLabels = scale.options.map { it.label }, choiceEdit = scale), false)
    private val archived = StoredTemplateField(CreationField("old", "Notes", FieldType.LONG_TEXT), true, 5)
    private val rules = TemplateEditRules(listOf(primary, number, duplicate, rating, archived))
    private val initial = rules.initial("Films", "n")
    private fun changes(draft: TemplateCreationDraft) = rules.changes(initial, draft)

    @Test fun noNetChangesIgnoreTransientActionsAndNormalizedWhitespace() {
        assertTrue(changes(initial).isEmpty())
        val added = initial.add()
        assertTrue(changes(added.remove(added.fields.last().id)).isEmpty())
        val restored = rules.restore(initial, "old")
        assertTrue(changes(rules.remove(restored, "old", FieldRemoval.ARCHIVE)).isEmpty())
        val readded = rules.restore(rules.remove(initial, "r", FieldRemoval.ARCHIVE), "r")
        assertTrue(changes(readded).isEmpty())
        val normalized = initial.copy(name = " Films ").replace(number.field.copy(name = " Score "))
        assertTrue(changes(normalized).isEmpty())
        val changed = initial.selectPrimary("d").selectPrimary("p").move("d", 1)
        assertEquals(initial, changed)
        assertTrue(changes(changed).isEmpty())
    }

    @Test fun renamesAndSortableChangesUseIdsAndPositionsEvenWithDuplicates() {
        val draft = initial.copy(name = "Cinema").replace(number.field.copy(name = "Result", sortable = true))
        val result = changes(draft)
        assertEquals(3, result.size)
        assertEquals(TemplateChange.CollectionRenamed("Films", "Cinema"), result.filterIsInstance<TemplateChange.CollectionRenamed>().single())
        val rename = result.filterIsInstance<TemplateChange.FieldRenamed>().single()
        assertEquals("n", rename.before.id)
        assertEquals("Score", rename.before.name)
        assertEquals("Result", rename.after.name)
        assertEquals(2, rename.after.position)
        assertEquals("n", result.filterIsInstance<TemplateChange.SortableChanged>().single().field.id)
        assertTrue(result.all { it.category == TemplateChangeCategory.MODIFIED })
    }

    @Test fun primaryPromotionReportsRolesSortableAndOrder() {
        val result = changes(initial.selectPrimary("n"))
        val roles = result.filterIsInstance<TemplateChange.RoleChanged>()
        assertEquals(2, roles.size)
        assertEquals("p", roles.single { it.role == TemplateFieldRole.PRIMARY }.before?.id)
        assertEquals("n", roles.single { it.role == TemplateFieldRole.PRIMARY }.after?.id)
        assertNull(roles.single { it.role == TemplateFieldRole.SECONDARY }.after)
        assertEquals(true, result.filterIsInstance<TemplateChange.SortableChanged>().single().after)
        val order = result.filterIsInstance<TemplateChange.FieldOrderChanged>().single()
        assertEquals(listOf("p", "n", "d", "r"), order.before.map { it.id })
        assertEquals(listOf("n", "p", "d", "r"), order.after.map { it.id })
    }

    @Test fun removingAndRestoringDistinguishArchiveDeleteAndUsage() {
        val draft = rules.restore(rules.remove(rules.remove(initial, "n", FieldRemoval.ARCHIVE), "d", FieldRemoval.DELETE), "old")
        val result = changes(draft)
        val removals = result.filterIsInstance<TemplateChange.FieldRemoved>()
        assertEquals(2, removals.size)
        assertEquals(FieldRemoval.ARCHIVE, removals.single { it.field.id == "n" }.action)
        assertEquals(2, removals.single { it.field.id == "n" }.valueCount)
        assertEquals(FieldRemoval.DELETE, removals.single { it.field.id == "d" }.action)
        assertEquals(3, removals.single { it.field.id == "d" }.valueCount)
        assertEquals(5, result.filterIsInstance<TemplateChange.FieldRestored>().single().valueCount)
        assertTrue(result.none { it is TemplateChange.FieldOrderChanged })
        val deletedArchive = changes(rules.deleteArchived(initial, "old")).single() as TemplateChange.FieldRemoved
        assertTrue(deletedArchive.wasArchived)
        assertEquals(5, deletedArchive.valueCount)
    }

    @Test fun formerPrimaryCanBeRemovedAndNewPrimaryAddedWithoutFalseReorders() {
        val added = initial.copy(fields = initial.fields + CreationField("new", "Date", FieldType.DATE, sortable = false))
        val draft = rules.remove(added.selectPrimary("new"), "p", FieldRemoval.ARCHIVE)
        val result = changes(draft)
        val addition = result.filterIsInstance<TemplateChange.FieldAdded>().single()
        assertEquals("new", addition.field.id)
        assertEquals(1, addition.field.position)
        assertTrue(addition.sortable)
        assertEquals(4, result.filterIsInstance<TemplateChange.FieldRemoved>().single().valueCount)
        assertTrue(result.none { it is TemplateChange.FieldOrderChanged })
        assertEquals(TemplateChangeCategory.ADDED, result.first().category)
    }

    @Test fun choiceChangesCompareStableOptionsAndIgnoreTransientEdits() {
        val options = listOf(ChoiceOption("b", "Good"), ChoiceOption("a", "A"), ChoiceOption("x", "New"))
        val draft = initial.replace(rating.field.copy(choiceEdit = ChoiceScaleEdit(options, mapOf("c" to null))))
        val result = changes(draft)
        assertEquals(4, result.size)
        assertEquals("x", result.filterIsInstance<TemplateChange.ChoiceAdded>().single().option.id)
        assertEquals("c", result.filterIsInstance<TemplateChange.ChoiceRemoved>().single().option.id)
        assertEquals(0, result.filterIsInstance<TemplateChange.ChoiceRemoved>().single().valueCount)
        assertEquals("Good", result.filterIsInstance<TemplateChange.ChoiceRenamed>().single().after.label)
        assertEquals(listOf("b", "a"), result.filterIsInstance<TemplateChange.ChoiceOrderChanged>().single().after.map { it.id })
        val added = scale.copy(options = scale.options + ChoiceOption("temporary", "D"))
        val reverted = added.remove("temporary", null, scale.options.map { it.id }.toSet())
        assertTrue(changes(initial.replace(rating.field.copy(choiceEdit = reverted))).isEmpty())
        val newScale = CreationField("new", "Rating", FieldType.CHOICE, choiceLabels = listOf("Yes", "No"))
        assertEquals(listOf("Yes", "No"), (changes(initial.copy(fields = initial.fields + newScale)).single() as TemplateChange.FieldAdded).choices)
    }

    @Test fun restoringAnArchivedMatchUsesItsIdentityNotTheTemporaryNewRow() {
        val added = initial.copy(fields = initial.fields + CreationField("temp", "Notes"))
        val restored = rules.restoreInto(added, "temp", "old")
        val result = changes(restored)
        assertEquals(TemplateChange.FieldRestored(TemplateFieldRef("old", "Notes", FieldType.LONG_TEXT, 5), 5), result.single())
        assertTrue(changes(initial.copy(fields = initial.fields + CreationField("other", "Notes"))).single() is TemplateChange.FieldAdded)
    }

    @Test fun removingLastValuesReportsEachEmptiedCardOnceIncludingArchives() {
        val rules = TemplateEditRules(listOf(primary, number, duplicate, rating, archived), mapOf(
            "lost-one" to setOf("n"), "lost-two" to setOf("n", "d"), "protected" to setOf("n", "old"),
            "archive-only" to setOf("old"), "primary-only" to setOf("p")))
        val initial = rules.initial("Films", "n")
        val deleted = rules.remove(rules.remove(initial, "n", FieldRemoval.DELETE), "d", FieldRemoval.DELETE)
        assertEquals(setOf("lost-one", "lost-two"), rules.cardsEmptiedByDeletion(deleted))
        assertEquals(2, rules.changes(initial, deleted).filterIsInstance<TemplateChange.CardsEmptied>().single().count)
        val archivedDraft = rules.remove(initial, "n", FieldRemoval.ARCHIVE)
        assertTrue(rules.cardsEmptiedByDeletion(archivedDraft).isEmpty())
        val alsoDeleteArchive = rules.deleteArchived(deleted, "old")
        assertEquals(setOf("lost-one", "lost-two", "protected", "archive-only"), rules.cardsEmptiedByDeletion(alsoDeleteArchive))
    }

    @Test fun onlyDeliberatelyMovedFieldIsHighlightedAcrossTenDisplacedFields() {
        val ids = (1..15).map { "field-$it" }
        val rows = ids.mapIndexed { i, id -> StoredTemplateField(CreationField(id, "Field $i", primary = i == 0), false) }
        val rules = TemplateEditRules(rows)
        val initial = rules.initial("Collection", null)
        var draft = initial
        var trace = emptyList<String>()
        repeat(10) {
            val next = draft.move(ids.last(), -1)
            trace = recordFieldMove(trace, draft.fields.map { it.id }, next.fields.map { it.id }, ids.last())
            draft = next
        }
        val change = rules.changes(initial, draft, trace).filterIsInstance<TemplateChange.FieldOrderChanged>().single()
        assertEquals(setOf(ids.last()), change.movedIds)
        assertEquals(5, change.after.single { it.id == ids.last() }.position)
        val view = rules.comparison(initial, draft, rules.changes(initial, draft, trace))
        val comparisonRows = view.activeRows
        assertEquals(view.before, comparisonRows.mapNotNull { it.before })
        assertEquals(view.after, comparisonRows.mapNotNull { it.after })
        assertEquals(16, comparisonRows.size)
        assertEquals(listOf("split-after-field-15", "split-before-field-15"),
            comparisonRows.filter { it.split }.map { it.key })
        assertEquals(5, comparisonRows[4].after?.field?.position)
        assertNull(comparisonRows[4].before)
        assertEquals(15, comparisonRows.last().before?.field?.position)
        assertNull(comparisonRows.last().after)
        assertTrue(comparisonRows.filterNot { it.split }.all { it.before?.category == null && it.after?.category == null })
        repeat(10) {
            val next = draft.move(ids.last(), 1)
            trace = recordFieldMove(trace, draft.fields.map { it.id }, next.fields.map { it.id }, ids.last())
            draft = next
        }
        assertTrue(rules.changes(initial, draft, trace).isEmpty())
    }

    @Test fun moveAttributionHandlesUndoOtherMovesAndArchiveRestorationWithoutGuessing() {
        val original = listOf("p", "a", "b", "c", "d")
        val swapped = listOf("p", "b", "a", "c", "d")
        val aMoved = recordFieldMove(emptyList(), original, swapped, "a")
        val bMoved = recordFieldMove(emptyList(), original, swapped, "b")
        assertEquals(setOf("a"), attributedFieldMoves(original, swapped, aMoved))
        assertEquals(setOf("b"), attributedFieldMoves(original, swapped, bMoved))
        val undo = recordFieldMove(aMoved, swapped, original, "a")
        val final = listOf("p", "a", "b", "d", "c")
        val trace = recordFieldMove(undo, original, final, "d")
        assertEquals(setOf("d"), attributedFieldMoves(original, final, trace))
        val removed = listOf("p", "b", "c", "d")
        val restored = listOf("p", "b", "c", "d", "a")
        val afterRemoval = recordFieldMove(aMoved, swapped, removed)
        val afterRestore = recordFieldMove(afterRemoval, removed, restored)
        assertTrue(attributedFieldMoves(original, restored, afterRestore).isEmpty())
        val promoted = initial.selectPrimary("d")
        val promotion = recordFieldMove(emptyList(), initial.fields.map { it.id }, promoted.fields.map { it.id }, "d")
        assertEquals(setOf("d"), rules.changes(initial, promoted, promotion).filterIsInstance<TemplateChange.FieldOrderChanged>().single().movedIds)
    }

    @Test fun comparisonShowsCompleteStatesAndAnnotatesOnlyActualChangesById() {
        val moved = initial.move("r", -2)
        val trace = recordFieldMove(emptyList(), initial.fields.map { it.id }, moved.fields.map { it.id }, "r")
        val draft = rules.remove(moved, "d", FieldRemoval.ARCHIVE).let { next ->
            next.copy(name = "Cinema", fields = next.fields + CreationField("new", "Country"))
                .replace(number.field.copy(name = "Result", sortable = true))
        }
        val comparison = rules.comparison(initial, draft, rules.changes(initial, draft, trace))
        assertEquals(listOf("p", "n", "d", "r"), comparison.before.map { it.field.id })
        assertEquals(listOf("p", "r", "n", "new"), comparison.after.map { it.field.id })
        assertEquals(listOf(null, TemplateChangeCategory.MODIFIED, TemplateChangeCategory.REMOVED, TemplateChangeCategory.MODIFIED),
            comparison.before.map { it.category })
        assertEquals(listOf(null, TemplateChangeCategory.MODIFIED, TemplateChangeCategory.MODIFIED, TemplateChangeCategory.ADDED),
            comparison.after.map { it.category })
        assertEquals(2, comparison.before.last().movedCounterpartPosition)
        assertEquals(4, comparison.after[1].movedCounterpartPosition)
        assertNull(comparison.after[2].movedCounterpartPosition)
        assertEquals("Score", comparison.after[2].renamedCounterpart?.name)
        assertEquals(false, comparison.before[1].sortable)
        assertEquals(true, comparison.after[2].sortable)
        assertEquals(3, comparison.before[2].removal?.valueCount)
        assertEquals(FieldRemoval.ARCHIVE, comparison.before[2].removal?.action)
        assertTrue(comparison.deletedArchivedFields.isEmpty())
        assertEquals(1, comparison.activeRows.count { it.id == "d" })
        assertEquals(TemplateChange.CollectionRenamed("Films", "Cinema"), comparison.collectionRename)
    }

    @Test fun comparisonDoesNotHighlightDisplacedRowsAndExplainsRoleChanges() {
        val reordered = initial.move("r", -2)
        val trace = recordFieldMove(emptyList(), initial.fields.map { it.id }, reordered.fields.map { it.id }, "r")
        val view = rules.comparison(initial, reordered, rules.changes(initial, reordered, trace))
        assertEquals(setOf("r"), (view.before + view.after).filter { it.category != null }.map { it.field.id }.toSet())
        assertFalse(view.unattributedReorder)
        assertTrue(rules.comparison(initial, reordered).unattributedReorder)
        val promotion = rules.comparison(initial, initial.selectPrimary("n"))
        val oldN = promotion.before.single { it.field.id == "n" }
        val newN = promotion.after.single { it.field.id == "n" }
        assertEquals(mapOf(TemplateFieldRole.PRIMARY to false, TemplateFieldRole.SECONDARY to true), oldN.roles)
        assertEquals(mapOf(TemplateFieldRole.PRIMARY to true, TemplateFieldRole.SECONDARY to false), newN.roles)
        assertEquals(mapOf(TemplateFieldRole.PRIMARY to false), promotion.after.single { it.field.id == "p" }.roles)
        assertNull(promotion.after.single { it.field.id == "r" }.category)
    }

    @Test fun comparisonShowsArchiveTransitionsAndPermanentDeletionConsequences() {
        val rules = TemplateEditRules(listOf(primary, number, duplicate, rating, archived),
            mapOf("lost" to setOf("old"), "preserved" to setOf("n")))
        val original = rules.initial("Films", "n")
        val draft = rules.deleteArchived(rules.remove(original, "n", FieldRemoval.ARCHIVE), "old")
        val view = rules.comparison(original, draft)
        assertEquals(1, view.cardsEmptied)
        val deleted = view.deletedArchivedFields.single()
        assertTrue(deleted.archived)
        assertEquals("old", deleted.field.id)
        assertEquals(TemplateChangeCategory.REMOVED, deleted.category)
        assertEquals(FieldRemoval.DELETE, deleted.removal?.action)
        assertEquals(5, deleted.removal?.valueCount)
        assertEquals(FieldRemoval.ARCHIVE, view.before.single { it.field.id == "n" }.removal?.action)
        assertTrue(view.activeRows.none { it.id == deleted.field.id })
        assertEquals(view.before, view.activeRows.mapNotNull { it.before })
        assertEquals(view.after, view.activeRows.mapNotNull { it.after })
        val restored = rules.comparison(original, rules.restore(original, "old"))
        assertEquals(TemplateChangeCategory.MODIFIED, restored.after.last().category)
        assertEquals(5, restored.after.last().restoredValueCount)
        assertTrue(restored.deletedArchivedFields.isEmpty())
        assertEquals(1, restored.activeRows.count { it.id == "old" })
        assertTrue(rules.comparison(original, original).deletedArchivedFields.isEmpty())
        assertTrue(rules.comparison(original, original).before.all { it.category == null })
    }

    @Test fun comparisonShowsChoiceOptionsInTheirActualOrdersAndColorsOnlyChangedOptions() {
        val options = listOf(ChoiceOption("b", "Good"), ChoiceOption("a", "A"), ChoiceOption("x", "New"))
        val draft = initial.replace(rating.field.copy(choiceEdit = ChoiceScaleEdit(options, mapOf("c" to null))))
        val view = rules.comparison(initial, draft)
        val old = view.before.last()
        val next = view.after.last()
        assertTrue(old.choiceReordered && next.choiceReordered)
        assertEquals(listOf("a", "b", "c"), old.choices!!.map { it.option.id })
        assertEquals(listOf("b", "a", "x"), next.choices!!.map { it.option.id })
        assertEquals(listOf(null, TemplateChangeCategory.MODIFIED, TemplateChangeCategory.REMOVED), old.choices.map { it.category })
        assertEquals(listOf(TemplateChangeCategory.MODIFIED, null, TemplateChangeCategory.ADDED), next.choices.map { it.category })
        assertEquals(0, old.choices.last().removedValueCount)
        val newScale = CreationField("new", "Rating", FieldType.CHOICE, choiceLabels = listOf("Yes", "No"))
        val added = rules.comparison(initial, initial.copy(fields = initial.fields + newScale)).after.last()
        assertEquals(listOf("Yes", "No"), added.choices!!.map { it.option.label })
        assertTrue(added.choices.all { it.category == TemplateChangeCategory.ADDED })
    }

    @Test fun comparisonRowsSplitMovedFieldsAndPairUnmovedDuplicateNames() {
        val moved = initial.move("r", -2)
        val trace = recordFieldMove(emptyList(), initial.fields.map { it.id }, moved.fields.map { it.id }, "r")
        val reduced = rules.remove(moved, "d", FieldRemoval.DELETE)
        // A new field has the same name and type as both an existing and a deleted field.
        val draft = reduced.copy(fields = reduced.fields.toMutableList().apply {
            add(2, CreationField("new", "Score", FieldType.NUMBER))
        })
        val view = rules.comparison(initial, draft, rules.changes(initial, draft, trace))
        val rows = view.activeRows
        assertEquals(listOf("p", "split-after-r", "new", "n", "d", "split-before-r"), rows.map { it.key })
        assertEquals(view.before, rows.mapNotNull { it.before })
        assertEquals(view.after, rows.mapNotNull { it.after })
        assertEquals(rows.size, rows.map { it.key }.distinct().size)
        rows.forEach { row ->
            row.before?.let { assertEquals(row.id, it.field.id) }
            row.after?.let { assertEquals(row.id, it.field.id) }
        }
        val added = rows.single { it.id == "new" }
        assertNull(added.before)
        assertEquals(TemplateChangeCategory.ADDED, added.after?.category)
        val removed = rows.single { it.id == "d" }
        assertNull(removed.after)
        assertEquals(TemplateChangeCategory.REMOVED, removed.before?.category)
        val retained = rows.single { it.id == "n" }
        assertEquals(2, retained.before?.field?.position)
        assertEquals(4, retained.after?.field?.position)
        assertNull(retained.before?.category)
        assertNull(retained.after?.category)
        val oldLocation = rows.single { it.key == "split-before-r" }
        val newLocation = rows.single { it.key == "split-after-r" }
        assertEquals(4, oldLocation.before?.field?.position)
        assertEquals(2, newLocation.after?.field?.position)
        assertEquals(2, oldLocation.before?.movedCounterpartPosition)
        assertEquals(4, newLocation.after?.movedCounterpartPosition)
        assertEquals(TemplateChangeCategory.MODIFIED, oldLocation.before?.category)
        assertEquals(TemplateChangeCategory.MODIFIED, newLocation.after?.category)
        assertNull(oldLocation.after)
        assertNull(newLocation.before)
    }

    @Test fun comparisonRowsPreserveBothOrdersWhenOnlyAddingAndDeletingFields() {
        val reduced = rules.remove(initial, "d", FieldRemoval.DELETE)
        val draft = reduced.copy(fields = reduced.fields.toMutableList().apply {
            add(1, CreationField("first", "Country"))
            add(2, CreationField("second", "Year"))
            add(CreationField("last", "Language"))
        })
        val view = rules.comparison(initial, draft)
        val rows = view.activeRows
        assertEquals(listOf("p", "first", "second", "n", "d", "r", "last"), rows.map { it.id })
        assertEquals(view.before, rows.mapNotNull { it.before })
        assertEquals(view.after, rows.mapNotNull { it.after })
        assertEquals(setOf("first", "second", "last"), rows.filter { it.before == null }.map { it.id }.toSet())
        assertEquals(listOf("d"), rows.filter { it.after == null }.map { it.id })
    }

    @Test fun comparisonRowsSupportMultipleAttributedMovesInBothDirections() {
        val ids = listOf("p", "a", "b", "c", "d", "e")
        val rules = TemplateEditRules(ids.mapIndexed { i, id ->
            StoredTemplateField(CreationField(id, "Field $i", primary = i == 0), false)
        })
        val before = rules.initial("Films", null)
        val up = before.move("e", -3)
        val firstTrace = recordFieldMove(emptyList(), ids, up.fields.map { it.id }, "e")
        val after = up.move("a", 4)
        val trace = recordFieldMove(firstTrace, up.fields.map { it.id }, after.fields.map { it.id }, "a")
        val view = rules.comparison(before, after, rules.changes(before, after, trace))
        val rows = view.activeRows
        assertEquals(listOf("p", "e", "b", "c", "d", "a"), view.after.map { it.field.id })
        assertEquals(view.before, rows.mapNotNull { it.before })
        assertEquals(view.after, rows.mapNotNull { it.after })
        assertEquals(setOf("a", "e"), rows.filter { it.split }.map { it.id }.toSet())
        assertEquals(4, rows.count { it.split })
        assertTrue(rows.filter { it.split }.all { (it.before ?: it.after)?.category == TemplateChangeCategory.MODIFIED })
        assertTrue(rows.filterNot { it.split }.all { it.before?.category == null && it.after?.category == null })
        assertFalse(view.unattributedReorder)
    }

    @Test fun comparisonRowsPreserveOrderWhenArchiveRestoreMakesPartOfReorderAmbiguous() {
        val ids = listOf("p", "a", "b", "c", "d", "e")
        val rules = TemplateEditRules(ids.mapIndexed { i, id ->
            StoredTemplateField(CreationField(id, "Field $i", primary = i == 0), false)
        })
        val before = rules.initial("Films", null)
        val removed = rules.remove(before, "a", FieldRemoval.ARCHIVE)
        val restored = rules.restore(removed, "a")
        val after = restored.move("e", -1)
        val trace = recordFieldMove(emptyList(), restored.fields.map { it.id }, after.fields.map { it.id }, "e")
        val view = rules.comparison(before, after, rules.changes(before, after, trace))
        val rows = view.activeRows
        assertEquals(listOf("p", "b", "c", "e", "d", "a"), view.after.map { it.field.id })
        assertEquals(view.before, rows.mapNotNull { it.before })
        assertEquals(view.after, rows.mapNotNull { it.after })
        assertTrue(view.unattributedReorder)
        assertEquals(setOf("a", "e"), rows.filter { it.split }.map { it.id }.toSet())
        assertEquals(2, rows.count { it.split && it.id == "a" && (it.before ?: it.after)?.category == null })
        assertEquals(2, rows.count { it.split && it.id == "e" && (it.before ?: it.after)?.category == TemplateChangeCategory.MODIFIED })
    }

    @Test fun comparisonRowsKeepBothOrdersForEveryPermutationOfFourOptionalFields() {
        fun permutations(ids: List<String>): List<List<String>> = if (ids.isEmpty()) listOf(emptyList())
            else ids.flatMap { id -> permutations(ids - id).map { listOf(id) + it } }
        val ids = listOf("a", "b", "c", "d")
        val rules = TemplateEditRules((listOf("p") + ids).mapIndexed { i, id ->
            StoredTemplateField(CreationField(id, "Field $i", primary = i == 0), false)
        })
        val before = rules.initial("Films", null)
        val byId = before.fields.associateBy { it.id }
        for (order in permutations(ids)) {
            // Use an unattributed order to test the general alignment fallback.
            val after = before.copy(fields = (listOf("p") + order).map { byId.getValue(it) })
            val view = rules.comparison(before, after)
            val rows = view.activeRows
            assertEquals(view.before, rows.mapNotNull { it.before })
            assertEquals(view.after, rows.mapNotNull { it.after })
            assertEquals(rows.size, rows.map { it.key }.distinct().size)
            assertTrue(rows.all { it.before != null || it.after != null })
            assertTrue(rows.all { it.before == null || it.after == null || it.before.field.id == it.after.field.id })
            assertTrue(rows.all { it.before?.category == null && it.after?.category == null })
            // Independent brute-force maximum common subsequence for these small lists.
            val longest = (0 until (1 shl ids.size)).maxOf { mask ->
                val candidate = ids.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
                if (order.filter { it in candidate } == candidate) candidate.size else 0
            }
            assertEquals(longest + 1, rows.count { it.before != null && it.after != null })
        }
    }

    @Test fun comparisonRowsKeepArchiveTransitionsDistinctWithBlankCounterparts() {
        val draft = rules.restore(rules.remove(initial, "d", FieldRemoval.ARCHIVE), "old")
        val view = rules.comparison(initial, draft)
        val archivedActive = view.activeRows.single { it.id == "d" }
        val restoredActive = view.activeRows.single { it.id == "old" }
        assertNull(archivedActive.after)
        assertEquals(FieldRemoval.ARCHIVE, archivedActive.before?.removal?.action)
        assertNull(restoredActive.before)
        assertEquals(5, restoredActive.after?.restoredValueCount)
        assertTrue(view.deletedArchivedFields.isEmpty())
        assertEquals(1, view.activeRows.count { it.id == "d" })
        assertEquals(1, view.activeRows.count { it.id == "old" })
        val deleted = rules.comparison(initial, rules.deleteArchived(initial, "old"))
        val deletedArchive = deleted.deletedArchivedFields.single()
        assertEquals("old", deletedArchive.field.id)
        assertTrue(deletedArchive.archived)
        assertEquals(FieldRemoval.DELETE, deletedArchive.removal?.action)
        assertTrue(deleted.activeRows.none { it.id == "old" })
    }

    @Test fun comparisonShowsOnlyOtherwiseHiddenArchiveDeletionsOnce() {
        val another = StoredTemplateField(CreationField("delete", "Notes", FieldType.LONG_TEXT), true, 2)
        val untouched = StoredTemplateField(CreationField("untouched", "Notes", FieldType.LONG_TEXT), true, 1)
        val rules = TemplateEditRules(listOf(primary, number, duplicate, rating, archived, another, untouched),
            mapOf("lost" to setOf("delete"), "preserved" to setOf("old", "delete")))
        val original = rules.initial("Films", "n")
        val edited = rules.deleteArchived(rules.restore(rules.remove(original, "d", FieldRemoval.ARCHIVE), "old"), "delete")
        val view = rules.comparison(original, edited)
        assertEquals(1, view.cardsEmptied)
        assertEquals(listOf("delete"), view.deletedArchivedFields.map { it.field.id })
        assertEquals(listOf("p", "n", "d", "r", "old"), view.activeRows.map { it.id })
        assertEquals(view.activeRows.size, view.activeRows.map { it.key }.distinct().size)
        assertEquals(view.before, view.activeRows.mapNotNull { it.before })
        assertEquals(view.after, view.activeRows.mapNotNull { it.after })
        assertEquals(2, view.deletedArchivedFields.single().removal?.valueCount)
        assertTrue(view.activeRows.none { it.id == "delete" })
    }

    @Test fun comparisonKeepsMultipleArchivedDeletionsOutsideBothActiveOrders() {
        val sameName = StoredTemplateField(archived.field.copy(id = "other"), true, 2)
        val untouched = StoredTemplateField(archived.field.copy(id = "untouched"), true, 1)
        val rules = TemplateEditRules(listOf(primary, number, archived, sameName, untouched),
            mapOf("lost" to setOf("old", "other"), "preserved" to setOf("other", "n")))
        val original = rules.initial("Films", null)
        val draft = rules.deleteArchived(rules.deleteArchived(original, "old"), "other")
        val view = rules.comparison(original, draft)
        assertEquals(listOf("old", "other"), view.deletedArchivedFields.map { it.field.id })
        assertEquals(listOf(5, 2), view.deletedArchivedFields.map { it.removal?.valueCount })
        assertTrue(view.deletedArchivedFields.all { it.archived && it.category == TemplateChangeCategory.REMOVED && it.removal?.action == FieldRemoval.DELETE })
        assertEquals(1, view.cardsEmptied)
        assertEquals(listOf("p", "n"), view.activeRows.map { it.id })
        assertEquals(view.before, view.activeRows.mapNotNull { it.before })
        assertEquals(view.after, view.activeRows.mapNotNull { it.after })
        assertTrue(view.activeRows.all { it.before?.category == null && it.after?.category == null })
    }

}
