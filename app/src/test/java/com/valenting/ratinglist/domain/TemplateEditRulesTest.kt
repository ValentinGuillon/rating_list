package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class TemplateEditRulesTest {
    private val scale = RatingScaleEdit(listOf(RatingChoice("optA", "A"), RatingChoice("optB", "B"), RatingChoice("optC", "C")))
    private val primary = StoredTemplateField(CreationField("p", "Name", primary = true), false)
    private val number = StoredTemplateField(CreationField("n", "Episodes", FieldType.NUMBER), false, 2)
    private val rating = StoredTemplateField(CreationField("r", "Rating", FieldType.RATING, ratingLabels = scale.options.map { it.label }, ratingEdit = scale), true, 3, mapOf("optA" to 2, "optB" to 1))
    private val rules = TemplateEditRules(listOf(primary, number, rating))
    private val initial = rules.initial("Anime", "n")

    @Test fun archivedNameRecoveryInheritsIdentityAndScale() {
        val added = initial.add().let { it.replace(it.fields.last().copy(name = " RATING ", type = FieldType.NUMBER, sortable = false)) }
        val resolved = rules.resolve(added).last()
        assertTrue(rules.isValid(added))
        assertTrue(resolved.recovering)
        assertEquals("r", resolved.stored!!.field.id)
        assertEquals(FieldType.RATING, resolved.field.type)
        assertFalse(resolved.field.sortable)
        assertEquals(scale, resolved.field.ratingEdit)
        assertEquals(initial, added.remove(added.fields.last().id))
        val renamed = added.replace(added.fields.last().copy(name = "New"))
        assertNull(rules.resolve(renamed).last().stored)
        assertEquals(FieldType.NUMBER, rules.resolve(renamed).last().field.type)
    }

    @Test fun existingFieldCannotTakeArchivedIdentityOrChangeType() {
        val duplicate = initial.replace(number.field.copy(name = "rating"))
        assertEquals(setOf("n"), rules.conflicts(duplicate))
        assertFalse(rules.isValid(duplicate))
        assertFalse(rules.isValid(initial.replace(number.field.copy(type = FieldType.TEXT))))
        assertFalse(rules.isValid(initial.remove("n"))) // Removing a saved field requires an explicit action.
        assertEquals(initial, rules.remove(initial, "p", FieldRemoval.DELETE))
        val deleted = rules.deleteArchived(initial, "r")
        assertTrue(rules.isValid(deleted.replace(number.field.copy(name = "Rating"))))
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

    @Test fun usedScalesAreReadOnlyUntilAllRatingsAreCleared() {
        val ids = scale.options.map { it.id }.toSet()
        val renamed = scale.copy(options = scale.options.map { if (it.id == "optA") it.copy(label = "Great") else it })
        val moved = scale.move("optA", 1)
        val removed = scale.remove("optC", null, ids)
        val added = scale.copy(options = scale.options + RatingChoice("optD", "D"))
        assertTrue(scale.isValid(scale.options, rating.optionUsage))
        for (change in listOf(renamed, moved, removed, added)) {
            assertFalse(change.isValid(scale.options, rating.optionUsage))
            assertTrue(change.isValid(scale.options, emptyMap()))
        }
        assertTrue(scale.options.none { scale.canRemove(it.id, rating.optionUsage) })
        assertTrue(scale.canRemove("optC", emptyMap()))
        val activeRules = TemplateEditRules(listOf(primary, rating.copy(archived = false)))
        val before = activeRules.initial("Anime", "r")
        assertTrue(activeRules.isValid(before))
        assertFalse(activeRules.isValid(before.replace(rating.field.copy(ratingEdit = renamed))))
        assertFalse(activeRules.isValid(before.replace(rating.field.copy(ratingEdit = removed))))
        val unusedRules = TemplateEditRules(listOf(primary, rating.copy(archived = false, valueCount = 0, optionUsage = emptyMap())))
        val edited = before.replace(rating.field.copy(ratingEdit = removed))
        assertTrue(unusedRules.isValid(edited))
        assertEquals(edited, decodeCreationDraft(edited.encode()))
    }
}
