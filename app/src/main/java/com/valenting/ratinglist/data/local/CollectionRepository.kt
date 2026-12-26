package com.valenting.ratinglist.data.local

import androidx.room.withTransaction
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupValidation
import com.valenting.ratinglist.data.backup.withUnifiedDates
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.PartialPeriod
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.defaultSortDescending
import com.valenting.ratinglist.domain.sortDirectionForSelection
import com.valenting.ratinglist.domain.FieldValue
import com.valenting.ratinglist.domain.ItemStatus
import com.valenting.ratinglist.domain.TemplateCreationDraft
import com.valenting.ratinglist.domain.FieldRemoval
import com.valenting.ratinglist.domain.RatingScaleEdit

/** Persist only confirmed edits. All multi-table writes and validation are atomic. */
class CollectionRepository(private val db: RatingListDatabase) {
    private val dao = db.collectionDao()
    val collections = dao.observeCollections()

    suspend fun snapshot(id: String): CollectionSnapshot? = db.withTransaction {
        val collection = dao.collection(id) ?: return@withTransaction null
        CollectionSnapshot(collection, dao.fields(id), dao.cards(id), dao.values(id), dao.options(id))
    }

    /** A coherent snapshot of every row, including archives, under a single read transaction. */
    suspend fun exportProfile(preferences: AppPreferences): ProfileBackup = db.withTransaction {
        ProfileBackup(preferences, dao.allCollections().map { c ->
            CollectionSnapshot(c, dao.fields(c.id), dao.cards(c.id), dao.values(c.id), dao.options(c.id))
        })
    }

    /** Validate before any deletion; a failed write rolls back the complete old profile. */
    suspend fun replaceProfile(profile: ProfileBackup) {
        ProfileBackupValidation.validate(profile)
        val unified = profile.withUnifiedDates()
        ProfileBackupValidation.validate(unified)
        db.withTransaction {
            // Remove values first so rating-option NO ACTION foreign keys cannot obstruct cascades.
            dao.deleteAllValues()
            dao.deleteAllCollections()
            for (snapshot in unified.collections) {
                dao.insertCollection(snapshot.collection)
                dao.insertFields(snapshot.fields)
                if (snapshot.ratingOptions.isNotEmpty()) dao.insertOptions(snapshot.ratingOptions)
                snapshot.cards.forEach { dao.insertCard(it) }
                snapshot.values.forEach { dao.upsertValue(it) }
            }
        }
    }

    suspend fun createCollection(name: String, drafts: List<FieldDraft>, secondaryFieldIndex: Int? = null): String = db.withTransaction {
        val primary = drafts.singleOrNull { it.isPrimary }
        require(primary != null && primary.type in FieldType.selectable && primary.sortable) { "Exactly one sortable primary field required" }
        require(drafts.firstOrNull()?.isPrimary == true) { "Primary field must be first" }
        val id = Rules.newId()
        val fields = drafts.mapIndexed { position, draft ->
            FieldEntity(Rules.newId(), id, Rules.name(draft.name), Rules.nameKey(draft.name), draft.type.name, position, draft.sortable, draft.isPrimary)
        }
        require(secondaryFieldIndex == null || (secondaryFieldIndex in drafts.indices && !drafts[secondaryFieldIndex].isPrimary)) { "Invalid secondary field" }
        val options = drafts.zip(fields).flatMap { (draft, field) ->
            val labels = draft.ratingLabels
            require(if (draft.type == FieldType.RATING) labels.isNotEmpty() else labels.isEmpty()) { "Invalid rating scale" }
            require(labels.map(Rules::nameKey).distinct().size == labels.size) { "Duplicate rating labels" }
            labels.mapIndexed { index, label -> RatingOptionEntity(Rules.newId(), field.id, Rules.name(label), Rules.nameKey(label), index) }
        }
        dao.insertCollection(CollectionEntity(id, Rules.name(name), Rules.nameKey(name), sortFieldId = fields.single { it.isPrimary }.id, descending = primary.type.defaultSortDescending(), secondaryFieldId = secondaryFieldIndex?.let { fields[it].id }, creationOrder = dao.nextCreationOrder()))
        dao.insertFields(fields)
        if (options.isNotEmpty()) dao.insertOptions(options)
        id
    }

