package com.valenting.ratinglist.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Additive only: never copy, rewrite or delete an existing profile row. */
internal val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_enrollment` (`singletonId` INTEGER NOT NULL, `accountId` TEXT NOT NULL, `namespace` TEXT NOT NULL, `profileId` TEXT NOT NULL, `epochId` TEXT NOT NULL, `replicaId` TEXT NOT NULL, `appliedCommitId` TEXT NOT NULL, `appliedStateId` TEXT NOT NULL, `journalRevision` INTEGER NOT NULL, `protocolVersion` INTEGER NOT NULL, PRIMARY KEY(`singletonId`))")
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_contents` (`contentHash` TEXT NOT NULL, `byteCount` INTEGER NOT NULL, `payloadHash` TEXT NOT NULL, PRIMARY KEY(`contentHash`))")
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_chunks` (`contentHash` TEXT NOT NULL, `partIndex` INTEGER NOT NULL, `payload` BLOB NOT NULL, PRIMARY KEY(`contentHash`, `partIndex`), FOREIGN KEY(`contentHash`) REFERENCES `sync_contents`(`contentHash`) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_commits` (`id` TEXT NOT NULL, `parentIds` TEXT NOT NULL, `kind` TEXT NOT NULL, `resolutionOf` TEXT, `contentHash` TEXT NOT NULL, `remoteVerified` INTEGER NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`contentHash`) REFERENCES `sync_contents`(`contentHash`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_commits_contentHash` ON `sync_commits` (`contentHash`)")
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_image_pins` (`contentHash` TEXT NOT NULL, `imageHash` TEXT NOT NULL, PRIMARY KEY(`contentHash`, `imageHash`), FOREIGN KEY(`contentHash`) REFERENCES `sync_contents`(`contentHash`) ON UPDATE NO ACTION ON DELETE CASCADE)")
    }
}

/** Keep all existing v16 history and profile rows. No enrolled replica is
 * marked deferred by a migration alone. */
internal val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_deferred_local` (`singletonId` INTEGER NOT NULL, `epochId` TEXT NOT NULL, `baseCommitId` TEXT NOT NULL, `baseStateId` TEXT NOT NULL, `liveStateId` TEXT NOT NULL, `liveContentHash` TEXT NOT NULL, PRIMARY KEY(`singletonId`), FOREIGN KEY(`singletonId`) REFERENCES `sync_enrollment`(`singletonId`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
    }
}

/** One local handoff receipt; all earlier tables and rows remain untouched. */
internal val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_epoch_receipt` (`singletonId` INTEGER NOT NULL, `accountId` TEXT NOT NULL, `namespace` TEXT NOT NULL, `replicaId` TEXT NOT NULL, `link` TEXT NOT NULL, `coveredIds` TEXT NOT NULL, `sourceAppliedId` TEXT NOT NULL, `sourceStateId` TEXT NOT NULL, `successorAppliedId` TEXT NOT NULL, `successorStateId` TEXT NOT NULL, `handoffRevision` INTEGER NOT NULL, PRIMARY KEY(`singletonId`), FOREIGN KEY(`singletonId`) REFERENCES `sync_enrollment`(`singletonId`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
    }
}

/** Preserve all profile and journal rows, including covered handoffs. */
internal val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_recovery_receipt` (`singletonId` INTEGER NOT NULL, `linkId` TEXT NOT NULL, `knownOldIds` TEXT NOT NULL, `knownSuccessorIds` TEXT NOT NULL, `knownProofIds` TEXT NOT NULL, `knownCompletedProofIds` TEXT NOT NULL, `storedOldIds` TEXT NOT NULL, `completedProofs` TEXT NOT NULL, PRIMARY KEY(`singletonId`), FOREIGN KEY(`singletonId`) REFERENCES `sync_epoch_receipt`(`singletonId`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
    }
}

/** Old-device recovery observations are separate from completed receipts. */
internal val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_handoff_observation` (`singletonId` INTEGER NOT NULL, `link` TEXT NOT NULL, `knownOldIds` TEXT NOT NULL, `knownSuccessorIds` TEXT NOT NULL, `knownProofIds` TEXT NOT NULL, `knownCompletedProofIds` TEXT NOT NULL, PRIMARY KEY(`singletonId`), FOREIGN KEY(`singletonId`) REFERENCES `sync_enrollment`(`singletonId`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
    }
}

/** Add bounded multi-epoch evidence without modifying existing data. */
internal val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS `sync_chain_evidence` (`slot` TEXT NOT NULL, `singletonId` INTEGER NOT NULL, `accountId` TEXT NOT NULL, `namespace` TEXT NOT NULL, `replicaId` TEXT NOT NULL, `evidence` TEXT NOT NULL, PRIMARY KEY(`slot`), FOREIGN KEY(`singletonId`) REFERENCES `sync_enrollment`(`singletonId`) ON UPDATE NO ACTION ON DELETE NO ACTION)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_sync_chain_evidence_singletonId` ON `sync_chain_evidence` (`singletonId`)")
    }
}
