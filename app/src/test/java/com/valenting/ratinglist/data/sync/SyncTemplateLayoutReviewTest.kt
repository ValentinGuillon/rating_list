package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import org.junit.Assert.*
import org.junit.Test

class SyncTemplateLayoutReviewTest {
    private val initial = syncCollection()
    private val title = initial.fields[0].id
    private val notes = initial.fields[1].id
    private val extra = FieldEntity(syncId(210), initial.collection.id, "Extra", "extra", "TEXT", 2, true)
    private val rating = FieldEntity(syncId(211), initial.collection.id, "Rating", "rating", "CHOICE", 3, true)
    private val first = ChoiceOptionEntity(syncId(212), rating.id, "A", "a", 0)
    private val second = ChoiceOptionEntity(syncId(213), rating.id, "B", "b", 1)
    private val base = initial.copy(fields = initial.fields + listOf(extra, rating), choiceOptions = listOf(first, second))
    private val scope = SyncScope(syncId(1), syncId(2))
    private fun CollectionSnapshot.order() = fields.filterNot { it.archived }.sortedBy { it.position }.map { it.id }
    private fun CollectionSnapshot.roles(order: List<String> = order(), secondary: String? = collection.secondaryFieldId): CollectionSnapshot {
        val archived = fields.filter { it.archived }.sortedBy { it.position }.map { it.id }
        val positions = (order + archived).withIndex().associate { it.value to it.index }
        return copy(collection = collection.copy(secondaryFieldId = secondary), fields = fields.map {
            it.copy(position = positions.getValue(it.id), isPrimary = it.id == order.first(),
                sortable = it.sortable || it.id == order.first())
        })
    }
    private fun CollectionSnapshot.promote(id: String) = roles(listOf(id) + order().filterNot { it == id },
        collection.secondaryFieldId?.takeUnless { it == id })
    private fun conflict(before: CollectionSnapshot, vararg branches: CollectionSnapshot): SyncPlan.Conflicted {
        val root = SyncCommit.create(scope, emptyList(), shared(before))
        val commits = branches.map { SyncCommit.create(scope, listOf(root.id), shared(it)) }
        return SyncHistory.plan(scope, listOf(root) + commits) as SyncPlan.Conflicted
    }
    private fun resolve(plan: SyncPlan.Conflicted, alternative: SyncReviewAlternative): CollectionSnapshot {
        val item = plan.reviewItems()!!.single()
        val merged = SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content }, mapOf(item.conflict to alternative.inputIndex))
            as SyncMergeResult.Merged
        val result = merged.content.collections.single()
        val display = alternative.display.templateLayout!!
        assertEquals(result.fields.sortedWith(compareBy({ it.archived }, { it.position }, { it.id })), display.fields)
        assertEquals(result.collection.secondaryFieldId, display.secondaryId)
        return result
    }
    @Test fun competingPrimaryLayoutsPreserveIndependentValuesLabelsAndChoiceChanges() {
        val left = base.promote(notes).text(title, "Independent title").let { s -> s.copy(fields = s.fields.map {
            if (it.id == extra.id) it.copy(name = "Renamed extra", nameKey = "renamed extra") else it
        }) }
        val right = base.promote(extra.id).text(notes, "Independent notes").copy(choiceOptions = listOf(first.copy(label = "Top", labelKey = "top"), second))
        val plan = conflict(base, left, right)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.TEMPLATE, item.conflict.target)
        assertEquals(setOf(notes, extra.id), item.alternatives.map { it.display.templateLayout!!.fields.single { f -> f.isPrimary }.id }.toSet())
        assertEquals(plan.reviewItems(), conflict(base, right, left).reviewItems())
        for (choice in item.alternatives) {
            val result = resolve(plan, choice)
            assertEquals(choice.display.templateLayout!!.fields.first().id, result.order().first())
            assertEquals("Independent title", result.values.single { it.fieldId == title }.textValue)
            assertEquals("Independent notes", result.values.single { it.fieldId == notes }.textValue)
            assertEquals("Renamed extra", result.fields.single { it.id == extra.id }.name)
            assertEquals("Top", result.choiceOptions.single { it.id == first.id }.label)
            assertEquals(base.cards, result.cards)
        }
    }

    @Test fun competingSecondaryChoicesRetainAnIndependentFieldReorder() {
        val reordered = listOf(title, rating.id, notes, extra.id)
        val plan = conflict(base, base.roles(secondary = notes), base.roles(secondary = extra.id), base.roles(reordered))
        val item = plan.reviewItems()!!.single()
        assertEquals(setOf(notes, extra.id), item.alternatives.map { it.display.templateLayout!!.secondaryId }.toSet())
        for (choice in item.alternatives) assertEquals(reordered, resolve(plan, choice).order())
        val unchanged = plan.tips.indexOfFirst { it.content.collections.single().collection.secondaryFieldId == null }
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(item.conflict to unchanged)) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun promotingAndSelectingSameFieldAsSecondaryRequiresCoherentRoles() {
        val plan = conflict(base, base.promote(notes), base.roles(secondary = notes))
        val item = plan.reviewItems()!!.single()
        assertEquals(2, item.alternatives.size)
        val outcomes = item.alternatives.map { choice -> resolve(plan, choice) }.map { it.order().first() to it.collection.secondaryFieldId }.toSet()
        assertEquals(setOf(notes to null, title to notes), outcomes)
    }

    @Test fun competingPromotionsDoNotPropagateAutomaticSecondaryClearFromLosingLayout() {
        val before = base.roles(secondary = notes)
        val plan = conflict(before, before.promote(notes), before.promote(extra.id))
        val outcomes = plan.reviewItems()!!.single().alternatives.map { resolve(plan, it) }
            .map { it.order().first() to it.collection.secondaryFieldId }.toSet()
        assertEquals(setOf(notes to null, extra.id to notes), outcomes)
    }

    @Test fun competingFieldOrdersRetainCompatibleSecondaryAndNewCard() {
        val leftOrder = listOf(title, extra.id, notes, rating.id)
        val rightOrder = listOf(title, notes, rating.id, extra.id)
        val added = CardEntity(syncId(800), base.collection.id, 42)
        val right = base.roles(rightOrder, notes).copy(cards = base.cards + added,
            values = base.values + base.values.first().copy(cardId = added.id, textValue = "New card"))
        val plan = conflict(base, base.roles(leftOrder), right)
        val item = plan.reviewItems()!!.single()
        assertEquals(setOf(leftOrder, rightOrder), item.alternatives.map { resolve(plan, it).order() }.toSet())
        for (choice in item.alternatives) {
            val result = resolve(plan, choice)
            assertEquals(notes, result.collection.secondaryFieldId)
            assertEquals(setOf(base.cards.single().id, added.id), result.cards.map { it.id }.toSet())
            assertEquals("New card", result.values.single { it.cardId == added.id }.textValue)
        }
    }

    @Test fun compatibleArchivedOrderSurvivesEitherActiveOrderChoice() {
        val archivedA = extra.copy(id = syncId(220), name = "Archived A", nameKey = "archived a", archived = true, position = 4)
        val archivedB = extra.copy(id = syncId(221), name = "Archived B", nameKey = "archived b", archived = true, position = 5)
        val before = base.copy(fields = base.fields + listOf(archivedA, archivedB))
        val archivedOrder = before.copy(fields = before.fields.map {
            when (it.id) { archivedA.id -> it.copy(position = 5); archivedB.id -> it.copy(position = 4); else -> it }
        })
        val plan = conflict(before, before.promote(notes), before.promote(extra.id), archivedOrder)
        for (choice in plan.reviewItems()!!.single().alternatives) {
            val result = resolve(plan, choice)
            assertEquals(listOf(archivedB.id, archivedA.id), result.fields.filter { it.archived }.sortedBy { it.position }.map { it.id })
        }
    }

    @Test fun distinctOverlappingComponentsAndChangedMembershipRemainBlocked() {
        val left = base.roles(listOf(title, extra.id, notes, rating.id), notes)
        val right = base.roles(listOf(title, notes, rating.id, extra.id), extra.id)
        assertNull(conflict(base, left, right).reviewItems())
        val extraField = extra.copy(id = syncId(900), name = "Added field", nameKey = "added field", position = 4)
        val changed = base.promote(extra.id).let { it.copy(fields = it.fields + extraField) }
        assertNull(conflict(base, base.promote(notes), changed).reviewItems())
    }

    @Test fun indistinguishableFieldsAndAnotherSameCollectionConflictRemainBlocked() {
        val duplicate = base.copy(fields = base.fields.map { if (it.id == extra.id) it.copy(name = "Title", nameKey = "title") else it })
        assertNull(conflict(duplicate, duplicate.promote(notes), duplicate.promote(extra.id)).reviewItems())
        assertNull(conflict(base, base.promote(notes).text(title, "A"), base.promote(extra.id).text(title, "B")).reviewItems())
    }

    @Test fun incompatibleSortabilityCannotBeSilentlyOverriddenAndFabricatedSelectionIsRejected() {
        val right = base.promote(extra.id).let { s -> s.copy(fields = s.fields.map { if (it.id == notes) it.copy(sortable = false) else it }) }
        assertNull(conflict(base, base.promote(notes), right).reviewItems())
        val plan = conflict(base, base.promote(notes), base.promote(extra.id))
        val item = plan.reviewItems()!!.single()
        val wrong = item.conflict.copy(fieldId = notes)
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(wrong to item.alternatives.first().inputIndex)) }.exceptionOrNull() is SyncResolutionInvalid)
    }
}
