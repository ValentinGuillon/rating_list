package com.valenting.ratinglist.ui.screens.template

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.DarkRatingListColors
import com.valenting.ratinglist.ui.theme.LightRatingListColors
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemplateChangeSummaryTest {
    @get:Rule val compose = createComposeRule()

    private fun show(comparison: TemplateComparison, dark: Boolean = false, language: AppLanguage = AppLanguage.ENGLISH) {
        compose.setContent {
            RatingListTheme(darkTheme = dark) {
                RatingListLanguage(language) {
                    AlertDialog(onDismissRequest = {}, title = { Text("Template") },
                        text = { TemplateChangeSummary(comparison, emptyList()) }, confirmButton = {})
                }
            }
        }
    }

    private fun layout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> assertTrue(action(results)) }
        return results.single()
    }

    private fun assertColor(tag: String, expected: Color) {
        assertEquals(expected, layout(tag).layoutInput.style.color)
    }

    @Test fun frenchDarkSummaryIncludesAllCategoriesAndExplicitDeletionCounts() {
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Titre", primary = true), false),
            StoredTemplateField(CreationField("d", "Notes", FieldType.LONG_TEXT), false, 3),
        ))
        val initial = rules.initial("Films", null)
        val draft = rules.remove(initial.copy(fields = initial.fields + CreationField("n", "Date", FieldType.DATE))
            .selectPrimary("n"), "d", FieldRemoval.DELETE)
        show(rules.comparison(initial, draft), dark = true, language = AppLanguage.FRENCH)
        val list = compose.onNodeWithTag("templateChangeList")
        list.performScrollToKey("comparison-legend")
        compose.onNodeWithText("Ajouts", substring = true).assertExists()
        compose.onNodeWithText("Suppressions", substring = true).assertExists()
        compose.onNodeWithText("Modifications", substring = true).assertExists()
        list.performScrollToKey("comparison-headings")
        compose.onNodeWithTag("comparison-active-before-heading").assertTextEquals("Avant :")
        compose.onNodeWithTag("comparison-active-after-heading").assertTextEquals("Après :")
        list.performScrollToKey("comparison-active-n")
        compose.onNodeWithTag("comparison-active-before-n-empty").assertExists()
        assertColor("comparison-active-after-n-added", DarkRatingListColors.addition)
        compose.onNodeWithTag("comparison-active-after-n-role-PRIMARY").assertTextEquals("Champ principal : Oui")
        list.performScrollToKey("comparison-active-p")
        assertColor("comparison-active-before-p-modified", DarkRatingListColors.archive)
        compose.onNodeWithTag("comparison-active-after-p-role-PRIMARY").assertTextEquals("Champ principal : Non")
        list.performScrollToKey("comparison-active-d")
        compose.onNodeWithTag("comparison-active-after-d-empty").assertExists()
        assertColor("comparison-active-before-d-removed", DarkRatingListColors.duplicate)
        compose.onNodeWithText("Supprimer définitivement", substring = false).assertExists()
        compose.onNodeWithText("Fiches utilisant ce champ : 3").assertExists()
        compose.onNodeWithText("Les valeurs existantes seront définitivement supprimées.").assertExists()
    }

    @Test fun reorderHighlightsOnlyAttributedRowsAndReportsCardsToDelete() {
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Title", primary = true), false),
            StoredTemplateField(CreationField("a", "First"), false),
            StoredTemplateField(CreationField("b", "Second"), false),
            StoredTemplateField(CreationField("d", "Delete me"), false, 2),
        ), mapOf("one" to setOf("d"), "two" to setOf("d")))
        val before = rules.initial("Films", null)
        val moved = before.move("b", -1)
        val trace = recordFieldMove(emptyList(), before.fields.map { it.id }, moved.fields.map { it.id }, "b")
        val after = rules.remove(moved, "d", FieldRemoval.DELETE)
        show(rules.comparison(before, after, rules.changes(before, after, trace)))
        val list = compose.onNodeWithTag("templateChangeList")
        list.performScrollToKey("comparison-card-deletion")
        compose.onNodeWithText("Cards to be deleted: 2").assertExists()
        list.performScrollToKey("comparison-active-a")
        assertColor("comparison-active-before-a-unchanged", LightRatingListColors.text)
        assertColor("comparison-active-after-a-unchanged", LightRatingListColors.text)
        list.performScrollToKey("comparison-active-split-before-b")
        assertColor("comparison-active-before-b-modified", LightRatingListColors.archive)
        compose.onNodeWithTag("comparison-active-after-b-empty").assertExists()
        compose.onNodeWithText("New position: 2").assertExists()
        list.performScrollToKey("comparison-active-split-after-b")
        assertColor("comparison-active-after-b-modified", LightRatingListColors.archive)
        compose.onNodeWithTag("comparison-active-before-b-empty").assertExists()
        compose.onNodeWithText("Previous position: 3").assertExists()
        compose.onNodeWithTag("comparison-active-after-a-modified").assertDoesNotExist()
    }

    @Test fun reorderShowsAlignedBeforeAfterColumnsAndWrapsLongFieldNames() {
        val longName = "A deliberately long field name that must wrap across multiple lines in the comparison"
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Title", primary = true), false),
            StoredTemplateField(CreationField("a", "First"), false),
            StoredTemplateField(CreationField("b", longName, FieldType.LONG_TEXT), false),
            StoredTemplateField(CreationField("c", "Last", FieldType.NUMBER), false),
        ))
        val before = rules.initial("Films", null)
        val after = before.move("b", -1)
        val trace = recordFieldMove(emptyList(), before.fields.map { it.id }, after.fields.map { it.id }, "b")
        show(rules.comparison(before, after, rules.changes(before, after, trace)))
        val list = compose.onNodeWithTag("templateChangeList")
        fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
        fun assertAligned(key: String, leftTag: String, rightTag: String) {
            list.performScrollToKey(key)
            val left = bounds(leftTag)
            val right = bounds(rightTag)
            assertTrue("Columns must not overlap", left.right < right.left)
            assertTrue("Both cells must start on the same row", kotlin.math.abs((left.top - right.top).value) <= 1f)
            assertTrue("Columns must have equal widths", kotlin.math.abs(((left.right - left.left) - (right.right - right.left)).value) <= 1f)
        }
        assertAligned("comparison-headings", "comparison-active-before-heading", "comparison-active-after-heading")
        compose.onNodeWithTag("comparison-active-before-heading").assertTextEquals("Before:")
        compose.onNodeWithTag("comparison-active-after-heading").assertTextEquals("After:")
        assertAligned("comparison-active-p", "comparison-active-before-p-unchanged", "comparison-active-after-p-unchanged")
        assertAligned("comparison-active-a", "comparison-active-before-a-unchanged", "comparison-active-after-a-unchanged")
        compose.onNodeWithTag("comparison-active-before-a-unchanged").assertTextEquals("2. First — Text")
        compose.onNodeWithTag("comparison-active-after-a-unchanged").assertTextEquals("3. First — Text")
        assertAligned("comparison-active-split-before-b", "comparison-active-before-b-modified", "comparison-active-after-b-empty")
        compose.onNodeWithTag("comparison-active-before-b-modified").assertTextEquals("3. $longName — Notepad")
        compose.onNodeWithText("New position: 2").assertExists()
        assertAligned("comparison-active-split-after-b", "comparison-active-before-b-empty", "comparison-active-after-b-modified")
        compose.onNodeWithText("Previous position: 3").assertExists()
        val expected = "2. $longName — Notepad"
        val movedTag = "comparison-active-after-b-modified"
        compose.onNodeWithTag(movedTag).assertTextEquals(expected)
        val textLayout = layout(movedTag)
        assertTrue(textLayout.lineCount > 1)
        assertFalse(textLayout.hasVisualOverflow)
        assertEquals(expected.length, textLayout.getLineEnd(textLayout.lineCount - 1))
        assertAligned("comparison-active-c", "comparison-active-before-c-unchanged", "comparison-active-after-c-unchanged")
    }

    @Test fun ratingsAndArchiveChangesAppearOnlyOnceInsideTheSameComparison() {
        val scale = RatingScaleEdit(listOf(RatingChoice("a", "A"), RatingChoice("b", "B"), RatingChoice("c", "C")))
        val rating = CreationField("r", "Rating", FieldType.RATING, ratingEdit = scale)
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Title", primary = true), false),
            StoredTemplateField(rating, false),
            StoredTemplateField(CreationField("n", "Notes", FieldType.LONG_TEXT), false, 4),
            StoredTemplateField(CreationField("old", "Release", FieldType.DATE), true, 3),
        ))
        val initial = rules.initial("Films", null)
        val edited = rating.copy(ratingEdit = RatingScaleEdit(listOf(RatingChoice("b", "Good"), RatingChoice("a", "A"), RatingChoice("x", "New")), mapOf("c" to null)))
        val draft = rules.restore(rules.remove(initial.replace(edited), "n", FieldRemoval.ARCHIVE), "old")
        show(rules.comparison(initial, draft))
        val list = compose.onNodeWithTag("templateChangeList")
        list.performScrollToKey("comparison-active-r")
        assertColor("comparison-active-before-r-rating-c-removed", LightRatingListColors.duplicate)
        assertColor("comparison-active-after-r-rating-x-added", LightRatingListColors.addition)
        assertColor("comparison-active-before-r-rating-b-modified", LightRatingListColors.archive)
        assertColor("comparison-active-after-r-rating-b-modified", LightRatingListColors.archive)
        assertColor("comparison-active-after-r-rating-a-unchanged", LightRatingListColors.text)
        list.performScrollToKey("comparison-active-n")
        assertColor("comparison-active-before-n-removed", LightRatingListColors.duplicate)
        compose.onNodeWithTag("comparison-active-after-n-empty").assertExists()
        compose.onNodeWithText("Cards using this field: 4").assertExists()
        list.performScrollToKey("comparison-active-old")
        compose.onNodeWithTag("comparison-active-before-old-empty").assertExists()
        assertColor("comparison-active-after-old-modified", LightRatingListColors.archive)
        compose.onNodeWithText("Cards using this field: 3").assertExists()
        compose.onNodeWithText("Restore").assertExists()
        compose.onNodeWithText("Archive changes").assertDoesNotExist()
        compose.onNodeWithTag("comparison-archive-before-old-modified").assertDoesNotExist()
        compose.onNodeWithTag("comparison-archive-after-n-unchanged").assertDoesNotExist()
        list.performScrollToIndex(0)
        compose.onNodeWithTag("comparison-archived-deletions-heading").assertDoesNotExist()
        compose.onNodeWithTag("comparison-archived-deletions-divider").assertDoesNotExist()
    }

    @Test fun additionsAndRemovalsLeaveBlankOppositeCellsEvenForDuplicateNames() {
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Title", primary = true), false),
            StoredTemplateField(CreationField("keep", "Notes"), false),
            StoredTemplateField(CreationField("remove", "Notes"), false),
            StoredTemplateField(CreationField("last", "Last"), false),
        ))
        val before = rules.initial("Films", null)
        val reduced = rules.remove(before, "remove", FieldRemoval.DELETE)
        val after = reduced.copy(fields = reduced.fields.toMutableList().apply {
            add(2, CreationField("add", "Notes"))
        })
        show(rules.comparison(before, after))
        val list = compose.onNodeWithTag("templateChangeList")
        fun assertRow(id: String, leftTag: String, rightTag: String) {
            list.performScrollToKey("comparison-active-$id")
            val left = compose.onNodeWithTag(leftTag).assertExists().getUnclippedBoundsInRoot()
            val right = compose.onNodeWithTag(rightTag).assertExists().getUnclippedBoundsInRoot()
            assertTrue(left.right < right.left)
            assertTrue(kotlin.math.abs((left.top - right.top).value) <= 1f)
            assertTrue(kotlin.math.abs(((left.right - left.left) - (right.right - right.left)).value) <= 1f)
        }
        assertRow("keep", "comparison-active-before-keep-unchanged", "comparison-active-after-keep-unchanged")
        assertRow("remove", "comparison-active-before-remove-removed", "comparison-active-after-remove-empty")
        assertRow("add", "comparison-active-before-add-empty", "comparison-active-after-add-added")
        assertRow("last", "comparison-active-before-last-unchanged", "comparison-active-after-last-unchanged")
    }
    @Test fun deletingPreviouslyArchivedFieldAppearsInSeparateFullWidthSection() {
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Title", primary = true), false),
            StoredTemplateField(CreationField("a", "Notes", FieldType.LONG_TEXT), false),
            StoredTemplateField(CreationField("old", "Notes", FieldType.LONG_TEXT), true, 2),
        ), mapOf("lost" to setOf("old"), "preserved" to setOf("old", "a")))
        val initial = rules.initial("Films", null)
        show(rules.comparison(initial, rules.deleteArchived(initial, "old")))
        val list = compose.onNodeWithTag("templateChangeList")
        list.performScrollToKey("comparison-card-deletion")
        compose.onNodeWithText("Cards to be deleted: 1").assertExists()
        list.performScrollToKey("comparison-archived-deletions-heading")
        compose.onNodeWithTag("comparison-archived-deletions-heading").assertTextEquals("Permanently deleted archived fields")
        compose.onNodeWithText("Existing values will be permanently deleted.").assertExists()
        assertColor("comparison-archived-deletions-heading", LightRatingListColors.duplicate)
        list.performScrollToKey("comparison-archived-deletion-old")
        val label = "comparison-archived-deletion-old-removed"
        assertColor(label, LightRatingListColors.duplicate)
        compose.onNodeWithTag(label).assertTextEquals("Notes — Notepad (archived)")
        compose.onNodeWithTag("comparison-archived-deletion-old-count").assertTextEquals("Cards using this field: 2")
        val width = compose.onNodeWithTag(label).getUnclippedBoundsInRoot().let { it.right - it.left }
        list.performScrollToKey("comparison-archived-deletions-divider")
        compose.onNodeWithTag("comparison-archived-deletions-divider").assertExists()
        list.performScrollToKey("comparison-headings")
        val before = compose.onNodeWithTag("comparison-active-before-heading").getUnclippedBoundsInRoot()
        val after = compose.onNodeWithTag("comparison-active-after-heading").getUnclippedBoundsInRoot()
        assertTrue(kotlin.math.abs((width - (after.right - before.left)).value) <= 1f)
        list.performScrollToKey("comparison-active-a")
        compose.onNodeWithTag("comparison-active-before-old-removed").assertDoesNotExist()
        compose.onNodeWithTag("comparison-active-after-old-empty").assertDoesNotExist()
        compose.onNodeWithText("Archive changes").assertDoesNotExist()
    }

    @Test fun multipleArchivedDeletionsStartTheSummaryInFrench() {
        val rules = TemplateEditRules(listOf(
            StoredTemplateField(CreationField("p", "Titre", primary = true), false),
            StoredTemplateField(CreationField("old", "Notes", FieldType.LONG_TEXT), true, 2),
            StoredTemplateField(CreationField("other", "Notes", FieldType.LONG_TEXT), true, 1),
        ))
        val initial = rules.initial("Films", null)
        show(rules.comparison(initial, rules.deleteArchived(rules.deleteArchived(initial, "old"), "other")),
            dark = true, language = AppLanguage.FRENCH)
        val list = compose.onNodeWithTag("templateChangeList")
        // With no global warning, the section must be the first visible item.
        list.performScrollToIndex(0)
        compose.onNodeWithTag("comparison-archived-deletions-heading")
            .assertTextEquals("Champs archivés supprimés définitivement").assertIsDisplayed()
        assertColor("comparison-archived-deletions-heading", DarkRatingListColors.duplicate)
        list.performScrollToKey("comparison-archived-deletion-old")
        assertColor("comparison-archived-deletion-old-removed", DarkRatingListColors.duplicate)
        compose.onNodeWithTag("comparison-archived-deletion-old-count").assertTextEquals("Fiches utilisant ce champ : 2")
        list.performScrollToKey("comparison-archived-deletion-other")
        assertColor("comparison-archived-deletion-other-removed", DarkRatingListColors.duplicate)
        compose.onNodeWithTag("comparison-archived-deletion-other-count").assertTextEquals("Fiches utilisant ce champ : 1")
        list.performScrollToKey("comparison-archived-deletions-divider")
        compose.onNodeWithTag("comparison-archived-deletions-divider").assertExists()
        list.performScrollToKey("comparison-headings")
        compose.onNodeWithTag("comparison-active-before-heading").assertTextEquals("Avant :")
        compose.onNodeWithTag("comparison-active-after-heading").assertTextEquals("Après :")
    }

}
