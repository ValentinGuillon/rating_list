package com.valenting.ratinglist.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CollectionDao {
    @Query("""SELECT c.id, c.name, c.nameKey, c.archived, COUNT(k.id) AS cardCount
        FROM collections c LEFT JOIN cards k ON c.id = k.collectionId
        GROUP BY c.id ORDER BY c.creationOrder, c.id""")
    fun observeCollections(): Flow<List<CollectionSummary>>

    @Query("SELECT * FROM collections ORDER BY creationOrder, id")
    suspend fun allCollections(): List<CollectionEntity>

    @Query("DELETE FROM field_values") suspend fun deleteAllValues()
    @Query("DELETE FROM collections") suspend fun deleteAllCollections()

    @Query("SELECT * FROM collections WHERE id = :id")
    suspend fun collection(id: String): CollectionEntity?
    @Query("SELECT * FROM fields WHERE collectionId = :collectionId ORDER BY position, id")
    suspend fun fields(collectionId: String): List<FieldEntity>
    @Query("SELECT * FROM cards WHERE collectionId = :collectionId ORDER BY nameKey, id")
    suspend fun cards(collectionId: String): List<CardEntity>
    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun card(id: String): CardEntity?
    @Query("SELECT * FROM field_values WHERE collectionId = :collectionId")
    suspend fun values(collectionId: String): List<FieldValueEntity>
    @Query("SELECT o.* FROM rating_options o JOIN fields f ON o.fieldId = f.id WHERE f.collectionId = :collectionId ORDER BY o.fieldId, o.position, o.id")
    suspend fun options(collectionId: String): List<RatingOptionEntity>
    @Query("SELECT * FROM rating_options WHERE id = :id")
    suspend fun option(id: String): RatingOptionEntity?

    @Query("SELECT COALESCE(MAX(creationOrder), 0) + 1 FROM collections")
    suspend fun nextCreationOrder(): Long

    @Insert suspend fun insertCollection(value: CollectionEntity)
    @Insert suspend fun insertFields(values: List<FieldEntity>)
    @Insert suspend fun insertOptions(values: List<RatingOptionEntity>)
    @Insert suspend fun insertCard(value: CardEntity)
    @Update suspend fun updateCollection(value: CollectionEntity)
    @Update suspend fun updateField(value: FieldEntity)
    @Update suspend fun updateCard(value: CardEntity)
    @Update suspend fun updateOption(value: RatingOptionEntity)
    @Query("DELETE FROM rating_options WHERE id = :id") suspend fun deleteOption(id: String)
    @Query("SELECT COUNT(*) FROM field_values WHERE fieldId = :fieldId AND ratingOptionId = :optionId")
    suspend fun ratingUsage(fieldId: String, optionId: String): Int
    @Upsert suspend fun upsertValue(value: FieldValueEntity)
    @Query("DELETE FROM field_values WHERE cardId = :cardId AND fieldId = :fieldId")
    suspend fun clearValue(cardId: String, fieldId: String)
    @Query("DELETE FROM cards WHERE id = :id") suspend fun deleteCard(id: String)
    @Query("DELETE FROM fields WHERE id = :id") suspend fun deleteField(id: String)
    @Query("DELETE FROM collections WHERE id = :id") suspend fun deleteCollection(id: String)
    @Query("SELECT COUNT(*) FROM field_values WHERE fieldId = :id") suspend fun valueCount(id: String): Int
}
