package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.ImageValues
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.TagValues

internal enum class SyncConflictKind { CONCURRENT_CHANGE, DELETE_EDIT, COLLECTION_ORDER, ENTRY_ORDER, INVALID_COMBINATION }
internal enum class SyncTarget { PROFILE, ORDER, COLLECTION, NAME, ARCHIVE, TEMPLATE, CARD, VALUE, FIELD, OPTION, DATE_ENTRY }
internal data class SyncConflict(val kind: SyncConflictKind, val target: SyncTarget,
    val collectionId: String? = null, val cardId: String? = null, val fieldId: String? = null,
    val optionId: String? = null, val dateEntryId: String? = null)

internal sealed interface SyncMergeResult {
    data class Merged(val content: SyncContent) : SyncMergeResult
    data class Conflicted(val conflicts: List<SyncConflict>) : SyncMergeResult
}

/** Three-way (or independent n-way) snapshot merge, after causal-base proof.
 * Merge stable template and occurrence identities, not regenerated IDs or
 * displayed/normalized equality. Values without occurrence identities remain
 * atomic, except compatible additions of unique image hashes and exact tags. */
internal object SyncMerge {
    fun merge(base: SyncContent, tips: List<SyncContent>): SyncMergeResult {
        require(tips.size >= 2)
        return Merger().merge(base, tips)
    }

    /** The input order is the proven direct independent frontier, not a
     * regrouped/substituted history. Only exact reviewed conflict keys can
     * select a changed input; all other merge decisions remain unchanged. */
    fun mergeReviewed(base: SyncContent, tips: List<SyncContent>, selections: Map<SyncConflict, Int>): SyncMergeResult {
        require(tips.size >= 2 && selections.isNotEmpty())
        require(selections.keys.all {
            (it.kind == SyncConflictKind.CONCURRENT_CHANGE && it.target in setOf(SyncTarget.NAME, SyncTarget.VALUE, SyncTarget.DATE_ENTRY)) ||
                (it.kind == SyncConflictKind.INVALID_COMBINATION && it.target == SyncTarget.DATE_ENTRY) ||
                (it.kind == SyncConflictKind.DELETE_EDIT && it.target in setOf(SyncTarget.CARD, SyncTarget.COLLECTION, SyncTarget.FIELD, SyncTarget.OPTION)) ||
                (it.target == SyncTarget.ORDER && it.kind == SyncConflictKind.COLLECTION_ORDER) ||
                (it.target == SyncTarget.FIELD && it.kind == SyncConflictKind.ENTRY_ORDER) ||
                (it.target == SyncTarget.TEMPLATE && it.kind in setOf(SyncConflictKind.CONCURRENT_CHANGE,
                    SyncConflictKind.ENTRY_ORDER, SyncConflictKind.INVALID_COMBINATION))
        })
        val dependencySelections = selections.filterKeys { it.kind == SyncConflictKind.DELETE_EDIT && it.target in setOf(SyncTarget.FIELD, SyncTarget.OPTION) }
        val orderSelections = selections.filterKeys { it.target == SyncTarget.ORDER || (it.target == SyncTarget.FIELD && it.kind == SyncConflictKind.ENTRY_ORDER) }
        val layoutSelections = selections.filterKeys { it.target == SyncTarget.TEMPLATE }
        if (dependencySelections.isEmpty() && layoutSelections.isEmpty() && orderSelections.isEmpty()) return Merger(selections).merge(base, tips)
        val original = merge(base, tips) as? SyncMergeResult.Conflicted ?: throw SyncResolutionInvalid()
        val reviews = dependencyReviews(base, tips, original.conflicts)
        val layoutReviews = templateLayoutReviews(base, tips, original.conflicts)
        val orderReviews = orderReviews(base, tips, original.conflicts)
        val orders = orderSelections.map { (key, index) ->
            val review = orderReviews[key]?.takeIf { it.conflict == key } ?: throw SyncResolutionInvalid()
            review to index
        }
        val layouts = mutableMapOf<String, SyncTemplateLayout>()
        for ((key, index) in layoutSelections) {
            val id = key.collectionId ?: throw SyncResolutionInvalid()
            val review = layoutReviews[id]?.takeIf { it.conflict == key } ?: throw SyncResolutionInvalid()
            if (layouts.put(id, review.selected(index)) != null) throw SyncResolutionInvalid()
        }
        val projections = mutableMapOf<String, List<CollectionSnapshot>>()
        for ((key, index) in dependencySelections) {
            val id = key.collectionId ?: throw SyncResolutionInvalid()
            val review = reviews[id]?.takeIf { it.conflict == key } ?: throw SyncResolutionInvalid()
            if (id in layouts || projections.put(id, review.projected(index)) != null) throw SyncResolutionInvalid()
        }
        val inputs = (listOf(base) + tips).mapIndexed { i, content ->
            val projected = SyncContent.capture(content.collections.map { projections[it.collection.id]?.get(i) ?: it })
            orders.fold(projected) { current, (review, index) -> review.project(current, index) }
        }
        return Merger(selections - dependencySelections.keys - layoutSelections.keys - orderSelections.keys, layouts).merge(inputs.first(), inputs.drop(1))
    }

