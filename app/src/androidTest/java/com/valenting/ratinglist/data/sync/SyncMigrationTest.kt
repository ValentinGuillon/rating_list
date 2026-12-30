package com.valenting.ratinglist.data.sync

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.FieldValue
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Start from the ACTUAL committed v15 schema exported by Room, not a
 * hand-written approximation of the preceding database. The Room Gradle
 * plugin includes the configured schema directory in androidTest assets. */
@RunWith(AndroidJUnit4::class)
class SyncMigrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val orders = linkedMapOf("collections" to "id", "fields" to "id", "cards" to "id",
        "choice_options" to "id", "field_values" to "cardId, fieldId", "profile_state" to "singletonId")
    private fun rows(cursor: Cursor): List<List<String?>> = cursor.use { c ->
        buildList { while (c.moveToNext()) add(List(c.columnCount) { i -> if (c.isNull(i)) null else c.getString(i) }) }
    }
    private fun Boolean.sql() = if (this) 1 else 0

    @Test fun migrateRealSchema15WithAllFixtureDataAndLocalStateWithoutLoss() = runBlocking<Unit> {
        val context = instrumentation.targetContext
        val name = "sync-migration-${Rules.newId()}.db"
        val path = context.getDatabasePath(name)
        check(path.parentFile!!.isDirectory || path.parentFile!!.mkdirs())
        val fixture = readSyncFixture("rating-list-test-profile-reminders.zip")
        val metadata = requireNotNull(fixture.metadata)
        val schema = instrumentation.context.assets.open("com.valenting.ratinglist.data.local.RatingListDatabase/15.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(15, schema.getInt("version"))
        assertEquals("65ad1d0f40c17e2aea06ec27cf82a860", schema.getString("identityHash"))
        try {
            val before = SQLiteDatabase.openOrCreateDatabase(path, null).use { old ->
                old.setForeignKeyConstraintsEnabled(true)
                old.beginTransaction()
                try {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i)
                        val table = entity.getString("tableName")
                        old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                        val indices = entity.optJSONArray("indices")
                        if (indices != null) for (j in 0 until indices.length())
                            old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
                    var activated = 0
                    for (s in fixture.collections) {
                        val c = s.collection
                        old.execSQL("INSERT INTO collections(id,name,nameKey,archived,sortFieldId,descending,secondaryFieldId,creationOrder,sortChoiceId,sortTagKeys,sortStrategy,searchCriteria) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any?>(c.id,c.name,c.nameKey,c.archived.sql(),c.sortFieldId,c.descending.sql(),c.secondaryFieldId,c.creationOrder,c.sortChoiceId,c.sortTagKeys,c.sortStrategy,c.searchCriteria))
                        for (f in s.fields) old.execSQL("INSERT INTO fields(id,collectionId,name,nameKey,type,position,sortable,isPrimary,archived) VALUES(?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any?>(f.id,f.collectionId,f.name,f.nameKey,f.type,f.position,f.sortable.sql(),f.isPrimary.sql(),f.archived.sql()))
                        for (k in s.cards) old.execSQL("INSERT INTO cards(id,collectionId,addedAt) VALUES(?,?,?)", arrayOf<Any?>(k.id,k.collectionId,k.addedAt))
                        for (o in s.choiceOptions) old.execSQL("INSERT INTO choice_options(id,fieldId,label,labelKey,position) VALUES(?,?,?,?,?)",
                            arrayOf<Any?>(o.id,o.fieldId,o.label,o.labelKey,o.position))
                        for (v in s.values) {
                            val localMetadata = v.dateEntryMetadata?.let { raw -> DateEntryMetadataCodec.encode(DateEntryMetadataCodec.decode(raw).map { e ->
                                if (e.reminder?.enabled == true) { activated++; e.copy(activation = "${Rules.newId()}/${Rules.newId()}") } else e
                            }) }
                            old.execSQL("INSERT INTO field_values(cardId,fieldId,collectionId,textValue,numberValue,firstYear,latestYear,choiceOptionId,dateEntryMetadata) VALUES(?,?,?,?,?,?,?,?,?)",
                                arrayOf<Any?>(v.cardId,v.fieldId,v.collectionId,v.textValue,v.numberValue,v.firstYear,v.latestYear,v.choiceOptionId,localMetadata))
                        }
                    }
                    assertTrue(activated > 0)
                    old.execSQL("INSERT INTO profile_state(singletonId,profileId,revision,stateId,parentStateId,coveredStateId,lastBackupId,lastBackupAt) VALUES(1,?,?,?,?,?,?,?)",
                        arrayOf<Any?>(metadata.head.profileId,metadata.head.revision,metadata.head.stateId,metadata.head.parentStateId,
                            metadata.head.stateId,metadata.backupId,metadata.exportedAt))
                    old.version = 15
                    old.setTransactionSuccessful()
                } finally { old.endTransaction() }
                assertTrue(rows(old.rawQuery("PRAGMA foreign_key_check", null)).isEmpty())
                orders.mapValues { (table, order) -> rows(old.rawQuery("SELECT * FROM $table ORDER BY $order", null)) }
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
            try {
                // Room validates migrated schema against the generated v21 model on open.
                val sqlite = db.openHelper.readableDatabase
                assertEquals(listOf(listOf("21")), rows(sqlite.query("PRAGMA user_version")))
                assertEquals(before, orders.mapValues { (table, order) -> rows(sqlite.query("SELECT * FROM $table ORDER BY $order")) })
                assertEquals(listOf(listOf("ok")), rows(sqlite.query("PRAGMA integrity_check")))
                assertTrue(rows(sqlite.query("PRAGMA foreign_key_check")).isEmpty())
                for (table in listOf("sync_enrollment", "sync_contents", "sync_chunks", "sync_commits", "sync_image_pins", "sync_deferred_local", "sync_epoch_receipt", "sync_recovery_receipt", "sync_handoff_observation", "sync_chain_evidence"))
                    assertEquals(listOf(listOf("0")), rows(sqlite.query("SELECT COUNT(*) FROM $table")))
                val repo = CollectionRepository(db)
                val state = repo.initializeProfileState()
                assertEquals(metadata.head, state.head)
                assertEquals(metadata.backupId, state.lastBackupId)
                assertFalse(state.needsBackup)
                val after = repo.exportProfile(AppPreferences())
                assertEquals(metadata.contentHash, requireNotNull(after.metadata).contentHash)
                assertEquals(fixture.imageHashes, after.imageHashes)
                assertEquals(SyncContent.capture(fixture.collections), SyncContent.capture(after.collections))
                assertNull(SyncJournal(db).read())
                // An ordinary content edit after upgrade still works and does not enroll.
                val active = fixture.collections.first { !it.collection.archived }.collection.id
                repo.renameCollection(active, "After migration")
                assertTrue(repo.initializeProfileState().needsBackup)
                assertNull(SyncJournal(db).read())
                assertEquals("After migration", requireNotNull(repo.snapshot(active)).collection.name)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun migrateRealSchema16PreservesPendingAndObservedJournalWithoutLoss() = runBlocking<Unit> {
        migrateJournal(16)
    }

    @Test fun migrateRealSchema17PreservesPendingConflictAndDeferredLiveTailWithoutLoss() = runBlocking<Unit> {
        migrateJournal(17)
    }

    @Test fun migrateRealSchema18PreservesCoveredHandoffAndPendingEdit() = runBlocking<Unit> {
        migrateJournal(18)
    }

    @Test fun migrateRealSchema19PreservesCompletedRecoveryAndPendingSuccessorEdit() = runBlocking<Unit> {
        migrateJournal(19)
    }

    @Test fun migrateRealSchema20PreservesPendingOldDeviceObservation() = runBlocking<Unit> {
        migrateJournal(20)
    }

    private suspend fun migrateJournal(version: Int) {
        require(version in 16..20)
        val context = instrumentation.targetContext
        val sourceName = "sync-migration-seed-${Rules.newId()}.db"
        val targetName = "sync-migration-v$version-${Rules.newId()}.db"
        val target = context.getDatabasePath(targetName)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        val schema = instrumentation.context.assets.open("com.valenting.ratinglist.data.local.RatingListDatabase/$version.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(version, schema.getInt("version"))
        val source = Room.databaseBuilder(context, RatingListDatabase::class.java, sourceName).build()
        try {
            val repo = CollectionRepository(source)
            val id = repo.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
            val primary = requireNotNull(repo.snapshot(id)).primaryField()
            repo.createCard(id, mapOf(primary.id to FieldValue.Text("Original")))
            val journal = SyncJournal(source)
            val root = journal.enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
            if (version == 20) {
                val link = SyncEpochLink.from(root.applied)
                val next = SyncCommit.create(link.successor, emptyList(), root.applied.content)
                repo.renameCollection(id, "Unpublished old edit")
                val local = requireNotNull(journal.read())
                val transition = SyncEpochTransition.verify(link, local.commits, listOf(next))
                val ledger = (SyncRecoveryLedger.verify(transition, emptyList()) as SyncRecoveryStatus.Complete).ledger
                val candidate = ledger.prepare() as SyncRecoveryPreparation.Candidate
                val evidence = SyncRemoteRecoveryObservation(SyncRemoteTarget("synthetic-account", "debug", root.applied.scope),
                    SyncRecoveryLedger.verify(transition, listOf(candidate.proof)))
                journal.noteHandoffObservation(local.enrollment, link, evidence)
                repo.renameCollection(id, "Still unpublished")
            } else if (version >= 18) {
                val link = SyncEpochLink.from(root.applied)
                val next = SyncCommit.create(link.successor, emptyList(), root.applied.content)
                repo.applySyncCoveredHandoff(root.enrollment, SyncEpochObservation.Linked(
                    SyncRemoteTarget("synthetic-account", "debug", root.applied.scope),
                    SyncEpochTransition.verify(link, root.commits, listOf(next))))
                if (version == 19) {
                    val late = SyncCommit.create(root.applied.scope, listOf(root.applied.id),
                        SyncContent.capture(root.applied.content.collections.map { snapshot ->
                            snapshot.copy(collection = snapshot.collection.copy(name = "Recovered old rename", nameKey = Rules.nameKey("Recovered old rename")))
                        }))
                    val before = root.commits + late
                    val ledger = (SyncRecoveryLedger.verify(SyncEpochTransition.verify(link, before, listOf(next)), emptyList()) as SyncRecoveryStatus.Complete).ledger
                    val candidate = ledger.prepare() as SyncRecoveryPreparation.Candidate
                    val evidence = SyncRemoteRecoveryObservation(SyncRemoteTarget("synthetic-account", "debug", root.applied.scope),
                        SyncRecoveryLedger.verify(SyncEpochTransition.verify(link, before, listOf(next, candidate.commit)), listOf(candidate.proof)))
                    val joined = requireNotNull(journal.read())
                    repo.applySyncRecovery(joined.enrollment, evidence)
                }
                repo.renameCollection(id, "Pending successor edit")
                val local = requireNotNull(journal.read())
                assertNotNull(local.epochReceipt)
                assertEquals(setOf(local.applied.id), local.pendingIds)
            } else {
                repo.renameCollection(id, "Pending local rename")
                val local = requireNotNull(journal.read())
                val remoteContent = SyncContent.capture(root.applied.content.collections.map { snapshot ->
                    snapshot.copy(collection = snapshot.collection.copy(name = "Observed remote rename", nameKey = Rules.nameKey("Observed remote rename")))
                })
                val remote = SyncCommit.create(root.applied.scope, listOf(root.applied.id), remoteContent)
                val observed = journal.observeVerified(local.enrollment, listOf(root.applied, remote))
                assertTrue(observed.plan is SyncPlan.Conflict)
                assertEquals(setOf(local.applied.id), observed.pendingIds)
                if (version == 17) source.withTransaction {
                    val dao = source.collectionDao()
                    val before = requireNotNull(dao.profileState())
                    dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred local rename", nameKey = Rules.nameKey("Deferred local rename")))
                    val next = before.changed()
                    SyncJournal(source, localCommitLimit = 1).captureLocalChange(before, next)
                    dao.upsertProfileState(next)
                }
            }
            val expected = requireNotNull(journal.read())
            assertEquals(version == 17, expected.deferredLocal != null)
            val head = repo.initializeProfileState()
            val tables = orders.keys + listOf("sync_enrollment", "sync_contents", "sync_chunks", "sync_commits", "sync_image_pins") +
                (if (version >= 17) listOf("sync_deferred_local") else emptyList()) +
                (if (version >= 18) listOf("sync_epoch_receipt") else emptyList()) +
                (if (version >= 19) listOf("sync_recovery_receipt") else emptyList()) +
                (if (version >= 20) listOf("sync_handoff_observation") else emptyList())
            val sqlite = source.openHelper.readableDatabase
            val physical = rows(sqlite.query("SELECT contentHash, partIndex, hex(payload) FROM sync_chunks ORDER BY contentHash, partIndex"))
            // Construct the genuine earlier database using the user's generated
            // official schema. Copy every row, including binary chunks;
            // do not simulate migration by simply downgrading user_version.
            SQLiteDatabase.openOrCreateDatabase(target, null).use { old ->
                old.setForeignKeyConstraintsEnabled(true)
                old.beginTransaction()
                try {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val entity = entities.getJSONObject(i)
                        val table = entity.getString("tableName")
                        old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                        val indices = entity.optJSONArray("indices")
                        if (indices != null) for (j in 0 until indices.length())
                            old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
                    for (table in tables) sqlite.query("SELECT * FROM $table").use { cursor ->
                        val columns = cursor.columnNames.joinToString(",") { "`$it`" }
                        val placeholders = List(cursor.columnCount) { "?" }.joinToString(",")
                        while (cursor.moveToNext()) {
                            val args = Array<Any?>(cursor.columnCount) { i -> when (cursor.getType(i)) {
                                Cursor.FIELD_TYPE_NULL -> null
                                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                                Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                                Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                                Cursor.FIELD_TYPE_STRING -> cursor.getString(i)
                                else -> error("Unknown SQLite column type")
                            } }
                            old.execSQL("INSERT INTO `$table` ($columns) VALUES ($placeholders)", args)
                        }
                    }
                    old.version = version
                    old.setTransactionSuccessful()
                } finally { old.endTransaction() }
                assertTrue(rows(old.rawQuery("PRAGMA foreign_key_check", null)).isEmpty())
                assertEquals(physical, rows(old.rawQuery("SELECT contentHash, partIndex, hex(payload) FROM sync_chunks ORDER BY contentHash, partIndex", null)))
            }
            val migrated = Room.databaseBuilder(context, RatingListDatabase::class.java, targetName)
                .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
            try {
                val db = migrated.openHelper.readableDatabase
                assertEquals(listOf(listOf("21")), rows(db.query("PRAGMA user_version")))
                assertEquals(listOf(listOf("ok")), rows(db.query("PRAGMA integrity_check")))
                assertTrue(rows(db.query("PRAGMA foreign_key_check")).isEmpty())
                assertEquals(physical, rows(db.query("SELECT contentHash, partIndex, hex(payload) FROM sync_chunks ORDER BY contentHash, partIndex")))
                assertEquals(expected, SyncJournal(migrated).read())
                assertEquals(head, CollectionRepository(migrated).initializeProfileState())
                assertEquals(if (version == 17) 1 else 0, migrated.syncJournalDao().deferredCount())
                assertEquals(expected.deferredLocal, SyncJournal(migrated).readDeferredLocal())
                assertEquals(if (version in 18..19) 1 else 0, migrated.syncJournalDao().epochReceiptCount())
                assertEquals(if (version == 19) 1 else 0, migrated.syncJournalDao().recoveryReceiptCount())
                assertEquals(if (version == 20) 1 else 0, migrated.syncJournalDao().handoffObservationCount())
                assertTrue(migrated.syncJournalDao().chainEvidence().isEmpty())
            } finally { migrated.close() }
        } finally {
            source.close()
            context.deleteDatabase(sourceName)
            context.deleteDatabase(targetName)
        }
    }

}