    /** A rename is separate from template editing and never merges archived collections. */
    suspend fun renameCollection(id: String, name: String) = db.withTransaction {
        val current = activeCollection(id)
        dao.updateCollection(current.copy(name = Rules.name(name), nameKey = Rules.nameKey(name)))
    }

    /** Confirm all staged edits in one transaction. Old field/option IDs and values survive. */
    suspend fun updateTemplate(original: CollectionSnapshot, draft: TemplateCreationDraft) = db.withTransaction {
        val id = original.collection.id
        val current = activeCollection(id)
        val stored = dao.fields(id)
        val options = dao.options(id)
        val cards = dao.cards(id)
        val values = dao.values(id)
        // Refuse to apply an outdated edit, including stale deletion counts.
        require(current == original.collection && stored == original.fields && options == original.ratingOptions &&
            cards == original.cards && values.toSet() == original.values.toSet()) { "Template changed while editing" }
        val rules = original.templateEditRules()
        require(rules.isValid(draft)) { "Invalid template" }
        val resolved = rules.resolve(draft)
        val originalById = stored.associateBy { it.id }
        val resolvedIds = resolved.associate { row -> row.draftId to (row.stored?.field?.id ?: Rules.newId()) }
        val activeIds = resolvedIds.values.toSet()
        val active = resolved.mapIndexed { position, row ->
            val f = row.field
            FieldEntity(requireNotNull(resolvedIds[row.draftId]), id, Rules.name(f.name), Rules.nameKey(f.name),
                f.type.name, position, f.sortable, f.primary, archived = false)
        }
        val archived = stored.filter { it.id !in activeIds && draft.removals[it.id] != FieldRemoval.DELETE }
            .mapIndexed { index, f -> f.copy(archived = true, isPrimary = false, position = active.size + index) }
        val finalFields = active + archived
        val primary = active.single { it.isPrimary }
        val oldPrimary = stored.single { it.isPrimary }
        val sort = if (current.sortFieldId == oldPrimary.id) primary
            else active.firstOrNull { it.id == current.sortFieldId && it.sortable } ?: primary
        val secondary = draft.secondaryId?.let { requireNotNull(resolvedIds[it]) }
        require(secondary == null || secondary != primary.id)
        dao.updateCollection(current.copy(name = Rules.name(draft.name), nameKey = Rules.nameKey(draft.name),
            sortFieldId = sort.id, descending = retainedSortDirection(current, stored, sort), secondaryFieldId = secondary,
            sortStatus = current.sortStatus.takeIf { sort.id == current.sortFieldId && sort.type == FieldType.STATUS.name }))
        stored.filter { draft.removals[it.id] == FieldRemoval.DELETE }.forEach { dao.deleteField(it.id) }
        // The confirmation summary uses the same original snapshot and calculation.
        // Archiving does not remove values and cannot cause an empty card.
        rules.cardsEmptiedByDeletion(draft).forEach { cardId ->
            check(!dao.hasCardValues(cardId))
            dao.deleteCard(cardId)
        }
        finalFields.filter { it.id in originalById }.forEach { dao.updateField(it) }
        val added = finalFields.filter { it.id !in originalById }
        if (added.isNotEmpty()) dao.insertFields(added)
        resolved.forEach { row ->
            val f = row.field
            val fieldId = requireNotNull(resolvedIds[row.draftId])
            if (f.type == FieldType.RATING) {
                val oldOptions = options.filter { it.fieldId == fieldId }
                if (row.stored == null) {
                    dao.insertOptions(f.ratingLabels.mapIndexed { index, label ->
                        RatingOptionEntity(Rules.newId(), fieldId, Rules.name(label), Rules.nameKey(label), index)
                    })
                } else applyRatingEdit(fieldId, oldOptions, requireNotNull(f.ratingEdit))
            }
        }
    }

