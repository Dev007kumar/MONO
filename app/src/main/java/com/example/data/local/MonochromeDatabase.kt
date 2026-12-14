package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.model.InstanceStatus

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        ApiInstanceEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class MonochromeDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun apiInstanceDao(): ApiInstanceDao

    companion object {
        @Volatile
        private var INSTANCE: MonochromeDatabase? = null

        val defaultInstances: List<ApiInstanceEntity> = listOf(
            ApiInstanceEntity(
                name = "Audius Global Gateway",
                baseUrl = "https://api.audius.co",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 0
            ),
            ApiInstanceEntity(
                name = "Audius Node Primary",
                baseUrl = "https://discoveryprovider.audius.co",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 1
            ),
            ApiInstanceEntity(
                name = "Audius Node Secondary",
                baseUrl = "https://discoveryprovider2.audius.co",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 2
            ),
            ApiInstanceEntity(
                name = "Audius Node Tertiary",
                baseUrl = "https://discoveryprovider3.audius.co",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 3
            ),
            ApiInstanceEntity(
                name = "Monochrome Official",
                baseUrl = "https://api.monochrome.st",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 4
            )
        )

        fun getInstance(context: Context): MonochromeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MonochromeDatabase::class.java,
                    "monochrome_library.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
