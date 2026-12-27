package com.whisperlm.app.core.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        PersonEntity::class,
        VoiceSampleEntity::class,
        DialogueEntity::class,
        SpeakerEntity::class,
        SegmentEntity::class,
        ChatMessageEntity::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(1, 2)],
)
abstract class MnemeDatabase : RoomDatabase() {
    abstract fun persons(): PersonDao
    abstract fun dialogues(): DialogueDao
    abstract fun chat(): ChatDao

    companion object {
        const val NAME = "mneme.db"
    }
}
