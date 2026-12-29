package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import org.junit.Assert.*
import org.junit.Test

class ProfileBackupValidationTest {
    private fun metadata(raw: String) = DateEntryMetadataCodec.encode(raw.split(',').map { DateEntryMetadata() })
    private fun FieldValueEntity.forCard(id: String) = copy(cardId = id, dateEntryMetadata = dateEntryMetadata?.let { metadata(requireNotNull(textValue)) })
    private fun fixture(): ProfileBackup {
        val id = Rules.newId()
        val fields = FieldType.selectable.mapIndexed { index, type ->
            FieldEntity(Rules.newId(), id, type.name, Rules.nameKey(type.name), type.name, index,
                sortable = true, isPrimary = index == 0, archived = type == FieldType.LONG_TEXT)
        }
        val card = CardEntity(Rules.newId(), id, 1)
        val option = ChoiceOptionEntity(Rules.newId(), fields.single { it.type == "CHOICE" }.id, "S", "s", 0)
        val values = fields.map { f ->
            val row = FieldValueEntity(card.id, f.id, id)
            when (FieldType.valueOf(f.type)) {
                FieldType.LONG_TEXT -> row.copy(textValue = "Line 1\nLine 2")
                FieldType.NUMBER -> row.copy(numberValue = "12.0000000000000000001")
                FieldType.YEAR -> row.copy(firstYear = 2024)
                FieldType.MONTH_YEAR -> row.copy(textValue = "2024-04")
                FieldType.YEARS -> row.copy(textValue = "1999,2005,2024")
                FieldType.DATE -> row.copy(textValue = "2024-02-29", dateEntryMetadata = metadata("2024-02-29"))
                FieldType.DATES -> row.copy(textValue = "1998,2020-04,2024-02-29")
                FieldType.YEAR_PERIOD -> row.copy(firstYear = 2000, latestYear = 2024)
                FieldType.PERIOD -> row.copy(textValue = "2024-02-29:2025-03")
                FieldType.PERIODS -> row.copy(textValue = "2000:2024,2025-03-01:2026")
                FieldType.DURATION -> row.copy(textValue = "2::3:::,:::::0,2::3:::")
                FieldType.CHOICE -> row.copy(choiceOptionId = option.id)
                FieldType.TAGS -> row.copy(textValue = "Drama\nScience fiction")
                FieldType.IMAGES -> row.copy(textValue = "a".repeat(64))
                FieldType.TEXT -> row.copy(textValue = "Été")
            }
        }
        val c = CollectionEntity(id, "Animé", Rules.nameKey("Animé"), archived = true,
            sortFieldId = option.fieldId, descending = true,
            secondaryFieldId = option.fieldId, creationOrder = 7, sortChoiceId = option.id)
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
        assertEquals(FieldType.selectable.size, profile.collections.single().values.size)
        ProfileBackupValidation.validate(ProfileBackup(AppPreferences(), emptyList()))
    }

    @Test fun currentProfilesRejectLegacyTypesAndInvalidChoices() {
        rejected(modified { s -> s.copy(fields = s.fields.map { f -> if (f.type == "DATE") f.copy(type = "YEAR") else f }) })
        rejected(modified { s -> s.copy(choiceOptions = emptyList()) })
        rejected(modified { s -> s.copy(choiceOptions = s.choiceOptions.map { it.copy(label = "-", labelKey = "-") }) })
        rejected(modified { s -> s.copy(choiceOptions = s.choiceOptions.map { it.copy(position = 2) }) })
        rejected(modified { s -> s.copy(choiceOptions = s.choiceOptions + s.choiceOptions.single().copy(id = Rules.newId(), position = 1)) })
        val p = fixture()
        val s = p.collections.single()
        val secondField = s.fields.single { it.type == "CHOICE" }.copy(id = Rules.newId(), position = s.fields.size)
        val secondOption = s.choiceOptions.single().copy(id = Rules.newId(), fieldId = secondField.id)
        val two = s.copy(fields = s.fields + secondField, choiceOptions = s.choiceOptions + secondOption)
        ProfileBackupValidation.validate(p.copy(collections = listOf(two)))
        rejected(p.copy(collections = listOf(two.copy(collection = two.collection.copy(sortChoiceId = secondOption.id)))))
        rejected(p.copy(collections = listOf(two.copy(values = two.values.map { if (it.choiceOptionId != null) it.copy(choiceOptionId = secondOption.id) else it }))))
    }

