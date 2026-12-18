package com.valenting.ratinglist.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "collections", indices = [Index(value = ["nameKey"], unique = true)])
data class CollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val nameKey: String,
    val archived: Boolean = false,
    val sortFieldId: String? = null,
    val descending: Boolean = false,
    val secondaryFieldId: String? = null,
    @ColumnInfo(defaultValue = "0") val creationOrder: Long = 0,
    val sortStatus: String? = null,
)

@Entity(
    tableName = "fields",
    foreignKeys = [ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["collectionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["collectionId", "nameKey"], unique = true), Index(value = ["collectionId", "id"], unique = true)],
)
data class FieldEntity(
    @PrimaryKey val id: String,
    val collectionId: String,
    val name: String,
    val nameKey: String,
    val type: String,
    val position: Int,
    val sortable: Boolean,
    val isPrimary: Boolean = false,
    val archived: Boolean = false,
)

@Entity(
    tableName = "cards",
    foreignKeys = [ForeignKey(entity = CollectionEntity::class, parentColumns = ["id"], childColumns = ["collectionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["collectionId", "nameKey"], unique = true), Index(value = ["collectionId", "id"], unique = true)],
)
data class CardEntity(
    @PrimaryKey val id: String,
    val collectionId: String,
    val name: String,
    val nameKey: String,
)

@Entity(
    tableName = "rating_options",
    foreignKeys = [ForeignKey(entity = FieldEntity::class, parentColumns = ["id"], childColumns = ["fieldId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["fieldId", "labelKey"], unique = true), Index(value = ["fieldId", "id"], unique = true)],
)
data class RatingOptionEntity(
    @PrimaryKey val id: String,
    val fieldId: String,
    val label: String,
    val labelKey: String,
    val position: Int,
)

// Composite foreign keys prevent cross-collection values and foreign rating options.
@Entity(
    tableName = "field_values",
    primaryKeys = ["cardId", "fieldId"],
    foreignKeys = [
        ForeignKey(entity = CardEntity::class, parentColumns = ["collectionId", "id"], childColumns = ["collectionId", "cardId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = FieldEntity::class, parentColumns = ["collectionId", "id"], childColumns = ["collectionId", "fieldId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = RatingOptionEntity::class, parentColumns = ["fieldId", "id"], childColumns = ["fieldId", "ratingOptionId"], onDelete = ForeignKey.NO_ACTION),
    ],
    indices = [Index(value = ["collectionId", "cardId"]), Index(value = ["collectionId", "fieldId"]), Index(value = ["fieldId", "ratingOptionId"])],
)
data class FieldValueEntity(
    val cardId: String,
    val fieldId: String,
    val collectionId: String,
    val textValue: String? = null,
    val numberValue: String? = null,
    val firstYear: Int? = null,
    val latestYear: Int? = null,
    val ratingOptionId: String? = null,
    val statusValue: String? = null,
)

data class CollectionSummary(val id: String, val name: String, val nameKey: String, val archived: Boolean, val cardCount: Int)

data class CollectionSnapshot(
    val collection: CollectionEntity,
    val fields: List<FieldEntity>,
    val cards: List<CardEntity>,
    val values: List<FieldValueEntity>,
    val ratingOptions: List<RatingOptionEntity>,
)
