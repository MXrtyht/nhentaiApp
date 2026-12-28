package com.example.nhentai.data.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import coil3.SingletonImageLoader
import com.example.nhentai.data.preferences.StoragePreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Separate, disposable database in private cache storage. Never store a URI or filename. */
@Singleton
class ArchiveThumbnailCache @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val preferences: StoragePreferences,
) {
    private val file by lazy { File(context.cacheDir, "archive-thumbs-v1.db") }
    private var db: SQLiteDatabase? = null
    private val mutex = Mutex()
    @Volatile private var policy: ThumbnailPolicy? = null
    @Volatile var generation = 0L
        private set
    val enabled get() = policy?.enabled == true

    suspend fun initialize() {
        if (policy != null) return
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (policy == null) policy = try {
                    preferences.thumbnailPolicy()
                } catch (_: IOException) {
                    ThumbnailPolicy(enabled = false)
                }
            }
        }
    }

    suspend fun configure(value: ThumbnailPolicy) = withContext(Dispatchers.IO) {
        mutex.withLock {
            preferences.setThumbnailPolicy(value)
            policy = value
            generation++
            maintain()
        }
    }

    // All database access is serialized on IO. Content is replaceable. A failed write
    // or an evicted/corrupt database must never make reading the original page fail.
    private fun database(): SQLiteDatabase {
        db?.let {
            if (it.isOpen && file.exists()) return it
            it.close()
        }
        val create = !file.exists()
        val opened = SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        )
        try {
            opened.disableWriteAheadLogging()
            if (create) {
                opened.execSQL("PRAGMA auto_vacuum=FULL")
                // Some devices initialize a nonempty database before returning the connection.
                val full = opened.rawQuery("PRAGMA auto_vacuum", null).use { it.moveToFirst() && it.getInt(0) == 1 }
                if (!full) opened.execSQL("VACUUM")
            }
            opened.execSQL("PRAGMA synchronous=NORMAL")
            opened.execSQL("CREATE TABLE IF NOT EXISTS thumbs (id TEXT PRIMARY KEY, touched INTEGER, data BLOB)")
            opened.execSQL("CREATE INDEX IF NOT EXISTS by_age ON thumbs(touched)")
            db = opened
            return opened
        } catch (e: Exception) {
            opened.close()
            throw e
        }
    }

    private fun budget(): Long = (policy ?: ThumbnailPolicy(enabled = false)).effectiveBytes(
        preferences.cachedLimit(), preferences.cachedDownloadedBytes(),
        SingletonImageLoader.get(context).diskCache?.size ?: 0L, file.length(), context.cacheDir.usableSpace,
    )

    suspend fun size(): Long = withContext(Dispatchers.IO) { mutex.withLock { file.length() } }

    suspend fun clear() = withContext(Dispatchers.IO) { mutex.withLock { drop() } }

    private fun drop() {
        generation++
        db?.close()
        db = null
        if (file.exists()) SQLiteDatabase.deleteDatabase(file)
    }

    /** Called after downloads and limit changes, even when the reader isn't open. */
    suspend fun trim() = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext
        initialize()
        mutex.withLock { maintain() }
    }

    private fun maintain() {
        if (!file.exists()) return
        try {
            val cap = budget()
            if (file.length() > cap) evict(trimTarget(cap))
        } catch (_: SQLiteException) {
            drop()
        }
    }

    private fun evict(target: Long) {
        if (target < 32 * 1024) return drop()
        val database = database()
        // FULL auto-vacuum returns pages at transaction boundaries. Delete in batches
        // so a large settings change doesn't require a second copy of the database.
        while (file.length() > target) {
            val excess = file.length() - target
            val batch = (excess / (24 * 1024)).coerceIn(1, 512)
            val removed = database.delete(
                "thumbs", "rowid IN (SELECT rowid FROM thumbs ORDER BY touched LIMIT $batch)", null,
            )
            if (removed == 0) return drop()
        }
    }

    suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!enabled || !file.exists()) return@withLock null
            try {
                val database = database()
                val now = System.currentTimeMillis()
                var shouldTouch = false
                val bytes = database.rawQuery("SELECT data,touched FROM thumbs WHERE id=?", arrayOf(key)).use {
                    if (!it.moveToFirst()) return@withLock null
                    shouldTouch = now - it.getLong(1) > 60_000L
                    it.getBlob(0)
                }
                // Avoid starting a write transaction on every back-and-forth fling.
                if (shouldTouch) {
                    database.execSQL("UPDATE thumbs SET touched=? WHERE id=?", arrayOf<Any>(now, key))
                }
                bytes
            } catch (_: SQLiteException) {
                null
            }
        }
    }

    suspend fun put(key: String, bytes: ByteArray, ticket: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!enabled || ticket != generation || bytes.isEmpty() || bytes.size > 512 * 1024) return@withLock
            try {
                val cap = budget()
                if (cap < bytes.size + 32 * 1024L || context.cacheDir.usableSpace <= 128 * DiskCacheBudgetResolver.MIB) {
                    return@withLock
                }
                if (file.length() + bytes.size > cap) evict(minOf(trimTarget(cap), cap - bytes.size))
                database().execSQL(
                    "INSERT OR REPLACE INTO thumbs(id,touched,data) VALUES(?,?,?)",
                    arrayOf<Any>(key, System.currentTimeMillis(), bytes),
                )
                if (file.length() > cap) evict(trimTarget(cap))
            } catch (_: SQLiteException) {
                // A low-space failure is a missed cache write, never a failed thumbnail.
            }
        }
    }
}