    /** Pure proof of a layout candidate; never a journal write. Actual
     * resolution must rederive the exact reviewed alternative above. */
    internal fun mergeTemplateLayouts(base: SyncContent, tips: List<SyncContent>, layouts: Map<String, SyncTemplateLayout>): SyncMergeResult =
        Merger(layouts = layouts).merge(base, tips)

    /** A complete candidate for exceptional review, never automatic merge.
     * Prefer an authored input ONLY for genuinely conflicting properties;
     * retain ordinary compatible changes and validate the resulting content.
     * If that input did not decide a conflict, or a dependency/invariant
     * remains unresolved, do not manufacture a candidate. */
    internal fun reviewCandidate(base: SyncContent, tips: List<SyncContent>, input: Int): SyncContent? {
        require(tips.size >= 2 && input in tips.indices)
        return (Merger(preferredInput = input).merge(base, tips) as? SyncMergeResult.Merged)?.content
    }

    private data class Template(val secondary: String?, val fields: List<FieldEntity>, val options: List<ChoiceOptionEntity>)
    private fun CollectionSnapshot.template() = Template(collection.secondaryFieldId, fields, choiceOptions)

    private class Merger(private val selections: Map<SyncConflict, Int> = emptyMap(),
        private val layouts: Map<String, SyncTemplateLayout> = emptyMap(),
        private val preferredInput: Int? = null) {
        private val conflicts = linkedSetOf<SyncConflict>()
        private val used = mutableSetOf<SyncConflict>()

        // Equal to base is unchanged. Identical concurrent changes coalesce.
        // On conflict use base ONLY as an internal placeholder; no candidate
        // is exposed if any conflict was recorded anywhere in the profile.
        private fun <T> choose(base: T, tips: List<T>, conflict: SyncConflict): T {
            val changes = tips.filter { it != base }.distinct()
            if (changes.isEmpty()) return base
            if (changes.size == 1) return changes.single()
            selections[conflict]?.let { index ->
                if (index !in tips.indices || tips[index] == base || !used.add(conflict)) throw SyncResolutionInvalid()
                if (conflict.kind == SyncConflictKind.DELETE_EDIT && conflict.target in setOf(SyncTarget.CARD, SyncTarget.COLLECTION) &&
                    structuralDeletionAlternatives(base, tips)?.any { it.first == index } != true) throw SyncResolutionInvalid()
                return tips[index]
            }
            // This branch is used only to construct a fully inspected
            // exceptional candidate, never by the normal automatic merge.
            preferredInput?.let { index ->
                if (tips[index] != base) return tips[index]
            }
            conflicts += conflict
            return base
        }

        private fun sequence(base: List<String>, tips: List<List<String>>, members: Set<String>): List<String>? =
            SyncSequence.merge(base, tips, members) ?: preferredInput?.let { index ->
                val candidate = tips[index].filter { it in members }
                candidate.takeIf { it.toSet() == members && it != base.filter { id -> id in members } }
            }

        private fun <K : Comparable<K>, T> keys(base: Map<K, T>, tips: List<Map<K, T>>) =
            (base.keys + tips.flatMap { it.keys }).sorted()

        fun merge(base: SyncContent, tips: List<SyncContent>): SyncMergeResult {
            val before = base.collections.associateBy { it.collection.id }
            val branches = tips.map { it.collections.associateBy { s -> s.collection.id } }
            val rows = keys(before, branches).mapNotNull { id ->
                collection(id, before[id], branches.map { it[id] })
            }
            if (conflicts.isNotEmpty()) return blocked()
            val ordered = order(before, branches, rows)
            if (conflicts.isNotEmpty()) return blocked()
            if (used != selections.keys) throw SyncResolutionInvalid()
            // Existing validation is the last line of defense: independent
            // changes can together create an empty card or an invalid FK.
            return try { SyncMergeResult.Merged(SyncContent.capture(ordered)) }
            catch (_: IllegalArgumentException) { invalid() }
            catch (_: IllegalStateException) { invalid() }
        }

        private fun blocked() = SyncMergeResult.Conflicted(frozen(conflicts))
        private fun invalid(): SyncMergeResult.Conflicted {
            conflicts += SyncConflict(SyncConflictKind.INVALID_COMBINATION, SyncTarget.PROFILE)
            return blocked()
        }

        private fun collection(id: String, base: CollectionSnapshot?, tips: List<CollectionSnapshot?>): CollectionSnapshot? {
            // Choosing to keep a deleted/edited collection permits merging
            // all surviving changes. The deleted branch contributes no
            // child edits. Only the exceptional explicit candidate uses
            // this projection; ordinary deletion conflicts stay unchanged.
            if (preferredInput != null && base != null && tips.any { it == null } && tips[preferredInput] != null &&
                tips.any { it != null && it != base }) return collection(id, base, tips.map { it ?: base })
            if (base == null || tips.any { it == null }) return choose(base, tips, SyncConflict(
                if (base == null) SyncConflictKind.CONCURRENT_CHANGE else SyncConflictKind.DELETE_EDIT, SyncTarget.COLLECTION, id))
            val present = tips.filterNotNull()
            val c = base.collection
            fun <T> property(target: SyncTarget, get: (CollectionSnapshot) -> T): T = choose(get(base), present.map(get),
                SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, target, id))
            val name = property(SyncTarget.NAME) { it.collection.name }
            val nameKey = com.valenting.ratinglist.domain.CollectionRules.nameKey(name)
            val archived = property(SyncTarget.ARCHIVE) { it.collection.archived }
            // A Boolean has at most one value different from its common base.
            // This can merge independently of content, archive and ordering.
            val hidden = property(SyncTarget.COLLECTION) { it.collection.hidden }
            val template = template(id, base.template(), present.map { it.template() })
            val position = choose(c.creationOrder, present.map { it.collection.creationOrder },
                SyncConflict(SyncConflictKind.COLLECTION_ORDER, SyncTarget.ORDER, id))
            checkDeletionDependencies(id, base, present)
            val beforeCards = base.cardContentMap()
            val branchCards = present.map { it.cardContentMap() }
            val fieldTypes = template.fields.associate { it.id to it.type }
            val cards = keys(beforeCards, branchCards).mapNotNull { key ->
                card(id, key, beforeCards[key], branchCards.map { it[key] }, fieldTypes)
            }
            return CollectionSnapshot(c.copy(name = name, nameKey = nameKey, archived = archived, hidden = hidden,
                creationOrder = position, secondaryFieldId = template.secondary), template.fields,
                cards.map { it.row }, cards.flatMap { it.values }, template.options)
        }

