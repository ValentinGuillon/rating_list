package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldType
import org.junit.Assert.*
import org.junit.Test

class ProfileBackupValidationTest {
    private fun fixture(): ProfileBackup {
        val id = Rules.newId()
        val fields = FieldType.entries.mapIndexed { index, type ->
            FieldEntity(Rules.newId(), id, type.name, Rules.nameKey(type.name), type.name, index,
                sortable = true, isPrimary = index == 0, archived = type == FieldType.LONG_TEXT)
        }
        val card = CardEntity(Rules.newId(), id)
        val option = RatingOptionEntity(Rules.newId(), fields.single { it.type == "RATING" }.id, "S", "s", 0)
        val values = fields.map { f ->
            val row = FieldValueEntity(card.id, f.id, id)
            when (FieldType.valueOf(f.type)) {
                FieldType.LONG_TEXT -> row.copy(textValue = "Line 1\nLine 2")
                FieldType.NUMBER -> row.copy(numberValue = "12.0000000000000000001")
                FieldType.YEAR -> row.copy(firstYear = 2024)
                FieldType.MONTH_YEAR -> row.copy(textValue = "2024-04")
                FieldType.YEARS -> row.copy(textValue = "1999,2005,2024")
                FieldType.DATE -> row.copy(textValue = "2024-02-29")
                FieldType.DATES -> row.copy(textValue = "1998,2020-04,2024-02-29")
                FieldType.YEAR_PERIOD -> row.copy(firstYear = 2000, latestYear = 2024)
                FieldType.PERIOD -> row.copy(textValue = "2024-02-29:2025-03")
                FieldType.PERIODS -> row.copy(textValue = "2000:2024,2025-03-01:2026")
                FieldType.RATING -> row.copy(ratingOptionId = option.id)
                FieldType.STATUS -> row.copy(statusValue = "ONGOING")
                FieldType.TEXT -> row.copy(textValue = "Été")
            }
        }
        val c = CollectionEntity(id, "Animé", Rules.nameKey("Animé"), archived = true,
            sortFieldId = fields.single { it.type == "STATUS" }.id, descending = true,
            secondaryFieldId = option.fieldId, creationOrder = 7, sortStatus = "ONGOING")
        return ProfileBackup(AppPreferences(AppLanguage.FRENCH, true), listOf(CollectionSnapshot(c, fields, listOf(card), values, listOf(option))))
    }

    private fun rejected(profile: ProfileBackup) {
        assertTrue(runCatching { ProfileBackupValidation.validate(profile) }.isFailure)
    }
    private fun modified(transform: (CollectionSnapshot) -> CollectionSnapshot): ProfileBackup = fixture().let { p -> p.copy(collections = p.collections.map(transform)) }

    @Test fun archivedContentAndAllTypedValuesAreAccepted() {
        val profile = fixture()
        ProfileBackupValidation.validate(profile)
        assertEquals(1, profile.cardCount)
        assertEquals(1, profile.archivedCount)
        assertEquals(13, profile.collections.single().values.size)
        ProfileBackupValidation.validate(ProfileBackup(AppPreferences(), emptyList()))
    }

    @Test fun legacyDatesUpgradeWithoutLosingIdsOrPrecision() {
        val old = fixture()
        val before = old.collections.single()
        val upgraded = old.withUnifiedDates()
        ProfileBackupValidation.validate(upgraded)
        val after = upgraded.collections.single()
        assertEquals(before.collection, after.collection)
        assertEquals(before.cards, after.cards)
        assertEquals(before.ratingOptions, after.ratingOptions)
        assertEquals(before.fields.map { it.id }, after.fields.map { it.id })
        assertTrue(after.fields.none { it.type in listOf("YEAR", "MONTH_YEAR", "YEARS", "YEAR_PERIOD", "DATES", "PERIODS") })
        val y = before.fields.single { it.type == "YEAR" }.id
        val my = before.fields.single { it.type == "MONTH_YEAR" }.id
        val ys = before.fields.single { it.type == "YEARS" }.id
        assertEquals("DATE", after.fields.single { it.id == y }.type)
        assertEquals("2024", after.values.single { it.fieldId == y }.textValue)
        assertNull(after.values.single { it.fieldId == y }.firstYear)
        assertEquals("2024-04", after.values.single { it.fieldId == my }.textValue)
        assertEquals("DATE", after.fields.single { it.id == ys }.type)
        val oldDates = before.fields.single { it.type == "DATES" }.id
        val oldPeriods = before.fields.single { it.type == "PERIODS" }.id
        assertEquals("DATE", after.fields.single { it.id == oldDates }.type)
        assertEquals("PERIOD", after.fields.single { it.id == oldPeriods }.type)
        assertEquals(before.values.single { it.fieldId == oldDates }, after.values.single { it.fieldId == oldDates })
        assertEquals(before.values.single { it.fieldId == oldPeriods }, after.values.single { it.fieldId == oldPeriods })
        assertEquals("1999,2005,2024", after.values.single { it.fieldId == ys }.textValue)
        val period = before.fields.single { it.type == "YEAR_PERIOD" }.id
        assertEquals("PERIOD", after.fields.single { it.id == period }.type)
        assertEquals("2000:2024", after.values.single { it.fieldId == period }.textValue)
        assertNull(after.values.single { it.fieldId == period }.firstYear)
        assertNull(after.values.single { it.fieldId == period }.latestYear)
        assertEquals(upgraded, upgraded.withUnifiedDates())
    }

