package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class TemplateNameFeedbackTest {
    @Test fun initialUnfocusedEventDoesNotShowAnError() {
        val untouched = TemplateNameFeedback().focusChanged("collection", false)
        assertFalse(untouched.showsRequiredError("collection"))
        val editing = untouched.focusChanged("collection", true)
        assertFalse(editing.showsRequiredError("collection"))
        val blurred = editing.focusChanged("collection", false)
        assertTrue(blurred.showsRequiredError("collection"))
        assertFalse(blurred.focusChanged("collection", true).showsRequiredError("collection"))
    }

    @Test fun focusTransferChecksOnlyThePreviousInput() {
        val state = TemplateNameFeedback().focusChanged("first", true).focusChanged("second", true)
        assertTrue(state.showsRequiredError("first"))
        assertFalse(state.showsRequiredError("second"))
        assertEquals(state, state.focusChanged("first", false))
        assertTrue(state.focusChanged("second", false).showsRequiredError("second"))
    }

    @Test fun confirmationRevealsAllCurrentNamesButNotFutureFields() {
        val state = TemplateNameFeedback().focusChanged("primary", true)
            .checkAll(listOf("collection", "primary", "added"))
        assertNull(state.focusedId)
        assertTrue(listOf("collection", "primary", "added").all(state::showsRequiredError))
        assertFalse(state.showsRequiredError("newField"))
        assertFalse(state.forget("added").showsRequiredError("added"))
    }

    @Test fun duplicateNamesAreIndependentOfRequiredNameFeedback() {
        val fields = listOf(CreationField("primary", "Name", primary = true), CreationField("new", " NAME "))
        val draft = TemplateCreationDraft("Anime", fields)
        val editing = TemplateNameFeedback().focusChanged("new", true)
        assertFalse(editing.showsRequiredError("new"))
        assertEquals(setOf("primary", "new"), draft.duplicateFieldIds())
        assertFalse(draft.isValid())
        val checked = editing.focusChanged("new", false)
        assertTrue(checked.showsRequiredError("new"))
        assertEquals(setOf("primary", "new"), draft.duplicateFieldIds())
        val corrected = draft.replace(fields.last().copy(name = "Rating"))
        assertTrue(corrected.duplicateFieldIds().isEmpty())
        assertTrue(corrected.isValid())
    }
}