    private fun temporaryKey(used: MutableSet<String>): String {
        var key: String
        do { key = "__ratinglist_staged__" + Rules.newId() } while (!used.add(key))
        return key
    }

    private suspend fun applyRatingEdit(fieldId: String, old: List<RatingOptionEntity>, edit: RatingScaleEdit) {
        val unchanged = edit.replacements.isEmpty() && edit.options.map { it.id to it.label } == old.map { it.id to it.label }
        if (unchanged) return
        require(old.none { dao.ratingUsage(fieldId, it.id) > 0 }) { "Rating scale is in use" }
        val oldById = old.associateBy { it.id }
        val final = edit.options.mapIndexed { index, option ->
            RatingOptionEntity(option.id, fieldId, Rules.name(option.label), Rules.nameKey(option.label), index)
        }
        val keys = (old + final).map { it.labelKey }.toMutableSet()
        val finalById = final.associateBy { it.id }
        // Park changed keys to permit label swaps, then remove only unused options.
        old.forEach { before ->
            if (finalById[before.id]?.labelKey != before.labelKey)
                dao.updateOption(before.copy(labelKey = temporaryKey(keys)))
        }
        final.filter { it.id in oldById }.forEach { dao.updateOption(it) }
        val newOptions = final.filter { it.id !in oldById }
        if (newOptions.isNotEmpty()) dao.insertOptions(newOptions)
        old.filter { it.id !in finalById }.forEach { removed ->
            require(edit.replacements.containsKey(removed.id) && edit.replacements[removed.id] == null)
            require(dao.ratingUsage(fieldId, removed.id) == 0) { "Rating option is in use" }
            dao.deleteOption(removed.id)
        }
    }

    suspend fun createCard(collectionId: String, values: Map<String, FieldValue?> = emptyMap()): String = db.withTransaction {
        activeCollection(collectionId)
        val card = CardEntity(Rules.newId(), collectionId)
        dao.insertCard(card)
        applyValues(card, values)
        require(dao.hasCardValues(card.id)) { "A card must contain at least one value" }
        card.id
    }

    /** Missing keys are unchanged; null clears a value. Returns false if the card was deleted
     * because no active or archived value remains. Archived values are otherwise untouched. */
    suspend fun updateCard(cardId: String, changes: Map<String, FieldValue?> = emptyMap()) = db.withTransaction {
        val card = requireNotNull(dao.card(cardId)) { "Unknown card" }
        activeCollection(card.collectionId)
        applyValues(card, changes)
        if (dao.hasCardValues(cardId)) true else { dao.deleteCard(cardId); false }
    }

    suspend fun restoreArchivedCollection(id: String) = db.withTransaction {
        val collection = requireNotNull(dao.collection(id)) { "Unknown collection" }
        require(collection.archived) { "Collection is not archived" }
        dao.updateCollection(collection.copy(archived = false))
    }

    suspend fun setCollectionArchived(id: String, archived: Boolean) = db.withTransaction {
        val collection = requireNotNull(dao.collection(id)) { "Unknown collection" }
        dao.updateCollection(collection.copy(archived = archived))
    }

    suspend fun updateSorting(id: String, sortFieldId: String, descending: Boolean, status: ItemStatus? = null) = db.withTransaction {
        val collection = activeCollection(id)
        val field = requireNotNull(dao.fields(id).firstOrNull { it.id == sortFieldId && !it.archived && it.sortable }) { "Invalid sorting field" }
        require(status == null || field.type == FieldType.STATUS.name) { "Status filter requires a Status field" }
        dao.updateCollection(collection.copy(sortFieldId = sortFieldId, descending = descending, sortStatus = status?.name))
    }