        /** Reconcile fields, role references and Choice scales by identity. The
         * fast path preserves every stored position for single/identical edits.
         * On a combined edit, only a valid complete template can be returned. */
        private fun template(id: String, base: Template, tips: List<Template>): Template {
            val changes = tips.filter { it != base }.distinct()
            if (changes.size <= 1) return changes.singleOrNull() ?: base
            val conflict = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.TEMPLATE, id)
            fun <T> prop(get: (Template) -> T) = choose(get(base), tips.map(get), conflict)
            val layout = layouts[id]
            val primary = layout?.primary ?: prop { t -> t.fields.single { it.isPrimary }.id }
            val secondary = if (layout != null) layout.secondary else prop { it.secondary }
            val before = base.fields.associateBy { it.id }
            val branches = tips.map { t -> t.fields.associateBy { it.id } }
            val fields = keys(before, branches).mapNotNull { key ->
                val b = before[key]
                val rows = branches.map { it[key] }
                val c = conflict.copy(target = SyncTarget.FIELD, fieldId = key)
                // Compare without positional shifts. The order merge separately
                // checks deletion versus deliberate reordering of the old ID.
                if (b == null || rows.any { it == null }) {
                    choose(b?.copy(position = 0), rows.map { it?.copy(position = 0) },
                        c.copy(kind = if (b == null) SyncConflictKind.CONCURRENT_CHANGE else SyncConflictKind.DELETE_EDIT))
                } else {
                    val present = rows.filterNotNull()
                    fun <T> fieldProp(get: (FieldEntity) -> T) = choose(get(b), present.map(get), c)
                    val name = fieldProp { it.name }
                    b.copy(name = name, nameKey = CollectionRules.nameKey(name),
                        type = fieldProp { it.type }, sortable = fieldProp { it.sortable }, archived = fieldProp { it.archived })
                }
            }.map { it.copy(isPrimary = it.id == primary) }
            val byField = fields.associateBy { it.id }
            if (byField[primary]?.let { !it.archived && it.sortable } != true ||
                (secondary != null && (secondary == primary || byField[secondary]?.archived != false))) {
                conflicts += conflict.copy(kind = SyncConflictKind.INVALID_COMBINATION)
                return base
            }
            fun fieldOrder(t: Template, archived: Boolean) = t.fields.filter { it.archived == archived }
                .sortedWith(compareBy({ it.position }, { it.id })).map { it.id }
            fun group(archived: Boolean): List<String>? = sequence(fieldOrder(base, archived),
                tips.map { fieldOrder(it, archived) }, fields.filter { it.archived == archived }.map { it.id }.toSet())
            val active = layout?.active ?: group(false)
            val archived = layout?.archived ?: group(true)
            if (layout != null && (active?.toSet() != fields.filterNot { it.archived }.map { it.id }.toSet() ||
                    archived?.toSet() != fields.filter { it.archived }.map { it.id }.toSet())) throw SyncResolutionInvalid()
            if (active == null || archived == null || active.firstOrNull() != primary) {
                conflicts += conflict.copy(kind = SyncConflictKind.ENTRY_ORDER)
                return base
            }
            // Reuse authored positions where the final layout matches an
            // unambiguous source. Otherwise normalize the combined layout.
            val layouts = (listOf(base) + tips).filter { fieldOrder(it, false) == active && fieldOrder(it, true) == archived }
                .map { t -> t.fields.associate { it.id to it.position } }.distinct()
            val positions = layouts.singleOrNull() ?: (active + archived).withIndex().associate { it.value to it.index }
            val orderedFields = fields.map { it.copy(position = positions.getValue(it.id)) }

