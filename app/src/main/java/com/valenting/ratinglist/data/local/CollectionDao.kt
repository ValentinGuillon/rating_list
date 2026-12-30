package com.valenting.ratinglist.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface CollectionDao {
    @Query("SELECT * FROM profile_state WHERE singletonId = 1")
    fun observeProfileState(): Flow<ProfileStateEntity?>
    @Query("SELECT * FROM profile_state WHERE singletonId = 1")
    suspend fun profileState(): ProfileStateEntity?
    @Upsert suspend fun upsertProfileState(value: ProfileStateEntity)
    @Query("SELECT EXISTS(SELECT 1 FROM field_values v JOIN fields f ON v.fieldId = f.id WHERE f.type = 'IMAGES')")
    suspend fun hasImages(): Boolean
    @Query("SELECT * FROM field_values WHERE cardId = :cardId ORDER BY fieldId")
    suspend fun cardValues(cardId: String): List<FieldValueEntity>

    @Query("""SELECT c.id, c.name, c.nameKey, c.archived, COUNT(k.id) AS cardCount
        FROM collections c LEFT JOIN cards k ON c.id = k.collectionId
        GROUP BY c.id ORDER BY c.creationOrder, c.id""")
    fun observeCollections(): Flow<List<CollectionSummary>>

    @Query("""SELECT c.id, c.name, c.nameKey, c.archived, COUNT(k.id) AS cardCount
        FROM collections c LEFT JOIN cards k ON c.id = k.collectionId
        GROUP BY c.id ORDER BY c.creationOrder, c.id""")
    suspend fun collectionSummaries(): List<CollectionSummary>

    // Observe all tables that determine reminder eligibility, including archive changes.
    @Query("SELECT v.* FROM field_values v JOIN fields f ON v.fieldId = f.id JOIN collections c ON v.collectionId = c.id JOIN cards k ON v.cardId = k.id WHERE v.dateEntryMetadata IS NOT NULL")
    fun observeReminderRows(): Flow<List<FieldValueEntity>>

    @Query("SELECT * FROM collections ORDER BY creationOrder, id")
    suspend fun allCollections(): List<CollectionEntity>

    @Query("DELETE FROM field_values") suspend fun deleteAllValues()
    @Query("DELETE FROM field_values WHERE collectionId = :collectionId") suspend fun deleteCollectionValues(collectionId: String)
    @Query("DELETE FROM collections") suspend fun deleteAllCollections()

    @Query("SELECT * FROM collections WHERE id = :id")
    suspend fun collection(id: String): CollectionEntity?
    @Query("SELECT * FROM fields WHERE collectionId = :collectionId ORDER BY position, id")
    suspend fun fields(collectionId: String): List<FieldEntity>
    @Query("SELECT * FROM cards WHERE collectionId = :collectionId ORDER BY id")
    suspend fun cards(collectionId: String): List<CardEntity>
    @Query("SELECT * FROM cards WHERE id = :id")
    suspend fun card(id: String): CardEntity?
    @Query("SELECT v.textValue FROM field_values v JOIN fields f ON v.fieldId = f.id WHERE f.type = 'IMAGES'")
    suspend fun allImageValues(): List<String>
    @Query("SELECT * FROM field_values WHERE collectionId = :collectionId ORDER BY cardId, fieldId")
    suspend fun values(collectionId: String): List<FieldValueEntity>
    @Query("SELECT o.* FROM choice_options o JOIN fields f ON o.fieldId = f.id WHERE f.collectionId = :collectionId ORDER BY o.fieldId, o.position, o.id")
    suspend fun options(collectionId: String): List<ChoiceOptionEntity>
    @Query("SELECT * FROM choice_options WHERE id = :id")
    suspend fun option(id: String): ChoiceOptionEntity?

    @Query("UPDATE collections SET creationOrder = :orderValue WHERE id = :id")
    suspend fun updateCollectionOrder(id: String, orderValue: Long)

    @Insert suspend fun insertCollection(value: CollectionEntity)
    @Insert suspend fun insertFields(values: List<FieldEntity>)
    @Insert suspend fun insertOptions(values: List<ChoiceOptionEntity>)
    @Insert suspend fun insertCard(value: CardEntity)
    @Update suspend fun updateCollection(value: CollectionEntity)
    @Update suspend fun updateField(value: FieldEntity)
    @Update suspend fun updateOption(value: ChoiceOptionEntity)
    @Query("DELETE FROM field_values WHERE fieldId = :fieldId AND choiceOptionId = :optionId")
    suspend fun clearChoiceValues(fieldId: String, optionId: String)
    @Query("DELETE FROM choice_options WHERE id = :id") suspend fun deleteOption(id: String)
    @Query("SELECT COUNT(*) FROM field_values WHERE fieldId = :fieldId AND choiceOptionId = :optionId")
    suspend fun choiceUsage(fieldId: String, optionId: String): Int
    @Query("SELECT DISTINCT collectionId FROM field_values WHERE dateEntryMetadata LIKE '%|%'")
    suspend fun reminderCollectionIds(): List<String>
    @Query("SELECT * FROM field_values WHERE dateEntryMetadata IS NOT NULL")
    suspend fun allDateMetadata(): List<FieldValueEntity>
    @Query("SELECT * FROM field_values WHERE cardId = :cardId AND fieldId = :fieldId")
    suspend fun value(cardId: String, fieldId: String): FieldValueEntity?
    @Upsert suspend fun upsertValue(value: FieldValueEntity)
    @Query("DELETE FROM field_values WHERE cardId = :cardId AND fieldId = :fieldId")
    suspend fun clearValue(cardId: String, fieldId: String)
    @Query("SELECT EXISTS(SELECT 1 FROM field_values WHERE cardId = :cardId)")
    suspend fun hasCardValues(cardId: String): Boolean
    @Query("SELECT id FROM cards WHERE collectionId = :collectionId AND NOT EXISTS (SELECT 1 FROM field_values WHERE cardId = cards.id)")
    suspend fun emptyCardIds(collectionId: String): List<String>
    @Query("DELETE FROM cards WHERE id = :id") suspend fun deleteCard(id: String)
    @Query("DELETE FROM fields WHERE id = :id") suspend fun deleteField(id: String)
    @Query("DELETE FROM collections WHERE id = :id") suspend fun deleteCollection(id: String)
}
