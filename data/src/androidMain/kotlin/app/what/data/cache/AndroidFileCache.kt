package app.what.data.cache

import android.content.Context
import app.what.schedule.core.cache.FileCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class AndroidFileCache(
    private val context: Context,
    private val subDir: String = "schedule_cache",
    private val defaultMaxAgeMillis: Long = 3L * 24 * 60 * 60 * 1000, // 3 days
    private val maxCacheSizeBytes: Long = 50L * 1024 * 1024 // 50 MB
) : FileCache {

    private val cacheDir: File by lazy {
        File(context.cacheDir, subDir).apply {
            if (!exists()) mkdirs()
        }
    }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val safeKey = sanitizeKey(key)
        val file = File(cacheDir, safeKey)
        if (!file.exists()) return@withContext null

        if (isExpired(file, safeKey)) {
            deleteWithSidecar(file, safeKey)
            return@withContext null
        }

        try {
            file.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    fun getFile(key: String): File? {
        val safeKey = sanitizeKey(key)
        val file = File(cacheDir, safeKey)
        if (!file.exists()) return null
        if (isExpired(file, safeKey)) {
            deleteWithSidecar(file, safeKey)
            return null
        }
        return file
    }

    override suspend fun put(key: String, bytes: ByteArray, ttlMillis: Long?) = withContext(Dispatchers.IO) {
        cleanup(defaultMaxAgeMillis)
        val safeKey = sanitizeKey(key)
        val file = File(cacheDir, safeKey)
        val ttlFile = ttlSidecarFile(safeKey)
        try {
            FileOutputStream(file).use { it.write(bytes) }
            if (ttlMillis != null && ttlMillis > 0L) {
                ttlFile.writeText((System.currentTimeMillis() + ttlMillis).toString())
            } else if (ttlFile.exists()) {
                ttlFile.delete()
            }
        } catch (_: Exception) {}
    }

    override suspend fun exists(key: String): Boolean = withContext(Dispatchers.IO) {
        val safeKey = sanitizeKey(key)
        val file = File(cacheDir, safeKey)
        if (!file.exists()) return@withContext false
        if (isExpired(file, safeKey)) {
            deleteWithSidecar(file, safeKey)
            false
        } else {
            true
        }
    }

    override suspend fun delete(key: String): Boolean = withContext(Dispatchers.IO) {
        val safeKey = sanitizeKey(key)
        val file = File(cacheDir, safeKey)
        deleteWithSidecar(file, safeKey)
    }

    fun clear() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    override suspend fun cleanup(maxAgeMillis: Long) = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val files = cacheDir.listFiles() ?: return@withContext

            var currentSize = 0L
            val validFiles = mutableListOf<File>()

            for (file in files) {
                if (file.name.endsWith(TTL_SUFFIX)) continue
                val expired = readExpiresAt(file.name)?.let { now > it }
                    ?: (now - file.lastModified() > maxAgeMillis)
                if (expired) {
                    deleteWithSidecar(file, file.name)
                } else {
                    currentSize += file.length()
                    validFiles.add(file)
                }
            }

            if (currentSize > maxCacheSizeBytes) {
                validFiles.sortBy { it.lastModified() }
                for (file in validFiles) {
                    if (currentSize <= maxCacheSizeBytes) break
                    currentSize -= file.length()
                    deleteWithSidecar(file, file.name)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun ttlSidecarFile(safeKey: String): File = File(cacheDir, "$safeKey$TTL_SUFFIX")

    private fun readExpiresAt(safeKey: String): Long? {
        val ttlFile = ttlSidecarFile(safeKey)
        if (!ttlFile.exists()) return null
        return runCatching { ttlFile.readText().trim().toLong() }.getOrNull()
    }

    private fun isExpired(file: File, safeKey: String): Boolean {
        val now = System.currentTimeMillis()
        val expiresAt = readExpiresAt(safeKey)
        return if (expiresAt != null) now > expiresAt else (now - file.lastModified() > defaultMaxAgeMillis)
    }

    private fun deleteWithSidecar(file: File, safeKey: String): Boolean {
        val ttlFile = ttlSidecarFile(safeKey)
        if (ttlFile.exists()) ttlFile.delete()
        return if (file.exists()) file.delete() else false
    }

    private fun sanitizeKey(key: String): String =
        key.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private companion object {
        const val TTL_SUFFIX = ".ttl"
    }
}
