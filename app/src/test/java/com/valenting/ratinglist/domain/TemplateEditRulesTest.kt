package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class TemplateEditRulesTest {
    private val scale = ChoiceScaleEdit(listOf(ChoiceOption("optA", "A"), ChoiceOption("optB", "B"), ChoiceOption("optC", "C")))
    private val primary = StoredTemplateField(CreationField("p", "Name", primary = true), false)
    private val number = StoredTemplateField(CreationField("n", "Episodes", FieldType.NUMBER), false, 2)
    private val rating = StoredTemplateField(CreationField("r", "Rating", FieldType.CHOICE, choiceLabels = scale.options.map { it.label }, choiceEdit = scale), true, 3, mapOf("optA" to 2, "optB" to 1))
    private val rules = TemplateEditRules(listOf(primary, number, rating))
    private val initial = rules.initial("Anime", "n")

    @Test fun archivedNameMatchNeverRecoversWithoutExplicitSelection() {
        val added = initial.add().let { it.replace(it.fields.last().copy(name = " RATING ", type = FieldType.NUMBER, sortable = false)) }
        val draftId = added.fields.last().id
        assertTrue(rules.isValid(added))
        assertNull(rules.resolve(added).last().stored)
        assertEquals(FieldType.NUMBER, rules.resolve(added).last().field.type)
        assertEquals(listOf("r"), rules.matchingArchives(added, draftId).map { it.field.id })
        val selected = rules.restoreInto(added.copy(secondaryId = draftId), draftId, "r")
        val resolved = rules.resolve(selected).last()
        assertTrue(rules.isValid(selected))
        assertTrue(resolved.recovering)
        assertEquals("r", resolved.stored!!.field.id)
        assertEquals(FieldType.CHOICE, resolved.field.type)
        assertEquals(rating.field.sortable, resolved.field.sortable)
        assertEquals(scale, resolved.field.choiceEdit)
        assertEquals("r", selected.secondaryId)
        assertEquals(selected, decodeCreationDraft(selected.encode()))
        assertEquals(initial, added.remove(draftId))
        val renamed = added.replace(added.fields.last().copy(name = "New"))
        assertTrue(rules.matchingArchives(renamed, draftId).isEmpty())
        assertEquals(renamed, rules.restoreInto(renamed, draftId, "r"))
    }

    @Test fun existingFieldMayShareArchivedNameButCannotTakeItsIdentityOrChangeType() {
        val duplicate = initial.replace(number.field.copy(name = "rating"))
        assertTrue(duplicate.duplicateFieldIds().isEmpty())
        assertTrue(rules.isValid(duplicate))
        assertEquals("n", rules.resolve(duplicate).last().stored!!.field.id)
        assertTrue(rules.matchingArchives(duplicate, "n").isEmpty())
        assertFalse(rules.isValid(initial.replace(number.field.copy(type = FieldType.TEXT))))
        assertFalse(rules.isValid(initial.remove("n")))
        assertEquals(initial, rules.remove(initial, "p", FieldRemoval.DELETE))
        val deleted = rules.deleteArchived(initial, "r")
        assertTrue(rules.isValid(deleted.replace(number.field.copy(name = "Rating"))))
    }

    @Test fun multipleArchiveMatchesRequireChoosingOneId() {
        val other = StoredTemplateField(CreationField("other", "Rating", FieldType.TEXT), true)
        val multi = TemplateEditRules(listOf(primary, number, rating, other))
        val added = initial.add().let { it.replace(it.fields.last().copy(name = "rating")) }
        val id = added.fields.last().id
        assertEquals(setOf("r", "other"), multi.matchingArchives(added, id).map { it.field.id }.toSet())
        val restored = multi.restoreInto(added, id, "other")
        assertTrue(multi.isValid(restored))
        assertEquals("other", restored.fields.last().id)
        assertEquals(listOf("r"), multi.archiveCandidates(restored).map { it.field.id })
        assertEquals(added, multi.restoreInto(added, id, "n"))
    }

    @Test fun onlyNewDuplicateGroupsRequireConfirmation() {
        val first = initial.add().let { it.replace(it.fields.last().copy(name = "Episodes", type = FieldType.NUMBER)) }
        assertTrue(rules.isValid(first))
        assertEquals(2, first.newDuplicateGroups(initial).single().size)
        assertTrue(first.newDuplicateGroups(first).isEmpty())
        val added = first.add().let { it.replace(it.fields.last().copy(name = " EPISODES ")) }
        assertEquals(3, added.newDuplicateGroups(first).single().size)
        assertTrue(first.copy(name = "Other collection").newDuplicateGroups(first).isEmpty())
        assertTrue(first.move(first.fields.last().id, -1).newDuplicateGroups(first).isEmpty())
        assertFalse(first.copy(fields = first.fields + first.fields.last()).isValid())
    }

    @Test fun archiveAndRestoreAreStagedAndSerializable() {
        val archived = rules.remove(initial, "n", FieldRemoval.ARCHIVE)
        assertNull(archived.secondaryId)
        assertEquals(setOf("n", "r"), rules.archiveCandidates(archived).map { it.field.id }.toSet())
        assertTrue(rules.isValid(archived))
        assertEquals(archived, decodeCreationDraft(archived.encode()))
        val restored = rules.restore(archived, "r")
        assertEquals("r", restored.fields.last().id)
        assertTrue(rules.resolve(restored).last().recovering)
        assertEquals(archived, rules.remove(restored, "r", FieldRemoval.ARCHIVE))
        assertEquals(restored, decodeCreationDraft(restored.encode()))
        val recovered = rules.restore(archived, "n")
        assertTrue(rules.isValid(recovered))
        assertEquals(initial.copy(secondaryId = null), recovered)
    }

    @Test fun usedChoicesCanBeRenamedReorderedAddedAndRemoved() {
        val ids = scale.options.map { it.id }.toSet()
        val renamed = scale.copy(options = scale.options.map { if (it.id == "optA") it.copy(label = "Great") else it })
        val moved = scale.move("optA", 1)
        val removed = scale.remove("optA", null, ids)
        val added = scale.copy(options = scale.options + ChoiceOption("optD", "D"))
        for (change in listOf(renamed, moved, removed, added)) {
            assertTrue(change.isValid(scale.options, rating.optionUsage))
            assertTrue(change.isValid(scale.options, emptyMap()))
        }
        assertTrue(scale.options.all { scale.canRemove(it.id, rating.optionUsage) })
        val one = removed.remove("optB", null, ids)
        assertTrue(one.isValid(scale.options, rating.optionUsage))
        assertFalse(one.canRemove("optC", rating.optionUsage))
        assertFalse(scale.copy(options = emptyList()).isValid(scale.options))
        assertFalse(scale.copy(options = scale.options.map { it.copy(label = "same") }).isValid(scale.options))
        assertFalse(removed.copy(replacements = emptyMap()).isValid(scale.options))
        val activeRules = TemplateEditRules(listOf(primary, rating.copy(archived = false)))
        val before = activeRules.initial("Anime", "r")
        val edited = before.replace(rating.field.copy(choiceEdit = removed))
        assertTrue(activeRules.isValid(edited))
        assertEquals(edited, decodeCreationDraft(edited.encode()))
    }

    @Test fun choiceAndFieldDeletionsCountOnlyCardsLosingTheirFinalStoredValue() {
        val active = rating.copy(archived = false, valueCount = 5, optionUsage = mapOf("optA" to 4, "optB" to 1))
        val archive = StoredTemplateField(CreationField("hidden", "Hidden"), true)
        val rules = TemplateEditRules(listOf(primary, number, active, archive),
            mapOf("onlyChoice" to setOf("r"), "both" to setOf("r", "n"),
                "hidden" to setOf("r", "hidden"), "otherChoice" to setOf("r"), "primary" to setOf("p", "r")),
            mapOf("onlyChoice" to mapOf("r" to "optA"), "both" to mapOf("r" to "optA"),
                "hidden" to mapOf("r" to "optA"), "otherChoice" to mapOf("r" to "optB"), "primary" to mapOf("r" to "optA")))
        val before = rules.initial("Anime", "r")
        val edited = before.replace(active.field.copy(choiceEdit = scale.remove("optA", null, scale.options.map { it.id }.toSet())))
        assertTrue(rules.isValid(edited))
        assertEquals(setOf("onlyChoice"), rules.cardsEmptiedByDeletion(edited))
        val deleted = rules.remove(edited, "n", FieldRemoval.DELETE)
        assertEquals(setOf("onlyChoice", "both"), rules.cardsEmptiedByDeletion(deleted))
        val archived = rules.remove(edited, "n", FieldRemoval.ARCHIVE)
        assertEquals(setOf("onlyChoice"), rules.cardsEmptiedByDeletion(archived))
        assertEquals(2, rules.changes(before, deleted).filterIsInstance<TemplateChange.CardsEmptied>().single().count)
        assertEquals(4, rules.changes(before, deleted).filterIsInstance<TemplateChange.ChoiceRemoved>().single().valueCount)
    }

}