    suspend fun updateCollectionSettings(id: String, sortFieldId: String?, descending: Boolean, secondaryFieldId: String?) = db.withTransaction {
        val collection = activeCollection(id)
        val fields = dao.fields(id).filterNot { it.archived }
        val primary = fields.single { it.isPrimary }
        val sort = if (sortFieldId == null) primary else fields.singleOrNull { it.id == sortFieldId && it.sortable }
        requireNotNull(sort) { "Invalid sorting field" }
        require(secondaryFieldId == null || fields.any { it.id == secondaryFieldId && !it.isPrimary }) { "Invalid secondary field" }
        dao.updateCollection(collection.copy(sortFieldId = sort.id, descending = descending, secondaryFieldId = secondaryFieldId,
            sortStatus = collection.sortStatus.takeIf { sort.id == collection.sortFieldId && sort.type == FieldType.STATUS.name }))
    }

    suspend fun setFieldArchived(collectionId: String, fieldId: String, archived: Boolean) = db.withTransaction {
        val collection = activeCollection(collectionId)
        val fields = dao.fields(collectionId)
        val field = requireNotNull(fields.singleOrNull { it.id == fieldId }) { "Unknown field" }
        require(!field.isPrimary) { "Primary field cannot be archived" }
        dao.updateField(field.copy(archived = archived))
        if (archived) repairReferences(collection, fields, fieldId)
    }

    suspend fun deleteField(collectionId: String, fieldId: String) = db.withTransaction {
        val collection = activeCollection(collectionId)
        val fields = dao.fields(collectionId)
        val field = requireNotNull(fields.singleOrNull { it.id == fieldId }) { "Unknown field" }
        require(!field.isPrimary) { "Primary field cannot be deleted" }
        val emptied = dao.values(collectionId).groupBy { it.cardId }.filterValues { rows ->
            rows.all { it.fieldId == fieldId }
        }.keys
        repairReferences(collection, fields, fieldId)
        dao.deleteField(fieldId)
        emptied.forEach { dao.deleteCard(it) }
    }

    suspend fun deleteCard(id: String) = db.withTransaction {
        val card = requireNotNull(dao.card(id)) { "Unknown card" }
        activeCollection(card.collectionId)
        dao.deleteCard(id)
    }

    suspend fun deleteCollection(id: String) = db.withTransaction {
        requireNotNull(dao.collection(id)) { "Unknown collection" }
        dao.deleteCollection(id)
    }

    /** The archive UI can never permanently delete a collection that has since been restored. */
    suspend fun deleteArchivedCollection(id: String) = db.withTransaction {
        val collection = requireNotNull(dao.collection(id)) { "Unknown collection" }
        require(collection.archived) { "Collection is not archived" }
        dao.deleteCollection(id)
    }

    private suspend fun activeCollection(id: String): CollectionEntity {
        val collection = requireNotNull(dao.collection(id)) { "Unknown collection" }
        require(!collection.archived) { "Collection is archived" }
        return collection
    }

    /** Preserve the relative mode when a template edit changes the effective sort field. */
    private fun retainedSortDirection(collection: CollectionEntity, fields: List<FieldEntity>, target: FieldEntity): Boolean {
        val targetType = FieldType.valueOf(target.type)
        val old = fields.firstOrNull { it.id == collection.sortFieldId && !it.archived && it.sortable }
            ?: return targetType.defaultSortDescending()
        return sortDirectionForSelection(FieldType.valueOf(old.type), collection.descending, targetType)
    }

    private suspend fun repairReferences(collection: CollectionEntity, fields: List<FieldEntity>, removed: String) {
        val sortRemoved = collection.sortFieldId == removed
        val secondaryRemoved = collection.secondaryFieldId == removed
        if (sortRemoved || secondaryRemoved) dao.updateCollection(collection.copy(
            sortFieldId = if (sortRemoved) fields.single { it.isPrimary }.id else collection.sortFieldId,
            descending = if (sortRemoved) retainedSortDirection(collection, fields, fields.single { it.isPrimary }) else collection.descending,
            sortStatus = if (sortRemoved) null else collection.sortStatus,
            secondaryFieldId = if (secondaryRemoved) null else collection.secondaryFieldId,
        ))
    }

