package com.whisperlm.app.core.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Database(
    entities = [
        PersonEntity::class,
        VoiceSampleEntity::class,
        DialogueEntity::class,
        SpeakerEntity::class,
        SegmentEntity::class,
        ChatMessageEntity::class,
    ],
    version = 3,
    exportSchema = true,
    autoMigrations = [AutoMigration(1, 2), AutoMigration(2, 3, spec = MnemeDatabase.HearTheWordlessAgain::class)],
)
abstract class MnemeDatabase : RoomDatabase() {
    abstract fun persons(): PersonDao
    abstract fun dialogues(): DialogueDao
    abstract fun chat(): ChatDao

    /**
     * Up to version 2.1 a recording was put aside as silent whenever the voice detector
     * heard nobody in it, and in a noisy room or from far away it hears nobody while
     * people talk. Whatever came out without a word is listened to once more: after
     * everything that is new, and only until somebody says that it is enough.
     *
     * A conversation whose lines somebody deleted still has its voices, and is left alone.
     */
    class HearTheWordlessAgain : AutoMigrationSpec {
        override fun onPostMigrate(connection: SQLiteConnection) = connection.execSQL(WORDLESS_WAIT_AGAIN)
    }

    companion object {
        const val NAME = "mneme.db"

        internal const val WORDLESS_WAIT_AGAIN =
            "UPDATE dialogues SET state = ${DialogueEntity.STATE_AGAIN} WHERE state = ${DialogueEntity.STATE_READY} AND audio_file IS NOT NULL " +
                "AND NOT EXISTS (SELECT 1 FROM segments WHERE dialogue_id = dialogues.id) " +
                "AND NOT EXISTS (SELECT 1 FROM speakers WHERE dialogue_id = dialogues.id)"
    }
}
