package com.valenting.ratinglist.ui.screens.backup

import android.graphics.Color
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.CardEntity
import com.valenting.ratinglist.data.local.CollectionEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.data.local.ChoiceOptionEntity
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.stageSyntheticImage
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.sync.*
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.ui.screens.card.LocalImageStore
import com.valenting.ratinglist.ui.screens.card.dismissDownloadMenuWithSystemBack
import java.io.File
import java.time.LocalDateTime
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncConflictReviewDialogTest {
    @get:Rule val compose = createComposeRule()
    private val name = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.NAME, "films")
    private val choice = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.VALUE, "films", "card", "rating")
    private val field = FieldEntity("rating", "films", "Rating", "rating", "CHOICE", 1, true)
    private val options = listOf(ChoiceOptionEntity("b", "rating", "B", "b", 0),
        ChoiceOptionEntity("a", "rating", "A", "a", 1), ChoiceOptionEntity("s", "rating", "S", "s", 2))
    private fun rating(raw: String) = SyncReviewDisplay(raw, field, options)
    private val review = SyncResolutionReview("account", "debug", "replica", "commit", "state", "conflict", listOf(
        SyncReviewItem(name, "Films", emptyList(), SyncReviewDisplay("Films"), listOf(
            SyncReviewAlternative(0, SyncReviewDisplay("Films A")), SyncReviewAlternative(1, SyncReviewDisplay("Films B")))),
        SyncReviewItem(choice, "Films", listOf(SyncReviewDisplay("Sample film", FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true))), rating("b"), listOf(
            SyncReviewAlternative(0, rating("a")), SyncReviewAlternative(1, rating("s"))))))

    @Test fun explicitSelectionsAreRequiredForEveryConflictAndUseChoiceLabels() {
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(review, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Films A").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("S").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(review, mapOf(name to 0, choice to 1)), submitted) }
    }

    @Test fun postponingDoesNotSubmitAndFrenchLabelsAreLocalized() {
        var visible by mutableStateOf(true)
        var submitted = false
        compose.setContent {
            RatingListTheme(darkTheme = true) { RatingListLanguage(AppLanguage.FRENCH) {
                if (visible) SyncConflictReviewDialog(review, false, null, { visible = false }, { submitted = true })
            } }
        }
        compose.onNodeWithText("Examiner les conflits").assertExists()
        compose.onNodeWithText("Films B").performScrollTo().performClick()
        compose.onNodeWithText("Plus tard").performClick()
        compose.onNodeWithText("Examiner les conflits").assertDoesNotExist()
        compose.runOnIdle { assertFalse(submitted) }
    }

    @Test fun dateReviewShowsOccurrencePositionAndFullReminderConfiguration() {
        val entry = DateEntryMetadata()
        val conflict = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.DATE_ENTRY, "films", "card", "dates", dateEntryId = entry.id)
        val dateField = FieldEntity("dates", "films", "Dates", "dates", "DATE", 1, true)
        val pattern = PartialDate.decode("@1/12/25/9/0/0")
        val recurring = DateReminder(pattern, true, 3600, true, null)
        val once = DateReminder(pattern, false, 60, false, LocalDateTime.of(2030, 12, 25, 9, 0))
        fun display(reminder: DateReminder?) = SyncReviewDisplay("@1/12/25", dateField, dateEntries = listOf(entry.copy(reminder = reminder)))
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), display(null), listOf(
            SyncReviewAlternative(0, display(recurring)), SyncReviewAlternative(1, display(once))), originalEntryPosition = 2)))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Original date entry 2").assertExists()
        compose.onNodeWithText("No reminder configured", substring = true).assertExists()
        compose.onNodeWithText("Enabled - Repeat", substring = true).assertExists()
        compose.onNodeWithText("Disabled - Once", substring = true).assertExists()
        compose.onNodeWithText("Occurrence:", substring = true).assertExists()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Notify 3600 seconds before", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 0)), submitted) }
    }

    @Test fun imageReviewOpensTheExactOriginalGalleryWithoutSelectingAnAlternative() {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, CollectionRules.newId())
        try {
            val store = ImageBlobStore(File(root, "originals"), File(root, "drafts"), AndroidImageStorage::validate)
            val draft = CollectionRules.newId()
            val hashes = listOf(Color.RED, Color.GREEN, Color.BLUE).map { stageSyntheticImage(store, draft, it) }
            store.install(hashes.toSet(), draft); store.discard(draft)
            val conflict = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.VALUE, "films", "card", "images")
            val imageField = FieldEntity("images", "films", "Images", "images", "IMAGES", 1, true)
            val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), SyncReviewDisplay(hashes[0], imageField), listOf(
                SyncReviewAlternative(0, SyncReviewDisplay(hashes.drop(1).joinToString(","), imageField)),
                SyncReviewAlternative(1, SyncReviewDisplay(null, imageField))))))
            var submitted: SyncResolutionRequest? = null
            compose.setContent {
                RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                    CompositionLocalProvider(LocalImageStore provides store) {
                        SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
                    }
                } }
            }
            compose.onNodeWithText("Confirm").assertIsNotEnabled()
            compose.onNodeWithText("Images: 2").performScrollTo()
            val alternativeImage = compose.onNodeWithTag("syncReview-0-0-image-1")
            alternativeImage.performScrollTo()
            compose.waitUntil(10_000) { compose.onAllNodes(hasContentDescription("Image 2 / 2") and hasAnyAncestor(hasTestTag("syncReview-0-0-image-1")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            alternativeImage.performTouchInput { longClick() }
            compose.onNodeWithTag("downloadImage").assertIsDisplayed()
            compose.dismissDownloadMenuWithSystemBack()
            compose.onNodeWithText("Confirm").assertIsNotEnabled()
            alternativeImage.performClick()
            compose.onNodeWithTag("imageGalleryContent").assertExists()
            compose.onNodeWithTag("imageGalleryMain").assertExists()
            // The gallery opens the second entry of that alternative, not a
            // different branch or the first entry. Its thumbnail can select
            // the first entry without selecting a conflict alternative.
            val secondImage = hasContentDescription("Image 2 / 2") and hasAnyAncestor(hasTestTag("imageGalleryMain"))
            compose.waitUntil(10_000) { compose.onAllNodes(secondImage, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(secondImage, useUnmergedTree = true).assertExists()
            compose.onNodeWithTag("galleryImage-0").performClick()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("imageGalleryContent").assertDoesNotExist()
            compose.onNodeWithText("Confirm").assertIsNotEnabled()
            compose.onNodeWithText("Images: 2").performScrollTo().performClick()
            compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
            compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 0)), submitted) }
        } finally { root.deleteRecursively() }
    }

    private fun structuralSnapshot(note: String): CollectionSnapshot {
        val title = FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true)
        val archived = FieldEntity("notes", "films", "Notes", "notes", "LONG_TEXT", 1, true, archived = true)
        return CollectionSnapshot(CollectionEntity("films", "Films", "films", creationOrder = 1), listOf(title, archived),
            listOf(CardEntity("card", "films")), listOf(FieldValueEntity("card", title.id, "films", textValue = "Sample film"),
                FieldValueEntity("card", archived.id, "films", textValue = note)), emptyList())
    }

    @Test fun structuralCardReviewShowsArchivedValuesAndRequiresExplicitKeepOrDelete() {
        val conflict = SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.CARD, "films", "card")
        val before = SyncReviewDisplay("Films", structure = SyncReviewStructure(structuralSnapshot("Original note"), true))
        val edited = SyncReviewDisplay("Films", structure = SyncReviewStructure(structuralSnapshot("Edited archived note"), true))
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), before,
            listOf(SyncReviewAlternative(0, SyncReviewDisplay(null)), SyncReviewAlternative(1, edited)))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Permanently delete the card").assertExists()
        compose.onNodeWithText("Edited archived note").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Notes (archived field 2)").assertCountEquals(2)
        compose.onNodeWithText("Keep the edited card").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 1)), submitted) }
    }

    @Test fun inspectingCollectionContentsDoesNotChooseAnAlternative() {
        val conflict = SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.COLLECTION, "films")
        val before = SyncReviewDisplay("Films", structure = SyncReviewStructure(structuralSnapshot("Original note"), false))
        val edited = SyncReviewDisplay("Films", structure = SyncReviewStructure(structuralSnapshot("Edited archived note"), false))
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), before,
            listOf(SyncReviewAlternative(0, SyncReviewDisplay(null)), SyncReviewAlternative(1, edited)))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithTag("syncReview-0-1-inspect").performScrollTo().performClick()
        compose.onNodeWithText("Collection contents").assertExists()
        compose.onNodeWithTag("syncStructureContents").performScrollToIndex(3)
        compose.onNodeWithText("Edited archived note").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Permanently delete the collection").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 0)), submitted) }
    }

    @Test fun fieldDependencyReviewShowsExactScopeAndInspectionDoesNotSelect() {
        val conflict = SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.FIELD, "films", fieldId = "notes")
        val before = SyncReviewDisplay("Notes", structure = SyncReviewStructure(structuralSnapshot("Original note"), false,
            dependencyFieldId = "notes"))
        val edited = SyncReviewDisplay("Notes", structure = SyncReviewStructure(structuralSnapshot("Edited note"), false,
            dependencyFieldId = "notes"))
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), before,
            listOf(SyncReviewAlternative(0, SyncReviewDisplay(null)), SyncReviewAlternative(1, edited)))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithTag("syncReview-0-1-inspect").performScrollTo().performClick()
        compose.onNodeWithText("Affected field and cards").assertExists()
        compose.onNodeWithTag("syncStructureContents").performScrollToIndex(2)
        compose.onNodeWithText("Edited note").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Keep the edited field and its values", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 1)), submitted) }
    }

    @Test fun choiceDependencyReviewLabelsOptionAndRequiresExplicitDecision() {
        val snapshot = structuralSnapshot("Original note")
        val field = snapshot.fields[1].copy(type = "CHOICE", name = "Rating", nameKey = "rating")
        val option = ChoiceOptionEntity("a", field.id, "A", "a", 0)
        val other = ChoiceOptionEntity("b", field.id, "B", "b", 1)
        val before = snapshot.copy(fields = listOf(snapshot.fields[0], field), choiceOptions = listOf(option, other),
            values = snapshot.values.map { if (it.fieldId == field.id) it.copy(textValue = null, choiceOptionId = option.id) else it })
        val edited = before.copy(choiceOptions = listOf(option.copy(label = "Top", labelKey = "top"), other))
        val conflict = SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.OPTION, "films", fieldId = field.id, optionId = option.id)
        fun display(s: CollectionSnapshot) = SyncReviewDisplay(field.name, structure = SyncReviewStructure(s, false,
            dependencyFieldId = field.id, dependencyOptionId = option.id))
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), display(before),
            listOf(SyncReviewAlternative(0, SyncReviewDisplay(null)), SyncReviewAlternative(1, display(edited))))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("A (choice option 1)", substring = true).assertExists()
        compose.onNodeWithText("Top (choice option 1)", substring = true).assertExists()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Permanently delete the choice option and its selections").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 0)), submitted) }
    }

    @Test fun layoutReviewShowsOrderedRolesAndRequiresExplicitChoice() {
        val title = FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true)
        val notes = FieldEntity("notes", "films", "Notes", "notes", "LONG_TEXT", 1, true)
        val conflict = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.TEMPLATE, "films")
        fun display(fields: List<FieldEntity>, secondary: String?) = SyncReviewDisplay(null,
            templateLayout = SyncReviewTemplateLayout(fields, secondary))
        val before = display(listOf(title,notes), null)
        val promoted = display(listOf(notes.copy(position = 0, isPrimary = true), title.copy(position = 1, isPrimary = false)), null)
        val secondary = display(listOf(title, notes), notes.id)
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), before,
            listOf(SyncReviewAlternative(0, promoted), SyncReviewAlternative(1, secondary)))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Competing template layouts").assertExists()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Notes (field 1) (Notepad) - Primary field", substring = true).assertExists()
        compose.onNodeWithText("Notes (field 2) (Notepad) - Secondary field", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 1)), submitted) }
    }

    @Test fun collectionOrderReviewShowsNumberedNamesAndRequiresExplicitChoice() {
        val conflict = SyncConflict(SyncConflictKind.COLLECTION_ORDER, SyncTarget.ORDER)
        fun display(vararg labels: String) = SyncReviewDisplay(null, orderedLabels = labels.toList())
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "", emptyList(), display("Films", "Series", "Anime"),
            listOf(SyncReviewAlternative(0, display("Series", "Films", "Anime")), SyncReviewAlternative(1, display("Films", "Anime", "Series"))))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Competing collection orders").assertExists()
        compose.onNodeWithText("1. Films\n2. Series\n3. Anime", substring = true).assertExists()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("1. Films\n2. Anime\n3. Series").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 1)), submitted) }
    }

    @Test fun choiceOrderReviewShowsFieldAndActualMergedLabels() {
        val conflict = SyncConflict(SyncConflictKind.ENTRY_ORDER, SyncTarget.FIELD, "films", fieldId = field.id)
        fun display(vararg labels: String) = SyncReviewDisplay(null, field, orderedLabels = labels.toList())
        val current = review.copy(items = listOf(SyncReviewItem(conflict, "Films", emptyList(), display("A", "B", "C"),
            listOf(SyncReviewAlternative(0, display("B", "Top", "C")), SyncReviewAlternative(1, display("Top", "C", "B"))))))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("Competing choice orders: Rating (field 2)").assertExists()
        compose.onNodeWithText("1. A\n2. B\n3. C", substring = true).assertExists()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithText("Rating (field 2)\n1. Top\n2. C\n3. B").performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 1)), submitted) }
    }


    @Test fun completeCollectionReviewRequiresInspectingEveryVersionAndExplicitSelection() {
        val conflict = SyncConflict(SyncConflictKind.INVALID_COMBINATION, SyncTarget.COLLECTION, "films")
        fun display(note: String) = structuralSnapshot(note).structureDisplay()
        val current = review.copy(general = true, items = listOf(SyncReviewItem(conflict, "[1] Films", emptyList(),
            SyncReviewDisplay(null), listOf(SyncReviewAlternative(0, display("Left note"), combined = true),
                SyncReviewAlternative(1, display("Right note"))), completeCollection = true, baseKnown = false)))
        var submitted: SyncResolutionRequest? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(current, false, null, {}, { submitted = it })
            } }
        }
        compose.onNodeWithText("No proven common version for this review.").assertExists()
        compose.onNodeWithText("Each choice replaces the entire affected collection", substring = true).assertExists()
        compose.onNodeWithText("1. Combined result", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithTag("syncReview-0-0-inspect").performScrollTo().performClick()
        compose.onNodeWithTag("syncStructureContents").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.onNodeWithTag("syncReview-0-1-inspect").performScrollTo().performClick()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(SyncResolutionRequest(current, mapOf(conflict to 0)), submitted) }
    }

    @Test fun invalidPreciseCombinationOffersCompleteReviewWithoutSubmitting() {
        var opened = false
        var submitted = false
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                SyncConflictReviewDialog(review, false, com.valenting.ratinglist.R.string.sync_resolution_invalid, {},
                    { submitted = true }, onCompleteReview = { opened = true })
            } }
        }
        compose.onNodeWithText("Review complete collections").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(opened); assertFalse(submitted) }
    }

}
