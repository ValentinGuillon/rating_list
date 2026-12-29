package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.data.reminders.reminderRows
import com.valenting.ratinglist.data.reminders.nextOccurrence
import com.valenting.ratinglist.domain.*
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderRepositoryTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private val device = CollectionRules.newId()
    private val now = Instant.parse("2026-12-28T12:00:00Z")
    private val zone = ZoneId.of("UTC")
    private val date = PartialDate.decode("@3/9/0")
    private fun config(offset: Long = 0, enabled: Boolean = true) = requireNotNull(ReminderSchedule.configure(
        PartialDate.decode("@3/9/0/0"), true, offset, enabled, now, zone))
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db, reminderDeviceId = device)
    }
    @After fun close() { db.close() }
    private suspend fun collection(name: String): Pair<String, String> {
        val id = repo.createCollection(name, listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Date", FieldType.DATE)))
        return id to repo.snapshot(id)!!.fields.single { it.type == FieldType.DATE.name }.id
    }
    private suspend fun entries(card: String, field: String) = DateEntryMetadataCodec.decode(requireNotNull(db.collectionDao().value(card, field)!!.dateEntryMetadata))

    @Test fun reorderIdenticalDatesPreservesRemindersAndActivation() = runBlocking {
        val (id, field) = collection("Dates")
        val a = DateEntryMetadata(reminder = config())
        val b = DateEntryMetadata(reminder = config(3600))
        val card = repo.createNamedCard(id, "Two dates", mapOf(field to FieldValue.Dates(listOf(date, date), listOf(a, b))))
        val original = entries(card, field)
        assertEquals(listOf(a.id, b.id), original.map { it.id })
        assertTrue(original.all { it.activation!!.startsWith("$device/") })
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date, date), original.reversed())))
        assertEquals(original.reversed(), entries(card, field))
        assertEquals(PartialDate.encodeList(listOf(date, date)), db.collectionDao().value(card, field)!!.textValue)
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date), listOf(original[1]))))
        assertEquals(listOf(original[1]), entries(card, field))
        repo.updateCard(card, mapOf(field to null))
        assertTrue(reminderRows(repo.reminderSnapshots()).isEmpty())
        assertNotNull(db.collectionDao().card(card))
    }

    @Test fun importRetainsConfigurationsButNeverActivatesAutomatically() = runBlocking {
        val (id, field) = collection("Portable")
        val configured = listOf(DateEntryMetadata(reminder = config()), DateEntryMetadata(reminder = config(enabled = false)))
        val card = repo.createNamedCard(id, "Portable", mapOf(field to FieldValue.Dates(listOf(date, date), configured)))
        val before = entries(card, field)
        val exported = repo.exportProfile(AppPreferences())
        assertEquals(2, exported.configuredReminderCount)
        assertEquals(1, exported.enabledReminderCount)
        val decoded = ProfileBackupCodec.decode(ProfileBackupCodec.encode(exported))
        assertEquals(exported, decoded)
        repo.replaceProfileWithTestBackup(decoded)
        val imported = entries(card, field)
        assertEquals(configured, imported)
        assertTrue(reminderRows(repo.reminderSnapshots()).all { it.nextOccurrence(device, now, zone, null) == null })
        // A normal unrelated edit is not consent to activate imported reminders.
        repo.updateNamedCard(card, "Renamed")
        assertEquals(imported, entries(card, field))
        repo.activateReminders()
        val active = entries(card, field)
        assertNotEquals(before[0].activation, active[0].activation)
        assertTrue(active[0].activation!!.startsWith("$device/"))
        assertNull(active[1].activation)
        assertEquals(exported.collections.single().values.single { it.fieldId == field }.dateEntryMetadata,
            DateEntryMetadataCodec.portable(db.collectionDao().value(card, field)!!.dateEntryMetadata))
    }

    @Test fun archiveSuspendsAndRestoreResumesWithoutLosingConfiguration() = runBlocking {
        val (id, field) = collection("Archives")
        val card = repo.createCard(id, mapOf(field to FieldValue.Dates(listOf(date), listOf(DateEntryMetadata(reminder = config())))))
        val before = entries(card, field)
        fun next(rows: List<com.valenting.ratinglist.data.reminders.ReminderRow>) = rows.single().nextOccurrence(device, now, zone, null)
        assertNotNull(next(reminderRows(repo.reminderSnapshots())))
        repo.setFieldArchived(id, field, true)
        assertNull(next(reminderRows(repo.reminderSnapshots())))
        assertEquals(before, entries(card, field))
        repo.setFieldArchived(id, field, false)
        assertNotNull(next(reminderRows(repo.reminderSnapshots())))
        repo.setCollectionArchived(id, true)
        assertNull(next(reminderRows(repo.reminderSnapshots())))
        repo.restoreArchivedCollection(id)
        assertNotNull(next(reminderRows(repo.reminderSnapshots())))
        repo.deleteField(id, field)
        assertNull(db.collectionDao().card(card)) // Removing the final value removes the card.
        assertTrue(reminderRows(repo.reminderSnapshots()).isEmpty())
    }

    @Test fun invalidAlignmentAndForeignOccurrenceIdsRollBack() = runBlocking {
        val (id, field) = collection("Integrity")
        val first = DateEntryMetadata(reminder = config())
        val card = repo.createNamedCard(id, "One", mapOf(field to FieldValue.Dates(listOf(date), listOf(first))))
        val other = repo.createNamedCard(id, "Two", mapOf(field to FieldValue.Dates(listOf(date))))
        val before = repo.snapshot(id)!!
        assertTrue(runCatching { repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date, date), listOf(first)))) }.isFailure)
        assertTrue(runCatching { repo.updateCard(other, mapOf(field to FieldValue.Dates(listOf(date), listOf(first)))) }.isFailure)
        assertEquals(before, repo.snapshot(id))
        assertTrue(runCatching { repo.deleteCards(id, setOf(card, CollectionRules.newId())) }.isFailure)
        assertEquals(before, repo.snapshot(id))
        repo.deleteCards(id, setOf(card, other))
        assertTrue(reminderRows(repo.reminderSnapshots()).isEmpty())
    }

    @Test fun simultaneousOccurrencesAcrossCollectionsAndDeviceLocalActivation() = runBlocking {
        for (name in listOf("First", "Second")) {
            val (id, field) = collection(name)
            repo.createNamedCard(id, name, mapOf(field to FieldValue.Dates(listOf(date), listOf(DateEntryMetadata(reminder = config())))))
        }
        val rows = reminderRows(repo.reminderSnapshots())
        val due = rows.mapNotNull { it.nextOccurrence(device, now, zone, null) }
        assertEquals(2, due.size)
        assertEquals(1, due.groupBy { it.atMillis }.size)
        assertEquals(2, rows.map { it.card.id }.distinct().size)
        assertTrue(rows.all { it.nextOccurrence(CollectionRules.newId(), now, zone, null) == null })
        assertTrue(rows.all { row -> row.nextOccurrence(device, now, zone, due.first().event)!!.event > due.first().event })
    }

    @Test fun directReminderEditTargetsOneOccurrenceAndPreservesDateValue() = runBlocking {
        val (id, field) = collection("Direct")
        val card = repo.createNamedCard(id, "Two identical dates", mapOf(field to FieldValue.Dates(listOf(date, date))))
        val initial = entries(card, field)
        val value = db.collectionDao().value(card, field)!!
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date, date), initial.reversed())), preserveDateReminders = true)
        repo.updateDateReminder(card, field, date, initial[1], config())
        val after = entries(card, field)
        assertEquals(initial[1].id, after[0].id)
        assertEquals(config(), after[0].reminder)
        assertTrue(after[0].activation!!.startsWith("$device/"))
        assertEquals(initial[0], after[1])
        assertEquals(value.copy(dateEntryMetadata = db.collectionDao().value(card, field)!!.dateEntryMetadata), db.collectionDao().value(card, field))
        assertTrue(runCatching { repo.updateDateReminder(card, field, date, initial[1], null) }.isFailure)
        assertEquals(after, entries(card, field))
        repo.updateDateReminder(card, field, date, after[0], config(enabled = false))
        val disabled = entries(card, field)
        assertEquals(config(enabled = false), disabled[0].reminder)
        assertNull(disabled[0].activation)
        repo.updateDateReminder(card, field, date, disabled[0], null)
        assertEquals(initial.reversed(), entries(card, field))
        assertEquals(value.textValue, db.collectionDao().value(card, field)!!.textValue)
    }

    @Test fun ordinaryDateEditsKeepLatestReminderAndNeverOptImportedReminderIn() = runBlocking {
        val (id, field) = collection("Staged editor")
        val card = repo.createNamedCard(id, "Dates", mapOf(field to FieldValue.Dates(listOf(date, date))))
        val staleDraft = entries(card, field)
        repo.updateDateReminder(card, field, date, staleDraft[1], config(3600))
        val saved = entries(card, field)[1]
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date, date), staleDraft.reversed())), preserveDateReminders = true)
        assertEquals(listOf(saved, staleDraft[0]), entries(card, field))
        val revised = PartialDate.decode("@3/10/0")
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(revised, date), staleDraft.reversed())), preserveDateReminders = true)
        val changed = entries(card, field)[0]
        assertEquals(saved.id, changed.id)
        val changedConfig = requireNotNull(changed.reminder)
        assertEquals(PartialDate.decode("@3/10/0/0"), changedConfig.pattern)
        assertEquals(3600L, changedConfig.offsetSeconds)
        assertNotEquals(saved.activation, changed.activation)
        assertTrue(changed.activation!!.startsWith("$device/"))
        assertTrue(runCatching { repo.updateDateReminder(card, field, date, saved, null) }.isFailure)
        val exported = repo.exportProfile(AppPreferences())
        repo.replaceProfileWithTestBackup(exported)
        val imported = entries(card, field)
        assertNull(imported[0].activation)
        repo.updateCard(card, mapOf(field to FieldValue.Dates(listOf(date, date), imported)), preserveDateReminders = true)
        val updated = entries(card, field)[0]
        assertEquals(config(3600), updated.reminder)
        assertNull(updated.activation)
        repo.updateDateReminder(card, field, date, updated, updated.reminder)
        assertTrue(entries(card, field)[0].activation!!.startsWith("$device/"))
    }

    @Test fun directReminderEditRejectsArchivedAndRemovedTargets() = runBlocking {
        val (id, field) = collection("Archived target")
        val card = repo.createNamedCard(id, "Dates", mapOf(field to FieldValue.Dates(listOf(date))))
        val entry = entries(card, field).single()
        repo.setFieldArchived(id, field, true)
        assertTrue(runCatching { repo.updateDateReminder(card, field, date, entry, config()) }.isFailure)
        assertEquals(listOf(entry), entries(card, field))
        repo.setFieldArchived(id, field, false)
        repo.setCollectionArchived(id, true)
        assertTrue(runCatching { repo.updateDateReminder(card, field, date, entry, config()) }.isFailure)
        repo.restoreArchivedCollection(id)
        repo.updateCard(card, mapOf(field to null), preserveDateReminders = true)
        assertTrue(runCatching { repo.updateDateReminder(card, field, date, entry, config()) }.isFailure)
        assertNull(db.collectionDao().value(card, field))
    }

}
