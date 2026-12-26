package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class TemplateCreationDraftTest {
    @Test fun initialAndNames() {
        val initial = TemplateCreationDraft.initial("Name", "Rating")
        assertFalse(initial.isValid())
        val named = initial.copy(name = "Anime")
        assertTrue(named.isValid())
        assertEquals(named, named.remove("primary"))
        val added = named.add()
        assertFalse(added.isValid())
        val field = added.fields.last()
        val duplicate = added.replace(field.copy(name = " NAME "))
        assertEquals(setOf("primary", field.id), duplicate.duplicateFieldIds())
        assertTrue(duplicate.isValid())
        assertEquals(setOf("primary", field.id), duplicate.newDuplicateGroups().single().map { it.id }.toSet())
        assertEquals(named, duplicate.remove(field.id))
        assertFalse(named.replace(named.fields.first().copy(sortable = false)).isValid())
    }

    @Test fun ratingScaleAndPreviewFollowFieldIdentity() {
        var draft = TemplateCreationDraft.initial("Name", "Rating").copy(name = "Anime")
        val field = draft.fields[1]
        assertTrue(draft.isValid())
        assertEquals(1, draft.secondaryIndex())
        draft = draft.add().let { it.replace(it.fields.last().copy(name = "Episodes")) }
        assertEquals(draft, draft.move(field.id, -1))
        draft = draft.move(field.id, 1)
        assertEquals(2, draft.secondaryIndex())
        assertEquals("primary", draft.fields.first().id)
        assertEquals(draft, decodeCreationDraft(draft.encode()))
        assertFalse(draft.replace(field.copy(ratingLabels = listOf("S", " s "))).isValid())
        assertNull(draft.remove(field.id).secondaryId)
        assertEquals(listOf("S", "A"), field.copy(ratingLabels = listOf("S", "A")).toFieldDraft().ratingLabels)
        assertTrue(field.copy(type = FieldType.TEXT).toFieldDraft().ratingLabels.isEmpty())
    }

    @Test fun primaryPositionIsLocked() {
        val draft = TemplateCreationDraft("Anime", listOf(
            CreationField("primary", "Name", primary = true),
            CreationField("a", "Rating"), CreationField("b", "Episodes"), CreationField("c", "Review"),
        ), secondaryId = "b")
        assertTrue(draft.isValid())
        assertEquals(draft, draft.move("primary", 1))
        assertEquals(draft, draft.move("a", -1))
        assertEquals(draft, draft.move("b", -2))
        assertEquals(draft, draft.move("c", 1))
        assertEquals(draft, draft.move("missing", 1))
        assertEquals(listOf("primary", "a", "c", "b"), draft.move("b", 1).fields.map { it.id })
        val moved = draft.move("c", -1).move("c", -1)
        assertEquals(listOf("primary", "c", "a", "b"), moved.fields.map { it.id })
        assertEquals(3, moved.secondaryIndex())
        assertEquals(moved, moved.move("c", -1))
        val oldDraft = draft.copy(fields = listOf(draft.fields[1], draft.fields[0], draft.fields[2], draft.fields[3]))
        assertFalse(oldDraft.isValid())
        assertEquals(draft, decodeCreationDraft(oldDraft.encode()))
    }

    @Test fun invalidScaleAndInvalidPrimaryPreview() {
        assertFalse(validRatingLabels(emptyList()))
        assertFalse(validRatingLabels(listOf(" ")))
        assertFalse(validRatingLabels(listOf("a", "A")))
        assertTrue(validRatingLabels(listOf("S", "A+", "A")))
        assertFalse(TemplateCreationDraft.initial("Name", "Rating").copy(name = "Films", secondaryId = "primary").isValid())
    }
    @Test fun defaultsAreLocalizedAndRatingRemainsOptional() {
        val draft = TemplateCreationDraft.initial("Nom", "Note").copy(name = "Films")
        assertEquals(listOf("Nom", "Note"), draft.fields.map { it.name })
        val rating = draft.fields[1]
        assertEquals(FieldType.RATING, rating.type)
        assertTrue(rating.sortable)
        assertFalse(rating.primary)
        assertEquals(CollectionRules.defaultRatings, rating.ratingLabels)
        assertEquals(rating.id, draft.secondaryId)
        assertEquals(1, draft.secondaryIndex())
        assertTrue(draft.isValid())
        assertEquals(draft, decodeCreationDraft(draft.encode()))
        val changed = draft.replace(rating.copy(name = "Release years", type = FieldType.YEARS, sortable = false))
        assertTrue(changed.isValid())
        assertEquals(FieldType.YEARS, changed.fields[1].toFieldDraft().type)
        assertTrue(changed.fields[1].toFieldDraft().ratingLabels.isEmpty())
        assertEquals(changed, decodeCreationDraft(changed.encode()))
        val removed = draft.remove(rating.id)
        assertTrue(removed.isValid())
        assertNull(removed.secondaryId)
        assertEquals(1, removed.fields.size)
    }

}
