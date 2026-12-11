package com.dji.fireops.application

import android.content.Context
import com.dji.fireops.domain.port.StoragePort
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages app-private storage directories without requesting MANAGE_EXTERNAL_STORAGE.
 */
@Singleton
class AppStorageManager @Inject constructor(
    @ApplicationContext private val context: Context
) : StoragePort {
    private fun baseDir(): File = context.getExternalFilesDir(null) ?: context.filesDir

    private fun ensureDir(name: String): File = File(baseDir(), name).apply {
        if (!exists()) mkdirs()
    }

    fun kmzDir(): File = ensureDir("kmz")
    fun kmlDir(): File = ensureDir("kml")
    fun screenshotsDir(): File = ensureDir("screenshots")
    override fun audioDir(): File = ensureDir("audio")
    fun logsDir(): File = ensureDir("logs")
    fun exportsDir(): File = ensureDir("exports")
    fun tempCacheDir(): File = File(context.cacheDir, "fireops_tmp").apply {
        if (!exists()) mkdirs()
    }

    override fun cleanupExpiredFiles(
        maxLogAgeDays: Long,
        maxArtifactAgeDays: Long
    ) {
        val now = System.currentTimeMillis()
        purgeOlderThan(logsDir(), now - TimeUnit.DAYS.toMillis(maxLogAgeDays))
        val artifactCutoff = now - TimeUnit.DAYS.toMillis(maxArtifactAgeDays)
        purgeOlderThan(kmzDir(), artifactCutoff)
        purgeOlderThan(kmlDir(), artifactCutoff)
        purgeOlderThan(screenshotsDir(), artifactCutoff)
        purgeOlderThan(exportsDir(), artifactCutoff)
        purgeOlderThan(tempCacheDir(), now - TimeUnit.DAYS.toMillis(1))
    }

    fun totalUsedBytes(): Long {
        return listOf(kmzDir(), kmlDir(), screenshotsDir(), audioDir(), logsDir(), exportsDir())
            .sumOf { dir -> dir.listFiles()?.sumOf { it.length() } ?: 0L }
    }

    private fun purgeOlderThan(dir: File, cutoffMs: Long) {
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() in 1 until cutoffMs) {
                runCatching { file.delete() }
            }
        }
    }
}