    @Test fun duplicatesAndBadReferencesAreRejected() {
        val p = fixture()
        rejected(p.copy(collections = p.collections + p.collections))
        rejected(modified { it.copy(values = it.values + it.values.first()) })
        rejected(modified { it.copy(values = it.values.map { v -> v.copy(cardId = Rules.newId()) }) })
        rejected(modified { it.copy(ratingOptions = it.ratingOptions.map { o -> o.copy(fieldId = Rules.newId()) }) })
        rejected(modified { it.copy(fields = it.fields.map { f -> f.copy(collectionId = Rules.newId()) }) })
        rejected(modified { it.copy(collection = it.collection.copy(secondaryFieldId = it.fields.single { f -> f.isPrimary }.id)) })
        rejected(modified { it.copy(collection = it.collection.copy(sortFieldId = it.fields.single { f -> f.archived }.id)) })
        rejected(modified { it.copy(collection = it.collection.copy(sortStatus = "UNKNOWN")) })
        rejected(modified { it.copy(collection = it.collection.copy(sortFieldId = it.fields.single { f -> f.isPrimary }.id)) })
        rejected(modified { it.copy(cards = it.cards.map { k -> k.copy(collectionId = Rules.newId()) }) })
    }

    @Test fun malformedTypedValuesAndInvalidPrimaryAreRejected() {
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(textValue = "mixed") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(numberValue = "NaN") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(numberValue = "1E+100001") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.latestYear != null) v.copy(latestYear = 1999) else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-04") v.copy(textValue = "2024-13") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "1999,2005,2024") v.copy(textValue = "2024,1999") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29") v.copy(textValue = "2023-02-29") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "1998,2020-04,2024-02-29") v.copy(textValue = "2024-02-29,1998") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29:2025-03") v.copy(textValue = "2024-02-29:2024-02-28") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2000:2024,2025-03-01:2026") v.copy(textValue = "2000:2024,2000:2024") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.ratingOptionId != null) v.copy(ratingOptionId = Rules.newId()) else v }) })
        rejected(modified { s -> s.copy(fields = s.fields.map { f -> if (f.isPrimary) f.copy(archived = true) else f }) })
        rejected(modified { s -> s.copy(fields = s.fields.map { f -> if (f.isPrimary) f.copy(sortable = false) else f }) })
        rejected(modified { s -> s.copy(fields = s.fields.map { f -> f.copy(isPrimary = false) }) })
        rejected(fixture().copy(preferences = AppPreferences(readFailed = true)))
    }
    @Test fun duplicateNamesAreLabelsButIdsRemainUnique() {
        val profile = fixture()
        val old = profile.collections.single()
        val first = old.fields.first()
        val repeated = first.copy(id = Rules.newId(), position = old.fields.size, isPrimary = false)
        val anotherCard = old.cards.single().copy(id = Rules.newId())
        val withDuplicates = old.copy(fields = old.fields + repeated, cards = old.cards + anotherCard,
            values = old.values + old.values.single { it.fieldId == first.id }.copy(cardId = anotherCard.id))
        val secondId = Rules.newId()
        val second = CollectionSnapshot(old.collection.copy(id = secondId, creationOrder = old.collection.creationOrder + 1,
            sortFieldId = null, secondaryFieldId = null, sortStatus = null),
            listOf(first.copy(id = Rules.newId(), collectionId = secondId)), emptyList(), emptyList(), emptyList())
        ProfileBackupValidation.validate(profile.copy(collections = listOf(withDuplicates, second)))
        rejected(profile.copy(collections = listOf(withDuplicates.copy(cards = withDuplicates.cards + anotherCard))))
        rejected(profile.copy(collections = listOf(withDuplicates.copy(fields = withDuplicates.fields + repeated))))
    }

    @Test fun fullyEmptyCardsAreRejectedButArchivedOnlyValuesAreValid() {
        val p = fixture()
        rejected(modified { it.copy(values = emptyList()) })
        val s = p.collections.single()
        val archived = s.values.first { v -> s.fields.any { f -> f.id == v.fieldId && f.archived } }
        ProfileBackupValidation.validate(p.copy(collections = listOf(s.copy(values = listOf(archived)))))
        rejected(modified { it.copy(cards = it.cards + it.cards.single().copy(id = Rules.newId())) })
    }

}