    @Test fun portableDateMetadataMustBeAlignedUniqueAndDeviceIndependent() {
        val p = fixture()
        val snapshot = p.collections.single()
        val date = snapshot.values.single { it.dateEntryMetadata != null }
        val entry = DateEntryMetadataCodec.decode(requireNotNull(date.dateEntryMetadata)).single()
        fun replace(next: FieldValueEntity) = p.copy(collections = listOf(snapshot.copy(values = snapshot.values.map { if (it == date) next else it })))
        rejected(replace(date.copy(dateEntryMetadata = null)))
        rejected(replace(date.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(entry, DateEntryMetadata())))))
        rejected(replace(date.copy(textValue = "2024-02-29,2024-02-29", dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(entry, entry)))))
        val reminder = com.valenting.ratinglist.domain.DateReminder(com.valenting.ratinglist.domain.PartialDate.decode("@0/2024/2/29/0/0/0"),
            false, 0, true, java.time.LocalDateTime.parse("2024-02-29T00:00"))
        val configured = entry.copy(reminder = reminder)
        ProfileBackupValidation.validate(replace(date.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(configured)))))
        val activated = configured.copy(activation = "${Rules.newId()}/${Rules.newId()}")
        rejected(replace(date.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(activated)))))
        val otherCard = snapshot.cards.single().copy(id = Rules.newId())
        rejected(p.copy(collections = listOf(snapshot.copy(cards = snapshot.cards + otherCard,
            values = snapshot.values + date.copy(cardId = otherCard.id)))))
    }

    @Test fun duplicatesAndBadReferencesAreRejected() {
        val p = fixture()
        rejected(p.copy(collections = p.collections + p.collections))
        rejected(modified { it.copy(values = it.values + it.values.first()) })
        rejected(modified { it.copy(values = it.values.map { v -> v.copy(cardId = Rules.newId()) }) })
        rejected(modified { it.copy(choiceOptions = it.choiceOptions.map { o -> o.copy(fieldId = Rules.newId()) }) })
        rejected(modified { it.copy(fields = it.fields.map { f -> f.copy(collectionId = Rules.newId()) }) })
        rejected(modified { it.copy(collection = it.collection.copy(secondaryFieldId = it.fields.single { f -> f.isPrimary }.id)) })
        rejected(modified { it.copy(collection = it.collection.copy(sortFieldId = it.fields.single { f -> f.archived }.id)) })
        rejected(modified { it.copy(collection = it.collection.copy(sortChoiceId = "UNKNOWN")) })
        rejected(modified { it.copy(collection = it.collection.copy(sortFieldId = it.fields.single { f -> f.isPrimary }.id)) })
        rejected(modified { it.copy(cards = it.cards.map { k -> k.copy(collectionId = Rules.newId()) }) })
    }

    @Test fun malformedTypedValuesAndInvalidPrimaryAreRejected() {
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(textValue = "mixed") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(numberValue = "NaN") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.numberValue != null) v.copy(numberValue = "1E+100001") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29:2025-03") v.copy(latestYear = 1999) else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29") v.copy(textValue = "2024-13") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29") v.copy(textValue = "2024,,1999") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29") v.copy(textValue = "2023-02-29") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29") v.copy(textValue = "2024-02-29,1998,") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29:2025-03") v.copy(textValue = "2024-02-29:2024-02-28") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.textValue == "2024-02-29:2025-03") v.copy(textValue = "2000:2024,2000:") else v }) })
        rejected(modified { s -> s.copy(values = s.values.map { v -> if (v.choiceOptionId != null) v.copy(choiceOptionId = Rules.newId()) else v }) })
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
        val anotherCard = old.cards.single().copy(id = Rules.newId(), addedAt = 2)
        val withDuplicates = old.copy(fields = old.fields + repeated, cards = old.cards + anotherCard,
            values = old.values + old.values.single { it.fieldId == first.id }.copy(cardId = anotherCard.id))
        val secondId = Rules.newId()
        val second = CollectionSnapshot(old.collection.copy(id = secondId, creationOrder = old.collection.creationOrder + 1,
            sortFieldId = null, secondaryFieldId = null, sortChoiceId = null),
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

    @Test fun tagsRequireOrderedCanonicalLabelsAndValidFieldScopedFilters() {
        val p = fixture()
        val s = p.collections.single()
        val field = s.fields.single { it.type == "TAGS" }
        val row = s.values.single { it.fieldId == field.id }
        fun withRow(raw: String) = p.copy(collections = listOf(s.copy(values = s.values.map { if (it == row) it.copy(textValue = raw) else it })))
        for (invalid in listOf("", "Drama\nDrama", " Drama", "Drama\n", "Drama\n\nScience fiction", "Drama\r")) rejected(withRow(invalid))
        val c = s.collection.copy(sortFieldId = field.id, sortChoiceId = null, sortTagKeys = "\nANY\nDrama\nScience fiction")
        ProfileBackupValidation.validate(p.copy(collections = listOf(s.copy(collection = c))))
        ProfileBackupValidation.validate(p.copy(collections = listOf(s.copy(collection = c.copy(sortTagKeys = "\nALL\nDrama\nScience fiction")))))
        ProfileBackupValidation.validate(withRow("Drama\nDRAMA"))
        for (bad in listOf("Drama", "\nANY\nunknown", "\nANY\ndrama", "\nANY\nScience fiction\nDrama", "\nANY\nDrama\nDrama", "", "\n", "\nALL\n", "\nALL\n\nDrama"))
            rejected(p.copy(collections = listOf(s.copy(collection = c.copy(sortTagKeys = bad)))))
        rejected(p.copy(collections = listOf(s.copy(collection = s.collection.copy(sortTagKeys = "\nANY\nDrama")))))
        val newCard = CardEntity(Rules.newId(), s.collection.id, 2)
        ProfileBackupValidation.validate(p.copy(collections = listOf(s.copy(cards = s.cards + newCard,
            values = s.values + row.copy(cardId = newCard.id, textValue = "drama")))))
    }

    @Test fun orderedRepeatedListsAreValidButEmptyOrMalformedStoredTokensAreRejected() {
        val profile = modified { s -> s.copy(values = s.values.map { v -> when {
            v.numberValue != null -> v.copy(numberValue = "1E+3,-2.5,0,-2.5,2/4,-1/3")
            v.textValue == "2024-02-29" -> v.copy(textValue = "2024-02-29,1999,2024-02-29", dateEntryMetadata = metadata("2024-02-29,1999,2024-02-29"))
            v.textValue == "2024-02-29:2025-03" -> v.copy(textValue = "2024:2025,1999:2000,2024:2025")
            else -> v
        } }) }
        ProfileBackupValidation.validate(profile)
        for (raw in listOf("", "1,,2", "1,2,", "01,2", "1,2.00", "1,NaN", "1,1E+100001", "1/0", "1/-2", "01/2", "1 / 2", "1.5/2", "1/2/3"))
            rejected(modified { s -> s.copy(values = s.values.map { if (it.numberValue != null) it.copy(numberValue = raw) else it }) })
    }
    @Test fun extendedDateAndPeriodPayloadsRemainStrict() {
        val original = fixture()
        val source = original.collections.single()
        val date = source.fields.single { it.type == FieldType.DATE.name }
        val period = source.fields.single { it.type == FieldType.PERIOD.name }
        fun replace(fieldId: String, raw: String) = original.copy(collections = listOf(source.copy(values = source.values.map {
            if (it.fieldId == fieldId) it.copy(textValue = raw, dateEntryMetadata = if (fieldId == date.id) metadata(raw) else null) else it
        })))
        ProfileBackupValidation.validate(replace(date.id, "@3/0/0,@1/2/29,@5/0,@3/0/0"))
        for (invalid in listOf("@1/2/30", "@4/60", "@0/2024", "@3/12/0,", "@2/31/24")) {
            assertTrue(runCatching { ProfileBackupValidation.validate(replace(date.id, invalid)) }.isFailure)
        }
        ProfileBackupValidation.validate(replace(period.id, "@1/2/29:@1/3/1,@3/23/0:@3/2/0,2024:PRESENT,@0/0:1,2024:PRESENT"))
        for (invalid in listOf("@1/2:PRESENT", "2024:@1/2", "2024:present", "2024-12-31:2024",
            "@1/2/29/23:@1/2/29/0", "2024:PRESENT,", "2024:", "PRESENT:2024", "2024:PRESENT:2025")) {
            rejected(replace(period.id, invalid))
        }
        // A Present marker remains readable regardless of a changed clock.
        ProfileBackupValidation.validate(replace(period.id, "@0/100000000000000000000000:PRESENT"))
    }

    @Test fun standaloneDurationsAcceptExplicitZerosAndRejectMixedOrNoncanonicalStorage() {
        val original = fixture()
        val source = original.collections.single()
        val field = source.fields.single { it.type == FieldType.DURATION.name }
        fun replace(raw: String, number: String? = null) = original.copy(collections = listOf(source.copy(values = source.values.map {
            if (it.fieldId == field.id) it.copy(textValue = raw, numberValue = number) else it
        })))
        ProfileBackupValidation.validate(replace("2::3:::,:::::0,::::90:,::::90:"))
        for (raw in listOf("", ":::::", ":::::0,", "::::90:,,::::90:", "01:::::", "-1:::::", "1.5:::::", "1/2:::::", "1::::")) {
            rejected(replace(raw))
        }
        rejected(replace(":::::0", "0"))
    }

    @Test fun addedOrderAndAdvancedSearchAreValidated() {
        val p = fixture()
        val s = p.collections.single()
        val option = s.choiceOptions.single()
        val criteria = mapOf(option.fieldId to com.valenting.ratinglist.domain.SearchCriterion.Choices(setOf(option.id)))
        val current = s.copy(collection = s.collection.copy(sortFieldId = com.valenting.ratinglist.domain.ADDED_SORT,
            sortChoiceId = null, searchCriteria = com.valenting.ratinglist.domain.SearchCodec.encode(criteria)))
        fun profile(snapshot: CollectionSnapshot) = p.copy(collections = listOf(snapshot))
        ProfileBackupValidation.validate(profile(current))
        ProfileBackupValidation.validate(profile(current.copy(cards = current.cards.map { it.copy(addedAt = 0) })))
        val original = current.cards.single()
        val duplicate = original.copy(id = Rules.newId())
        ProfileBackupValidation.validate(profile(current.copy(cards = current.cards + duplicate, values = current.values + current.values.map { it.forCard(duplicate.id) })))
        rejected(profile(current.copy(collection = current.collection.copy(sortStrategy = "START:LAST"))))
        val invalid = mapOf(option.fieldId to com.valenting.ratinglist.domain.SearchCriterion.Choices(setOf(Rules.newId())))
        rejected(profile(current.copy(collection = current.collection.copy(searchCriteria = com.valenting.ratinglist.domain.SearchCodec.encode(invalid)))))
    }

    @Test fun unknownAndIdenticalAddedTimestampsAreValid() {
        val p = fixture()
        val s = p.collections.single()
        val first = s.cards.single().copy(addedAt = null)
        val second = first.copy(id = Rules.newId())
        val both = s.copy(cards = listOf(first, second), values = s.values + s.values.map { it.forCard(second.id) })
        fun profile(snapshot: CollectionSnapshot) = p.copy(collections = listOf(snapshot))
        ProfileBackupValidation.validate(profile(both))
        ProfileBackupValidation.validate(profile(both.copy(cards = listOf(first, second.copy(addedAt = 1)))))
        for (timestamp in listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)) {
            ProfileBackupValidation.validate(profile(both.copy(cards = listOf(first, second.copy(addedAt = timestamp)))))
        }
        ProfileBackupValidation.validate(profile(both.copy(cards = listOf(first.copy(addedAt = 1), second.copy(addedAt = 1)))))
    }

}
