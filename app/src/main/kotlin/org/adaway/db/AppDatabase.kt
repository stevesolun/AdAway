package org.adaway.db

import android.content.Context

import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase

import org.adaway.R
import org.adaway.db.converter.ListTypeConverter
import org.adaway.db.converter.RuleKindConverter
import org.adaway.db.converter.ZonedDateTimeConverter
import org.adaway.db.dao.HostEntryDao
import org.adaway.db.dao.HostListItemDao
import org.adaway.db.dao.HostsSourceDao
import org.adaway.db.entity.HostListItem
import org.adaway.db.entity.HostsMeta
import org.adaway.db.entity.HostsSource
import org.adaway.db.entity.HostsStats
import org.adaway.db.entity.HostEntry
import org.adaway.db.entity.ListType
import org.adaway.db.entity.RootHostEntry
import org.adaway.db.entity.RootHostSkipEntry
import org.adaway.db.entity.RootHostStageEntry
import org.adaway.model.source.FilterListCatalog
import org.adaway.model.source.SiteCompatibilityAllowlist
import org.adaway.model.source.WaTgSafetyAllowlist
import org.adaway.util.AppExecutors

import java.util.concurrent.Executor

/**
 * Application database.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
@Database(
    entities = [
        HostsSource::class,
        HostListItem::class,
        HostEntry::class,
        RootHostEntry::class,
        RootHostSkipEntry::class,
        RootHostStageEntry::class,
        HostsMeta::class,
        HostsStats::class
    ],
    version = 33
)
@TypeConverters(ListTypeConverter::class, RuleKindConverter::class, ZonedDateTimeConverter::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun hostsSourceDao(): HostsSourceDao
    abstract fun hostsListItemDao(): HostListItemDao
    abstract fun hostEntryDao(): HostEntryDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        @JvmStatic
        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(AppDatabase::class.java) {
                instance ?: open(context.applicationContext).also { instance = it }
            }

        private fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "app.db")
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addCallback(creationCallback(context, AppExecutors.getInstance().diskIO()))
                .addMigrations(
                    Migrations.MIGRATION_1_2,
                    Migrations.MIGRATION_2_3,
                    Migrations.MIGRATION_3_4,
                    Migrations.MIGRATION_4_5,
                    Migrations.MIGRATION_5_6,
                    Migrations.MIGRATION_6_7,
                    Migrations.MIGRATION_7_8,
                    Migrations.MIGRATION_8_9,
                    Migrations.MIGRATION_9_10,
                    Migrations.MIGRATION_10_11,
                    Migrations.MIGRATION_11_12,
                    Migrations.MIGRATION_12_13,
                    Migrations.MIGRATION_13_14,
                    Migrations.MIGRATION_14_15,
                    Migrations.MIGRATION_15_16,
                    Migrations.MIGRATION_16_17,
                    Migrations.MIGRATION_17_18,
                    Migrations.MIGRATION_18_19,
                    Migrations.MIGRATION_19_20,
                    Migrations.MIGRATION_20_21,
                    Migrations.MIGRATION_21_22,
                    Migrations.MIGRATION_22_23,
                    Migrations.MIGRATION_23_24,
                    Migrations.MIGRATION_24_25,
                    Migrations.MIGRATION_25_26,
                    Migrations.MIGRATION_26_27,
                    Migrations.MIGRATION_27_28,
                    Migrations.MIGRATION_28_29,
                    Migrations.MIGRATION_29_30,
                    Migrations.MIGRATION_30_31,
                    Migrations.MIGRATION_31_32,
                    Migrations.MIGRATION_32_33
                )
                .build()

        @JvmStatic
        fun creationCallback(context: Context, diskIO: Executor): Callback =
            object : Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    optimizeCreatedDatabaseStorage(db)
                    db.execSQL("INSERT OR IGNORE INTO `hosts_meta` (`id`, `active_generation`) VALUES (0, 0)")
                    db.execSQL(
                        "INSERT OR IGNORE INTO `hosts_stats` " +
                            "(`id`, `blocked_count`, `blocked_exact_count`, " +
                            "`allowed_count`, `redirected_count`, `active_rule_count`) " +
                            "VALUES (0, 0, 0, 0, 0, 0)"
                    )
                    // Reserve the user identity before a restore or subscription can allocate its ID.
                    db.execSQL(
                        "INSERT INTO hosts_sources " +
                            "(id, label, url, enabled, allowEnabled, redirectEnabled, size, " +
                            "skipped_count, active_rule_count, blocked_count, blocked_exact_count, " +
                            "allowed_count, redirected_count, filter_list_compatibility_score) " +
                            "VALUES (?, ?, ?, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0)",
                        arrayOf(HostsSource.USER_SOURCE_ID, context.getString(R.string.hosts_user_source), HostsSource.USER_SOURCE_URL)
                    )
                    diskIO.execute {
                        initialize(getInstance(context))
                        WaTgSafetyAllowlist.ensureAllowlistSync(context)
                        SiteCompatibilityAllowlist.ensureAllowlistSync(context)
                    }
                }
            }

        /** Direct benchmark builders also need the optimizations Room annotations cannot express. */
        @JvmStatic
        fun optimizeCreatedDatabaseStorage(db: SupportSQLiteDatabase) {
            Migrations.optimizeHostEntriesStorage(db)
            Migrations.optimizeRootHostEntriesStorage(db)
        }

        private fun initialize(database: AppDatabase) {
            // The emptiness check and inserts must not interleave with restore or first-run setup.
            database.runInTransaction(Runnable {
                val sources = database.hostsSourceDao()
                if (sources.getAll().isNotEmpty()) return@Runnable
                sources.insertAll(FilterListCatalog.getDefaults().map { it.toHostsSource() })
                database.hostsListItemDao().insert(FilterListCatalog.FACEBOOK_WHITELIST_DOMAINS.map { domain ->
                    HostListItem().apply {
                        setType(ListType.ALLOWED)
                        setHost(domain)
                        setEnabled(true)
                        setSourceId(HostsSource.USER_SOURCE_ID)
                    }
                })
                sources.updateSize(HostsSource.USER_SOURCE_ID)
                database.hostEntryDao().refreshStatsFromActiveGeneration()
            })
        }
    }
}
