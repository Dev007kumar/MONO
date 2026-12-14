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
    version = 1,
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
                name = "Monochrome Official",
                baseUrl = "https://api.monochrome.tf",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 0
            ),
            ApiInstanceEntity(
                name = "HiFi Spotisaver One",
                baseUrl = "https://hifi-one.spotisaver.net",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 1
            ),
            ApiInstanceEntity(
                name = "HiFi Spotisaver Two",
                baseUrl = "https://hifi-two.spotisaver.net",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 2
            ),
            ApiInstanceEntity(
                name = "Triton Squid",
                baseUrl = "https://triton.squid.wtf",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 3
            ),
            ApiInstanceEntity(
                name = "QQDL Hund",
                baseUrl = "https://hund.qqdl.site",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 4
            ),
            ApiInstanceEntity(
                name = "QQDL Katze",
                baseUrl = "https://katze.qqdl.site",
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = 5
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