    private suspend fun applyValues(card: CardEntity, changes: Map<String, FieldValue?>) {
        val fields = dao.fields(card.collectionId).associateBy { it.id }
        for ((fieldId, value) in changes) {
            val field = requireNotNull(fields[fieldId]) { "Field belongs to another collection or does not exist" }
            require(!field.archived) { "Field is not editable" }
            if (value == null || (value is FieldValue.Text && value.value.isBlank())) {
                // Blank text is absence, but a text payload must still match a text field.
                if (value is FieldValue.Text) require(field.type in listOf(FieldType.TEXT.name, FieldType.LONG_TEXT.name))
                dao.clearValue(card.id, fieldId)
                continue
            }
            // YEARS uses the existing textValue column for a canonical list;
            // it is a separate typed payload, never accepted for Text fields.
            if (value is FieldValue.Years && value.values.isEmpty()) {
                require(field.type == FieldType.YEARS.name)
                dao.clearValue(card.id, fieldId)
                continue
            }
            if (value is FieldValue.Dates && value.values.isEmpty()) {
                require(field.type in listOf(FieldType.DATE.name, FieldType.DATES.name))
                dao.clearValue(card.id, fieldId)
                continue
            }
            if (value is FieldValue.Periods && value.values.isEmpty()) {
                require(field.type in listOf(FieldType.PERIOD.name, FieldType.PERIODS.name))
                dao.clearValue(card.id, fieldId)
                continue
            }
            val empty = FieldValueEntity(card.id, fieldId, card.collectionId)
            val entity = when (value) {
                is FieldValue.Text -> {
                    require(field.type == FieldType.TEXT.name || field.type == FieldType.LONG_TEXT.name)
                    if (field.type == FieldType.TEXT.name) require('\n' !in value.value && '\r' !in value.value)
                    empty.copy(textValue = value.value)
                }
                is FieldValue.Number -> { require(field.type == FieldType.NUMBER.name); empty.copy(numberValue = Rules.number(value.value)) }
                is FieldValue.Year -> { require(field.type == FieldType.YEAR.name); empty.copy(firstYear = Rules.year(value.value)) }
                is FieldValue.MonthYear -> {
                    require(field.type == FieldType.MONTH_YEAR.name)
                    empty.copy(textValue = Rules.encodeMonthYear(value.year, value.month))
                }
                is FieldValue.Years -> {
                    require(field.type == FieldType.YEARS.name)
                    empty.copy(textValue = Rules.encodeYears(value.values))
                }
                is FieldValue.Date -> {
                    require(field.type == FieldType.DATE.name)
                    empty.copy(textValue = value.value.encode())
                }
                is FieldValue.Dates -> {
                    require(field.type in listOf(FieldType.DATE.name, FieldType.DATES.name))
                    empty.copy(textValue = PartialDate.encodeList(value.values))
                }
                is FieldValue.Period -> {
                    require(field.type == FieldType.PERIOD.name)
                    empty.copy(textValue = value.value.encode())
                }
                is FieldValue.Periods -> {
                    require(field.type in listOf(FieldType.PERIOD.name, FieldType.PERIODS.name))
                    empty.copy(textValue = PartialPeriod.encodeList(value.values))
                }
                is FieldValue.YearPeriod -> {
                    require(field.type == FieldType.YEAR_PERIOD.name && value.latest >= value.first)
                    empty.copy(firstYear = Rules.year(value.first), latestYear = Rules.year(value.latest))
                }
                is FieldValue.Rating -> {
                    require(field.type == FieldType.RATING.name && dao.option(value.optionId)?.fieldId == fieldId)
                    empty.copy(ratingOptionId = value.optionId)
                }
                is FieldValue.Status -> { require(field.type == FieldType.STATUS.name); empty.copy(statusValue = value.value.name) }
            }
            dao.upsertValue(entity)
        }
    }
}