            val beforeOptions = base.options.associateBy { it.id }
            val branchOptions = tips.map { t -> t.options.associateBy { it.id } }
            val options = keys(beforeOptions, branchOptions).mapNotNull { key ->
                val b = beforeOptions[key]
                val rows = branchOptions.map { it[key] }
                val owner = (b ?: rows.firstNotNullOf { it }).fieldId
                choose(b?.copy(position = 0), rows.map { it?.copy(position = 0) },
                    conflict.copy(target = SyncTarget.OPTION, fieldId = owner, optionId = key,
                        kind = if (b != null && rows.any { it == null }) SyncConflictKind.DELETE_EDIT else SyncConflictKind.CONCURRENT_CHANGE))
            }.groupBy { it.fieldId }
            if (options.keys.any { it !in byField }) {
                conflicts += conflict.copy(kind = SyncConflictKind.INVALID_COMBINATION)
                return base
            }
            val mergedOptions = mutableListOf<ChoiceOptionEntity>()
            // Include even removed fields when checking whether their options
            // were concurrently reordered before permanent deletion.
            val owners = (base.options.map { it.fieldId } + tips.flatMap { t -> t.options.map { it.fieldId } } +
                fields.filter { it.type == "CHOICE" }.map { it.id }).distinct().sorted()
            val baseScales = base.options.groupBy { it.fieldId }
            val tipScales = tips.map { it.options.groupBy { o -> o.fieldId } }
            for (owner in owners) {
                val scale = options[owner].orEmpty()
                val c = conflict.copy(target = SyncTarget.FIELD, fieldId = owner)
                if (byField[owner]?.type == "CHOICE" && (scale.isEmpty() || scale.map { it.labelKey }.distinct().size != scale.size)) {
                    conflicts += c.copy(kind = SyncConflictKind.INVALID_COMBINATION)
                    continue
                }
                fun optionOrder(rows: List<ChoiceOptionEntity>) = rows.sortedBy { it.position }.map { it.id }
                val order = sequence(optionOrder(baseScales[owner].orEmpty()),
                    tipScales.map { optionOrder(it[owner].orEmpty()) }, scale.map { it.id }.toSet())
                if (order == null) conflicts += c.copy(kind = SyncConflictKind.ENTRY_ORDER)
                else {
                    val byId = scale.associateBy { it.id }
                    mergedOptions += order.mapIndexed { i, key -> byId.getValue(key).copy(position = i) }
                }
            }
            return Template(secondary, orderedFields.sortedBy { it.id }, mergedOptions.sortedBy { it.id })
        }


        private fun value(collection: String, card: String, field: String, type: String?,
            base: FieldValueEntity?, tips: List<FieldValueEntity?>): FieldValueEntity? {
            val changes = tips.filter { it != base }.distinct()
            if (changes.size <= 1) return if (changes.isEmpty()) base else changes.single()
            val c = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.VALUE, collection, card, field)
            // Clearing an entire populated slot vs a competing edit remains
            // an explicit conflict. It is not just removal of some entries.
            if (tips.any { it == null } && base != null) return choose(base, tips, c)
            val row = base ?: tips.firstNotNullOf { it }
            if (type == "IMAGES" || type == "TAGS") {
                fun entries(v: FieldValueEntity?): List<String> = v?.textValue?.let {
                    if (type == "IMAGES") ImageValues.decode(it) else TagValues.decode(it)
                }.orEmpty()
                val before = entries(base)
                val branches = tips.map(::entries)
                // Only additions retaining all old entries in original order
                // are inferred here. Concurrent replacements, removals and
                // reorderings of unidentifiable edits stay explicit conflicts.
                val oldSet = before.toHashSet()
                if (branches.any { it.filter { key -> key in oldSet } != before }) return choose(base, tips, c)
                val merged = sequence(before, branches, branches.flatten().toSet())
                if (merged != null) return row.copy(textValue = if (type == "IMAGES") ImageValues.encode(merged) else TagValues.encode(merged))
                conflicts += c.copy(kind = SyncConflictKind.ENTRY_ORDER)
                return base
            }
            if (type != "DATE") return choose(base, tips, c)
            val beforeDates = syncDateOccurrences(base)
            val branchDates = tips.map(::syncDateOccurrences)
            val before = beforeDates.associateBy { it.metadata.id }
            val branches = branchDates.map { list -> list.associateBy { it.metadata.id } }
            val merged = keys(before, branches).mapNotNull { key ->
                val b = before[key]
                val alternatives = branches.map { it[key] }
                val conflict = c.copy(target = SyncTarget.DATE_ENTRY, dateEntryId = key)
                val invalid = conflict.copy(kind = SyncConflictKind.INVALID_COMBINATION)
                val selected = listOf(conflict, invalid).filter { it in selections }
                if (selected.isNotEmpty()) {
                    val key = selected.singleOrNull() ?: throw SyncResolutionInvalid()
                    val candidate = dateResolutionAlternatives(key.kind, b, alternatives)
                        ?.singleOrNull { it.first == selections[key] }?.second ?: throw SyncResolutionInvalid()
                    if (!used.add(key)) throw SyncResolutionInvalid()
                    return@mapNotNull candidate
                }
                val edits = alternatives.filter { it != b }.distinct()
                when {
                    edits.isEmpty() -> b
                    edits.size == 1 -> edits.single()
                    b == null || alternatives.any { it == null } -> choose(b, alternatives,
                        conflict.copy(kind = if (b == null) SyncConflictKind.CONCURRENT_CHANGE else SyncConflictKind.DELETE_EDIT))
                    else -> {
                        val present = alternatives.filterNotNull()
                        val token = choose(b.token, present.map { it.token }, conflict)
                        val reminder = choose(b.metadata.reminder, present.map { it.metadata.reminder }, conflict)
                        val candidate = SyncDateOccurrence(token, b.metadata.copy(reminder = reminder))
                        // Existing date edits can intentionally retain an inactive
                        // config. Never manufacture a newly mismatched config by
                        // combining two independently valid changes.
                        // A placeholder from an unresolved property is not a
                        // real combined choice. Review validates the actual
                        // selected pair, not this placeholder.
                        if (conflict !in conflicts && candidate !in present && reminder != null && !reminder.matchesDate(PartialDate.decode(token))) {
                            conflicts += invalid
                        }
                        candidate
                    }
                }
            }.associateBy { it.metadata.id }
            val order = sequence(beforeDates.map { it.metadata.id }, branchDates.map { list -> list.map { it.metadata.id } }, merged.keys)
            if (order == null) {
                conflicts += c.copy(kind = SyncConflictKind.ENTRY_ORDER)
                return base
            }
            if (order.isEmpty()) return null
            val entries = order.map(merged::getValue)
            return row.copy(textValue = entries.joinToString(",") { it.token },
                dateEntryMetadata = DateEntryMetadataCodec.encode(entries.map { it.metadata }))
        }

        private fun card(collection: String, id: String, base: SyncCardContent?, tips: List<SyncCardContent?>,
            fieldTypes: Map<String, String>): SyncCardContent? {
            // A card deletion must conflict with ANY concurrent card edit,
            // even removing one value (which would otherwise look subsumed).
            if (preferredInput != null && base != null && tips.any { it == null } && tips[preferredInput] != null &&
                tips.any { it != null && it != base }) return card(collection, id, base, tips.map { it ?: base }, fieldTypes)
            if (base == null || tips.any { it == null }) return choose(base, tips, SyncConflict(
                if (base == null) SyncConflictKind.CONCURRENT_CHANGE else SyncConflictKind.DELETE_EDIT,
                SyncTarget.CARD, collection, id))
            val present = tips.filterNotNull()
            val row = choose(base.row, present.map { it.row }, SyncConflict(SyncConflictKind.CONCURRENT_CHANGE,
                SyncTarget.CARD, collection, id))
            val before = base.values.associateBy { it.fieldId }
            val branches = present.map { it.values.associateBy { v -> v.fieldId } }
            val values = keys(before, branches).mapNotNull { field -> value(collection, id, field, fieldTypes[field],
                before[field], branches.map { it[field] }) }
            if (values.isEmpty()) {
                // Exceptional complete-content review may retain one of
                // the valid authored cards when independent removals would
                // otherwise create an empty card. Other cards still merge.
                preferredInput?.let { return SyncCardContent(row, present[it].values) }
                conflicts += SyncConflict(SyncConflictKind.INVALID_COMBINATION, SyncTarget.CARD, collection, id)
            }
            return SyncCardContent(row, values)
        }

        /** Permanent field/option deletion vs concurrent usage changes needs
         * explicit resolution, even if the combination would pass SQL FKs. */
        private fun checkDeletionDependencies(id: String, base: CollectionSnapshot, tips: List<CollectionSnapshot>) {
            val baseValuesByField = base.values.groupBy { it.fieldId }
            val tipValuesByField = tips.map { it.values.groupBy { v -> v.fieldId } }
            val baseValuesByOption = base.values.filter { it.choiceOptionId != null }.groupBy { it.choiceOptionId }
            val tipValuesByOption = tips.map { it.values.filter { v -> v.choiceOptionId != null }.groupBy { v -> v.choiceOptionId } }
            val fieldIds = tips.map { it.fields.map { f -> f.id }.toSet() }
            val optionIds = tips.map { it.choiceOptions.map { o -> o.id }.toSet() }
            for (field in base.fields) if (fieldIds.any { field.id !in it }) {
                if (tips.indices.any { field.id in fieldIds[it] &&
                        tipValuesByField[it][field.id].orEmpty() != baseValuesByField[field.id].orEmpty() })
                    conflicts += SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.FIELD, id, fieldId = field.id)
            }
            for (option in base.choiceOptions) if (optionIds.any { option.id !in it }) {
                if (tips.indices.any { option.id in optionIds[it] &&
                        tipValuesByOption[it][option.id].orEmpty() != baseValuesByOption[option.id].orEmpty() })
                    conflicts += SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.OPTION, id, fieldId = option.fieldId, optionId = option.id)
            }
        }

        /** Merge independent append operations without using duplicate integer
         * slots. Other concurrent reorderings are deliberately conservative. */
        private fun order(base: Map<String, CollectionSnapshot>, tips: List<Map<String, CollectionSnapshot>>,
            rows: List<CollectionSnapshot>): List<CollectionSnapshot> {
            val changedOrders = tips.map { tip -> tip.filterKeys { it in base }.mapNotNull { (id, s) ->
                (id to s.collection.creationOrder).takeIf { s.collection.creationOrder != base.getValue(id).collection.creationOrder }
            }.toMap() }.filter { it.isNotEmpty() }.distinct()
            fun conflict(): List<CollectionSnapshot> {
                conflicts += SyncConflict(SyncConflictKind.COLLECTION_ORDER, SyncTarget.ORDER)
                return rows
            }
            if (changedOrders.size > 1) return conflict()
            val slots = rows.groupBy { it.collection.creationOrder }
            if (slots.values.none { it.size > 1 }) return rows
            val last = base.values.maxOfOrNull { it.collection.creationOrder } ?: 0L
            val added = rows.filter { it.collection.id !in base }
            if (changedOrders.isNotEmpty() || added.any { it.collection.creationOrder <= last } ||
                slots.values.any { group -> group.size > 1 && group.any { it.collection.id in base } }) return conflict()
            // Preserve each branch's append order, interleave equal slots by
            // stable ID. A common newly created ID has already coalesced above.
            if (added.size.toLong() > Long.MAX_VALUE - 1 - last) return conflict()
            return rows.filter { it.collection.id in base } + added.sortedWith(compareBy({ it.collection.creationOrder }, { it.collection.id }))
                .mapIndexed { index, s -> s.copy(collection = s.collection.copy(creationOrder = last + index + 1)) }
        }
    }
}
