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
    version = 5,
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
            "Monochrome EU" to "https://eu-central.monochrome.tf",
            "Monochrome US" to "https://us-west.monochrome.tf",
            "Monochrome Arran" to "https://arran.monochrome.tf",
            "Monochrome Official" to "https://api.monochrome.tf",
            "Triton Squid" to "https://triton.squid.wtf",
            "QQDL Wolf" to "https://wolf.qqdl.site",
            "QQDL Maus" to "https://maus.qqdl.site",
            "QQDL Vogel" to "https://vogel.qqdl.site",
            "QQDL Hund" to "https://hund.qqdl.site",
            "QQDL Katze" to "https://katze.qqdl.site",
            "P1nkhamster" to "https://hifi.p1nkhamster.xyz"
        ).mapIndexed { index, (name, url) ->
            ApiInstanceEntity(
                name = name,
                baseUrl = url,
                isEnabled = true,
                isCustom = false,
                status = InstanceStatus.UNTESTED.name,
                priority = index
            )
        }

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
