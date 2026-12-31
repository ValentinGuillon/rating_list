package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import org.junit.Assert.*
import org.junit.Test

class SyncResolutionReviewTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val base = syncCollection()
    private val title = base.fields[0].id
    private val notes = base.fields[1].id
    private val root = SyncCommit.create(scope, emptyList(), shared(base))
    private fun edit(content: SyncContent, parent: SyncCommit = root) = SyncCommit.create(scope, listOf(parent.id), content)
    private fun plan(vararg commits: SyncCommit) = SyncHistory.plan(scope, listOf(root) + commits) as SyncPlan.Conflicted
    private fun merge(conflict: SyncPlan.Conflicted, choices: Map<SyncConflict, Int>) =
        SyncMerge.mergeReviewed(conflict.base.content, conflict.tips.map { it.content }, choices)
    private fun choose(conflict: SyncPlan.Conflicted, value: String): Pair<SyncConflict, Int> {
        val item = conflict.reviewItems()!!.single { item -> item.alternatives.any { it.display.raw == value } }
        return item.conflict to item.alternatives.single { it.display.raw == value }.inputIndex
    }

    @Test fun independentlyReviewedSlotsPreserveOtherChangesAndUseCanonicalFrontier() {
        val a = edit(shared(base.text(title, "Title A").text(notes, "Notes A").rename("New collection name")))
        val b = edit(shared(base.text(title, "Title B").text(notes, "Notes B")))
        val c = edit(shared(base, syncCollection(300, 2)))
        val conflict = plan(b, c, a)
        assertEquals(conflict, plan(c, a, b))
        val items = conflict.reviewItems()!!
        assertEquals(2, items.size)
        assertEquals(setOf("Title A", "Title B"), items.single { it.conflict.fieldId == title }.alternatives.map { it.display.raw }.toSet())
        val choices = mapOf(choose(conflict, "Title A"), choose(conflict, "Notes B"))
        val merged = (merge(conflict, choices) as SyncMergeResult.Merged).content
        assertEquals(shared(base.text(title, "Title A").text(notes, "Notes B").rename("New collection name"), syncCollection(300, 2)), merged)
        val resolution = (SyncHistory.resolveReviewedProfile(scope, listOf(root, a, b, c), conflict.conflictId, merged) as SyncPlan.Ready).commit
        assertEquals(SyncCommitKind.RESOLUTION, resolution.kind)
        assertEquals(SyncPlan.Ready(resolution, false), SyncHistory.plan(scope, listOf(c, resolution, a, root, b)))
    }

    @Test fun nameConflictRetainsIndependentValueChange() {
        val a = edit(shared(base.rename("Films A").text(notes, "Independent edit")))
        val b = edit(shared(base.rename("Films B")))
        val conflict = plan(a, b)
        val item = conflict.reviewItems()!!.single()
        assertEquals(SyncTarget.NAME, item.conflict.target)
        assertEquals("Films", item.before.raw)
        val merged = merge(conflict, mapOf(choose(conflict, "Films B"))) as SyncMergeResult.Merged
        assertEquals(shared(base.rename("Films B").text(notes, "Independent edit")), merged.content)
    }

    @Test fun unchangedAndMissingSelectionsCannotChooseImplicitWinner() {
        val a = edit(shared(base.text(title, "A").text(notes, "A notes")))
        val b = edit(shared(base.text(title, "B").text(notes, "B notes")))
        val c = edit(shared(base.rename("Independent name")))
        val conflict = plan(a, b, c)
        val selected = choose(conflict, "A")
        assertTrue(merge(conflict, mapOf(selected)) is SyncMergeResult.Conflicted)
        val unchanged = conflict.tips.indexOf(c)
        assertTrue(runCatching { merge(conflict, mapOf(selected.first to unchanged, choose(conflict, "B notes"))) }.exceptionOrNull() is SyncResolutionInvalid)
        assertTrue(runCatching { merge(conflict, mapOf(selected.first to -1, choose(conflict, "B notes"))) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun combinationThatClearsAllCardValuesIsNotMaterializable() {
        val a = edit(shared(base.text(title, null).text(notes, "Edited notes")))
        val b = edit(shared(base.text(title, "Edited title").text(notes, null)))
        val conflict = plan(a, b)
        val items = conflict.reviewItems()!!
        val choices = items.associate { it.conflict to it.alternatives.single { a -> a.display.raw == null }.inputIndex }
        assertTrue(merge(conflict, choices) is SyncMergeResult.Conflicted)
    }

    @Test fun nestedConflictCannotBeReviewedAsFlatInputs() {
        val ancestor = edit(shared(base.text(title, "Changed title")))
        val a = edit(shared(base.text(title, "Changed title").text(notes, "A")), ancestor)
        val b = edit(shared(base.text(title, "Changed title").text(notes, "B")), ancestor)
        val other = edit(shared(base.rename("Independent name")))
        assertNull(plan(ancestor, a, b, other).reviewItems())
    }

    @Test fun choiceLabelsAreResolvedByIdAndChangedScaleIsNotSilentlyReinterpreted() {
        val field = base.fields[1].copy(type = "CHOICE")
        val options = listOf("B", "A", "S").mapIndexed { i, label ->
            ChoiceOptionEntity(syncId(200L + i), field.id, label, CollectionRules.nameKey(label), i)
        }
        val initial = base.copy(fields = listOf(base.fields[0], field), choiceOptions = options,
            values = base.values.map { if (it.fieldId == field.id) it.copy(textValue = null, choiceOptionId = options[0].id) else it })
        fun choice(index: Int) = initial.copy(values = initial.values.map { if (it.fieldId == field.id) it.copy(choiceOptionId = options[index].id) else it })
        val start = SyncCommit.create(scope, emptyList(), shared(initial))
        val a = edit(shared(choice(1)), start)
        val b = edit(shared(choice(2)), start)
        val conflict = SyncHistory.plan(scope, listOf(start, a, b)) as SyncPlan.Conflicted
        val item = conflict.reviewItems()!!.single()
        assertEquals(setOf(options[1].id, options[2].id), item.alternatives.map { it.display.raw }.toSet())
        assertEquals(options, item.before.options)
        val selected = item.alternatives.single { it.display.raw == options[2].id }
        assertEquals(shared(choice(2)), (merge(conflict, mapOf(item.conflict to selected.inputIndex)) as SyncMergeResult.Merged).content)
        val renamed = choice(2).copy(choiceOptions = options.map { if (it.id == options[2].id) it.copy(label = "Other", labelKey = "other") else it })
        val changedScale = edit(shared(renamed), start)
        assertNull((SyncHistory.plan(scope, listOf(start, a, changedScale)) as SyncPlan.Conflicted).reviewItems())
    }

    @Test fun duplicateCardTitlesUseAdditionalContextButIdenticalCardsAndCollectionNamesWait() {
        val original = base.cards.single()
        val duplicate = original.copy(id = syncId(155))
        val identical = base.copy(cards = base.cards + duplicate, values = base.values + base.values.map { it.copy(cardId = duplicate.id) })
        fun conflict(initial: CollectionSnapshot, other: CollectionSnapshot? = null): SyncPlan.Conflicted {
            fun content(s: CollectionSnapshot) = if (other == null) shared(s) else shared(s, other)
            val start = SyncCommit.create(scope, emptyList(), content(initial))
            fun changed(text: String) = initial.copy(values = initial.values.map { v ->
                if (v.cardId == original.id && v.fieldId == notes) v.copy(textValue = text) else v
            })
            val a = edit(content(changed("A notes")), start)
            val b = edit(content(changed("B notes")), start)
            return SyncHistory.plan(scope, listOf(start, a, b)) as SyncPlan.Conflicted
        }
        assertNull(conflict(identical).reviewItems())
        val distinct = identical.copy(values = identical.values.map { v ->
            if (v.cardId == duplicate.id && v.fieldId == notes) v.copy(textValue = "Other card's notes") else v
        })
        val review = conflict(distinct).reviewItems()!!.single()
        assertEquals(listOf("Title", "Notes"), review.cardContext.map { it.raw })
        assertNull(conflict(base, syncCollection(300, 2)).reviewItems())
    }


    private val dateField = base.fields[1].copy(type = "DATE", name = "Dates", nameKey = "dates")
    private val firstDate = DateEntryMetadata(syncId(701))
    private val secondDate = DateEntryMetadata(syncId(702))
    private fun dates(vararg entries: Pair<String, DateEntryMetadata>): CollectionSnapshot = base.copy(
        fields = listOf(base.fields.first(), dateField), values = base.values.filter { it.fieldId != notes } +
            listOfNotNull(entries.takeIf { it.isNotEmpty() }?.let { rows ->
                FieldValueEntity(base.cards.single().id, dateField.id, base.collection.id,
                    textValue = rows.joinToString(",") { it.first },
                    dateEntryMetadata = DateEntryMetadataCodec.encode(rows.map { it.second }))
            }))
    private fun reminder(day: Int = 25, offset: Long = 0) = DateReminder(PartialDate.decode("@1/12/$day/9/0/0"), true, offset, true, null)
    private fun conflict(before: CollectionSnapshot, vararg branches: CollectionSnapshot): SyncPlan.Conflicted {
        val start = SyncCommit.create(scope, emptyList(), shared(before))
        return SyncHistory.plan(scope, listOf(start) + branches.map { edit(shared(it), start) }) as SyncPlan.Conflicted
    }
    private fun resultDates(result: SyncMergeResult): List<SyncDateOccurrence> = syncDateOccurrences(
        (result as SyncMergeResult.Merged).content.collections.single().values.singleOrNull { it.fieldId == dateField.id })

    @Test fun conflictingReminderChoicesRetainCompatibleDateAndOtherOccurrenceChanges() {
        val before = dates("@1/12/25" to firstDate, "@1/12/25" to secondDate)
        val left = dates("@1/12/26" to firstDate, "@1/12/25" to secondDate.copy(reminder = reminder(offset = 60)))
        val right = dates("@1/12/25" to firstDate, "@1/12/25" to secondDate.copy(reminder = reminder(offset = 3600)))
        val third = dates("@1/12/25" to firstDate, "@1/12/25/9" to secondDate).rename("New collection name")
        val plan = conflict(before, left, right, third)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.DATE_ENTRY, item.conflict.target)
        assertEquals(secondDate.id, item.conflict.dateEntryId)
        assertEquals(2, item.originalEntryPosition)
        assertEquals(secondDate, item.before.dateEntries.single())
        assertEquals(setOf("@1/12/25/9"), item.alternatives.map { it.display.raw }.toSet())
        val selected = item.alternatives.single { it.display.dateEntries.single().reminder?.offsetSeconds == 3600L }
        val result = merge(plan, mapOf(item.conflict to selected.inputIndex))
        assertEquals(listOf(SyncDateOccurrence("@1/12/26", firstDate),
            SyncDateOccurrence("@1/12/25/9", secondDate.copy(reminder = reminder(offset = 3600)))), resultDates(result))
        assertEquals("New collection name", (result as SyncMergeResult.Merged).content.collections.single().collection.name)
        val unchanged = plan.tips.indexOfFirst { it.content == shared(third) }
        assertTrue(runCatching { merge(plan, mapOf(item.conflict to unchanged)) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun competingDateAndReminderPairsAreReviewedTogetherWithoutDoubleConsumingAChoice() {
        val before = dates("@1/12/25" to firstDate, "2000" to secondDate)
        val left = dates("@1/12/26" to firstDate.copy(reminder = reminder(26)), "2000" to secondDate)
        val right = dates("@1/12/27" to firstDate.copy(reminder = reminder(27)), "2001" to secondDate)
        val plan = conflict(before, left, right)
        val item = plan.reviewItems()!!.single()
        val selected = item.alternatives.single { it.display.raw == "@1/12/26" }
        assertEquals(reminder(26), selected.display.dateEntries.single().reminder)
        assertEquals(listOf(SyncDateOccurrence("@1/12/26", firstDate.copy(reminder = reminder(26))),
            SyncDateOccurrence("2001", secondDate)), resultDates(merge(plan, mapOf(item.conflict to selected.inputIndex))))
    }

    @Test fun newlyIncompatibleDateAndReminderCombinationOffersTheActualOriginalPairs() {
        val before = dates("@1/12/25" to firstDate)
        val left = dates("@1/12/26" to firstDate)
        val right = dates("@1/12/25" to firstDate.copy(reminder = reminder()))
        val plan = conflict(before, left, right)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncConflictKind.INVALID_COMBINATION, item.conflict.kind)
        for (alt in item.alternatives) {
            val result = resultDates(merge(plan, mapOf(item.conflict to alt.inputIndex))).single()
            assertEquals(alt.display.raw, result.token)
            assertEquals(alt.display.dateEntries.single(), result.metadata)
            assertTrue(result.metadata.reminder?.matchesDate(PartialDate.decode(result.token)) != false)
        }
    }

    @Test fun incompatibleCandidateDoesNotSilentlyHideAnAlternative() {
        val before = dates("@1/12/25" to firstDate)
        val left = dates("@1/12/25/9" to firstDate)
        val right = dates("@1/12/26" to firstDate)
        val third = dates("@1/12/25" to firstDate.copy(reminder = reminder()))
        assertNull(conflict(before, left, right, third).reviewItems())
    }

    @Test fun entireDateSlotClearVersusReplacementRetainsAlignedMetadata() {
        val before = dates("2000" to firstDate)
        val replacement = dates("@1/12/25" to secondDate.copy(reminder = reminder()))
        val plan = conflict(before, dates(), replacement)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.VALUE, item.conflict.target)
        assertNull(item.originalEntryPosition)
        val cleared = item.alternatives.single { it.display.raw == null }
        val retained = item.alternatives.single { it.display.raw != null }
        assertTrue(cleared.display.dateEntries.isEmpty())
        assertEquals(emptyList<SyncDateOccurrence>(), resultDates(merge(plan, mapOf(item.conflict to cleared.inputIndex))))
        assertEquals(listOf(SyncDateOccurrence("@1/12/25", secondDate.copy(reminder = reminder()))),
            resultDates(merge(plan, mapOf(item.conflict to retained.inputIndex))))
    }

    @Test fun identicalDisplayedDatesCannotDistinguishCardsByTheirHiddenOccurrenceIds() {
        val original = dates("2000" to firstDate)
        val card = original.cards.single().copy(id = syncId(810))
        val before = original.copy(cards = original.cards + card, values = original.values + original.values.map {
            if (it.fieldId == notes) it.copy(cardId = card.id, dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(secondDate)))
            else it.copy(cardId = card.id)
        })
        fun change(token: String) = before.copy(values = before.values.map {
            if (it.cardId == original.cards.single().id && it.fieldId == notes) it.copy(textValue = token) else it
        })
        assertNull(conflict(before, change("2001"), change("2002")).reviewItems())
    }

    @Test fun imageAlternativesExposeEveryOriginalInSavedOrderAndRetainCompatibleEdits() {
        val imageField = base.fields[1].copy(type = "IMAGES")
        val h1 = "a".repeat(64); val h2 = "b".repeat(64); val h3 = "c".repeat(64); val h4 = "d".repeat(64)
        fun images(vararg hashes: String) = base.copy(fields = listOf(base.fields.first(), imageField),
            values = base.values.map { if (it.fieldId == imageField.id) it.copy(textValue = hashes.joinToString(",")) else it })
        val before = images(h1, h2)
        val left = images(h2, h3).rename("New collection name")
        val right = images(h4, h1)
        val plan = conflict(before, left, right)
        val item = plan.reviewItems()!!.single()
        assertEquals(listOf(h1, h2), item.before.imageHashes)
        val selected = item.alternatives.single { it.display.imageHashes == listOf(h4, h1) }
        assertEquals(setOf(listOf(h2, h3), listOf(h4, h1)), item.alternatives.map { it.display.imageHashes }.toSet())
        assertEquals(shared(right.rename("New collection name")), (merge(plan, mapOf(item.conflict to selected.inputIndex)) as SyncMergeResult.Merged).content)
        assertNull(conflict(before, images(h1, h2, h3, h4), images(h1, h2, h4, h3)).reviewItems())
    }

    @Test fun reviewedCardDeletionOrRetentionPreservesIndependentChanges() {
        val otherCard = base.cards.single().copy(id = syncId(901))
        val initial = base.copy(cards = base.cards + otherCard, values = base.values + base.values.map {
            it.copy(cardId = otherCard.id, textValue = if (it.fieldId == title) "Other card" else "Other notes")
        })
        val cardId = base.cards.single().id
        val deleted = initial.copy(cards = listOf(otherCard), values = initial.values.filter { it.cardId == otherCard.id }.map {
            if (it.fieldId == notes) it.copy(textValue = "Independent other edit") else it
        })
        val edited = initial.rename("Renamed films").copy(values = initial.values.map {
            if (it.cardId == cardId && it.fieldId == notes) it.copy(textValue = "Edited notes") else it
        })
        val plan = conflict(initial, deleted, edited)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.CARD, base.collection.id, cardId), item.conflict)
        assertEquals(listOf(base.cards.single()), item.before.structure!!.snapshot.cards)
        val keep = item.alternatives.single { it.display.structure != null }
        val remove = item.alternatives.single { it.display.structure == null }
        assertEquals(listOf("Title", "Edited notes"), keep.display.structure!!.cardValues(cardId).map { it.raw })
        val kept = (merge(plan, mapOf(item.conflict to keep.inputIndex)) as SyncMergeResult.Merged).content.collections.single()
        assertEquals("Renamed films", kept.collection.name)
        assertEquals(setOf(cardId, otherCard.id), kept.cards.map { it.id }.toSet())
        assertEquals("Edited notes", kept.values.single { it.cardId == cardId && it.fieldId == notes }.textValue)
        assertEquals("Independent other edit", kept.values.single { it.cardId == otherCard.id && it.fieldId == notes }.textValue)
        assertEquals(shared(deleted.rename("Renamed films")), (merge(plan, mapOf(item.conflict to remove.inputIndex)) as SyncMergeResult.Merged).content)
    }

    @Test fun reviewedCollectionDeletionOrRetentionPreservesOtherCollectionsAndArchives() {
        val archivedNotes = base.fields.single { it.id == notes }.copy(archived = true)
        val initial = base.copy(fields = listOf(base.fields.first(), archivedNotes))
        val other = syncCollection(300, 2).rename("Series")
        val edited = initial.rename("Edited films").copy(collection = initial.rename("Edited films").collection.copy(archived = true))
        val start = SyncCommit.create(scope, emptyList(), shared(initial, other))
        val a = edit(shared(other.rename("Series edited")), start)
        val b = edit(shared(edited, other), start)
        val plan = SyncHistory.plan(scope, listOf(start, a, b)) as SyncPlan.Conflicted
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.COLLECTION, item.conflict.target)
        assertFalse(item.before.structure!!.cardOnly)
        val keep = item.alternatives.single { it.display.structure != null }
        val remove = item.alternatives.single { it.display.structure == null }
        assertEquals(shared(edited).collections.single(), keep.display.structure!!.snapshot)
        assertTrue(keep.display.structure!!.snapshot.collection.archived)
        assertTrue(keep.display.structure!!.cardValues(initial.cards.single().id).last().field!!.archived)
        assertEquals(shared(edited, other.rename("Series edited")), (merge(plan, mapOf(item.conflict to keep.inputIndex)) as SyncMergeResult.Merged).content)
        assertEquals(shared(other.rename("Series edited")), (merge(plan, mapOf(item.conflict to remove.inputIndex)) as SyncMergeResult.Merged).content)
    }

    @Test fun structuralReviewNeverDropsDistinctSurvivingEditsFromAnotherReplica() {
        val deleted = base.copy(cards = emptyList(), values = emptyList())
        val a = edit(shared(deleted))
        val b = edit(shared(base.text(title, "New title")))
        val c = edit(shared(base.text(notes, "New notes")))
        val plan = plan(a, b, c)
        assertNull(plan.reviewItems())
        val key = plan.conflicts.single()
        for (index in plan.tips.indices) assertTrue(runCatching { merge(plan, mapOf(key to index)) }.exceptionOrNull() is SyncResolutionInvalid)
        val collectionPlan = plan(edit(shared()), b, c)
        assertNull(collectionPlan.reviewItems())
        for (index in collectionPlan.tips.indices) assertTrue(runCatching { merge(collectionPlan, mapOf(collectionPlan.conflicts.single() to index)) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun structuralReviewAllowsUnchangedSurvivorButCannotSelectIt() {
        val removed = base.copy(cards = emptyList(), values = emptyList())
        val edited = base.text(notes, "Changed notes")
        val unchanged = edit(shared(base.rename("Independent name")))
        val plan = plan(edit(shared(removed)), edit(shared(edited)), unchanged)
        val item = plan.reviewItems()!!.single()
        assertEquals(2, item.alternatives.size)
        assertTrue(item.alternatives.none { it.inputIndex == plan.tips.indexOf(unchanged) })
        val keep = item.alternatives.single { it.display.structure != null }
        assertEquals(shared(edited.rename("Independent name")), (merge(plan, mapOf(item.conflict to keep.inputIndex)) as SyncMergeResult.Merged).content)
        assertTrue(runCatching { merge(plan, mapOf(item.conflict to plan.tips.indexOf(unchanged))) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun structuralCardReviewBlocksChangedTemplateAndIndistinguishableCards() {
        val removed = base.copy(cards = emptyList(), values = emptyList())
        val changedTemplate = base.copy(fields = base.fields.map { if (it.id == notes) it.copy(name = "Description", nameKey = "description") else it })
        assertNull(plan(edit(shared(removed)), edit(shared(changedTemplate.text(notes, "Changed")))).reviewItems())
        val other = base.cards.single().copy(id = syncId(905))
        val identical = base.copy(cards = base.cards + other, values = base.values + base.values.map { it.copy(cardId = other.id) })
        val a = identical.copy(cards = listOf(other), values = identical.values.filter { it.cardId == other.id })
        val b = identical.copy(values = identical.values.map { if (it.cardId == base.cards.single().id && it.fieldId == notes) it.copy(textValue = "Changed") else it })
        assertNull(conflict(identical, a, b).reviewItems())
    }

    @Test fun structuralReviewsIncludeArchivedAndEditedOriginalImagesInVerificationSet() {
        val h1 = "a".repeat(64); val h2 = "b".repeat(64)
        val imageField = base.fields[1].copy(type = "IMAGES", archived = true)
        val initial = base.copy(fields = listOf(base.fields.first(), imageField), values = base.values.map {
            if (it.fieldId == notes) it.copy(textValue = h1) else it
        })
        val edited = initial.text(notes, h2)
        val plan = conflict(initial, initial.copy(cards = emptyList(), values = emptyList()), edited)
        val item = plan.reviewItems()!!.single()
        val review = SyncResolutionReview("account", "debug", "replica", "commit", "state", plan.conflictId, listOf(item))
        assertEquals(setOf(h1, h2), review.imageHashes)
        assertEquals(setOf(h2), review.requiredImageHashes(emptySet()))
        assertEquals(setOf(h2), review.requiredImageHashes(setOf(h2)))
        assertEquals(setOf(h1, h2), review.requiredImageHashes(setOf(h1, h2)))
        val keep = item.alternatives.single { it.display.structure != null }
        assertEquals(listOf(h2), keep.display.structure!!.cardValues(initial.cards.single().id).last().imageHashes)
    }
}
