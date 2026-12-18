package com.kimshik.ratinglist.data.local

import androidx.room.withTransaction
import com.kimshik.ratinglist.domain.CollectionRules as Rules
import com.kimshik.ratinglist.domain.FieldDraft
import com.kimshik.ratinglist.domain.FieldType
import com.kimshik.ratinglist.domain.FieldValue

/** Persist only confirmed edits. All multi-table writes and validation are atomic. */
class CollectionRepository(private val db: RatingListDatabase) {
    private val dao = db.collectionDao()
    val collections = dao.observeCollections()

    suspend fun snapshot(id: String): CollectionSnapshot? = db.withTransaction {
        val collection = dao.collection(id) ?: return@withTransaction null
        CollectionSnapshot(collection, dao.fields(id), dao.cards(id), dao.values(id), dao.options(id))
    }

    suspend fun createCollection(name: String, drafts: List<FieldDraft>, secondaryFieldIndex: Int? = null): String = db.withTransaction {
        val primary = drafts.singleOrNull { it.isPrimary }
        require(primary != null && primary.type == FieldType.TEXT && primary.sortable) { "Exactly one sortable Text primary field required" }
        require(drafts.firstOrNull()?.isPrimary == true) { "Primary field must be first" }
        require(drafts.map { Rules.nameKey(it.name) }.distinct().size == drafts.size) { "Duplicate field names" }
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
        dao.insertCollection(CollectionEntity(id, Rules.name(name), Rules.nameKey(name), sortFieldId = fields.single { it.isPrimary }.id, secondaryFieldId = secondaryFieldIndex?.let { fields[it].id }))
        dao.insertFields(fields)
        if (options.isNotEmpty()) dao.insertOptions(options)
        id
    }

    suspend fun createCard(collectionId: String, name: String, values: Map<String, FieldValue?> = emptyMap()): String = db.withTransaction {
        activeCollection(collectionId)
        val card = CardEntity(Rules.newId(), collectionId, Rules.name(name), Rules.nameKey(name))
        dao.insertCard(card)
        applyValues(card, values)
        card.id
    }

    /** Missing map keys are unchanged; null explicitly clears a value. Archived fields are untouched. */
    suspend fun updateCard(cardId: String, name: String, changes: Map<String, FieldValue?> = emptyMap()) = db.withTransaction {
        val card = requireNotNull(dao.card(cardId)) { "Unknown card" }
        activeCollection(card.collectionId)
        val updated = card.copy(name = Rules.name(name), nameKey = Rules.nameKey(name))
        dao.updateCard(updated)
        applyValues(updated, changes)
    }

    suspend fun setCollectionArchived(id: String, archived: Boolean) = db.withTransaction {
        val collection = requireNotNull(dao.collection(id)) { "Unknown collection" }
        dao.updateCollection(collection.copy(archived = archived))
    }

    suspend fun updateCollectionSettings(id: String, sortFieldId: String?, descending: Boolean, secondaryFieldId: String?) = db.withTransaction {
        val collection = activeCollection(id)
        val fields = dao.fields(id).filterNot { it.archived }
        val primary = fields.single { it.isPrimary }
        val sort = if (sortFieldId == null) primary else fields.singleOrNull { it.id == sortFieldId && it.sortable }
        requireNotNull(sort) { "Invalid sorting field" }
        require(secondaryFieldId == null || fields.any { it.id == secondaryFieldId && !it.isPrimary }) { "Invalid secondary field" }
        dao.updateCollection(collection.copy(sortFieldId = sort.id, descending = descending, secondaryFieldId = secondaryFieldId))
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
        repairReferences(collection, fields, fieldId)
        dao.deleteField(fieldId)
    }

    suspend fun valueCount(collectionId: String, fieldId: String): Int = db.withTransaction {
        require(dao.fields(collectionId).any { it.id == fieldId }) { "Unknown field" }
        dao.valueCount(fieldId)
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

    private suspend fun repairReferences(collection: CollectionEntity, fields: List<FieldEntity>, removed: String) {
        val sortRemoved = collection.sortFieldId == removed
        val secondaryRemoved = collection.secondaryFieldId == removed
        if (sortRemoved || secondaryRemoved) dao.updateCollection(collection.copy(
            sortFieldId = if (sortRemoved) fields.single { it.isPrimary }.id else collection.sortFieldId,
            descending = if (sortRemoved) false else collection.descending,
            secondaryFieldId = if (secondaryRemoved) null else collection.secondaryFieldId,
        ))
    }

    private suspend fun applyValues(card: CardEntity, changes: Map<String, FieldValue?>) {
        val fields = dao.fields(card.collectionId).associateBy { it.id }
        for ((fieldId, value) in changes) {
            val field = requireNotNull(fields[fieldId]) { "Field belongs to another collection or does not exist" }
            require(!field.isPrimary && !field.archived) { "Field is not editable" }
            if (value == null || (value is FieldValue.Text && value.value.isBlank())) {
                // Blank text is absence, but a text payload must still match a text field.
                if (value is FieldValue.Text) require(field.type in listOf(FieldType.TEXT.name, FieldType.LONG_TEXT.name))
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
