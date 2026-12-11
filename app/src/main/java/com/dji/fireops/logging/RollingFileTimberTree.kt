package com.dji.fireops.logging

import android.util.Log
import com.dji.fireops.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FileWriter
import java.io.PrintWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class LogEntry(
    val timestamp: String,
    val level: String,
    val tag: String,
    val message: String
)

/**
 * Flight blackbox logger writing daily rolling files asynchronously, gzipping previous days,
 * and skipping verbose/debug Logcat output in non-debug builds.
 */
class RollingFileTimberTree(
    private val logsDir: File
) : Timber.Tree() {

    private val writerExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "flight-blackbox-logger").apply { isDaemon = true }
    }

    private val _recentLogs = MutableStateFlow<List<LogEntry>>(emptyList())
    val recentLogs: StateFlow<List<LogEntry>> = _recentLogs.asStateFlow()

    private val buffer = ArrayDeque<LogEntry>(MAX_IN_MEMORY_LOGS)
    private val lock = Any()

    @Volatile
    private var lastCompressedDay: String? = null

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        val cleanTag = (tag ?: "FireOps").take(28)
        val fullMessage = buildString {
            append(message)
            if (t != null) {
                append('\n')
                append(Log.getStackTraceString(t))
            }
        }

        if (BuildConfig.DEBUG || priority >= Log.INFO) {
            logToLogcat(priority, cleanTag, fullMessage)
        }

        val levelLabel = when (priority) {
            Log.VERBOSE -> "V"
            Log.DEBUG -> "D"
            Log.INFO -> "I"
            Log.WARN -> "W"
            Log.ERROR -> "E"
            Log.ASSERT -> "A"
            else -> "?"
        }
        val now = Date()
        val timeFmt = requireNotNull(TIME_FORMAT.get()).format(now)
        val fileDate = requireNotNull(DATE_FORMAT.get()).format(now)
        val entry = LogEntry(
            timestamp = timeFmt,
            level = levelLabel,
            tag = cleanTag,
            message = fullMessage
        )

        synchronized(lock) {
            if (buffer.size >= MAX_IN_MEMORY_LOGS) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _recentLogs.value = buffer.toList()
        }

        writerExecutor.execute {
            runCatching {
                if (!logsDir.exists()) logsDir.mkdirs()
                if (lastCompressedDay != fileDate) {
                    compressPreviousDaysLocked(currentFileName = "flight-$fileDate.log")
                    lastCompressedDay = fileDate
                }
                val file = File(logsDir, "flight-$fileDate.log")
                PrintWriter(FileWriter(file, true)).use { pw ->
                    pw.println("$timeFmt | $levelLabel | $cleanTag | $fullMessage")
                }
            }
        }
    }

    private fun logToLogcat(priority: Int, tag: String, message: String) {
        if (message.length <= MAX_LOGCAT_CHUNK) {
            Log.println(priority, tag, message)
            return
        }
        var i = 0
        while (i < message.length) {
            val end = minOf(i + MAX_LOGCAT_CHUNK, message.length)
            Log.println(priority, tag, message.substring(i, end))
            i = end
        }
    }

    private fun compressPreviousDaysLocked(currentFileName: String) {
        val oldLogs = logsDir.listFiles()?.filter {
            it.isFile && it.name.startsWith("flight-") && it.name.endsWith(".log") && it.name != currentFileName
        }.orEmpty()
        oldLogs.forEach { src ->
            val gzFile = File(src.parentFile, "${src.name}.gz")
            runCatching {
                GZIPOutputStream(BufferedOutputStream(FileOutputStream(gzFile))).use { gzos ->
                    BufferedInputStream(FileInputStream(src)).use { bis ->
                        bis.copyTo(gzos)
                    }
                }
                src.delete()
            }
        }
    }

    suspend fun exportLogsZip(exportsDir: File): File = withContext(Dispatchers.IO) {
        if (!exportsDir.exists()) exportsDir.mkdirs()
        val stamp = requireNotNull(STAMP_FORMAT.get()).format(Date())
        val zipFile = File(exportsDir, "fireops-logs-$stamp.zip")
        val logFiles = logsDir.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".log") || it.name.endsWith(".log.gz"))
        }.orEmpty()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            if (logFiles.isEmpty()) {
                zos.putNextEntry(ZipEntry("empty-logs.txt"))
                zos.write("No flight logs recorded yet.\n".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            } else {
                logFiles.forEach { file ->
                    zos.putNextEntry(ZipEntry(file.name))
                    BufferedInputStream(FileInputStream(file)).use { bis ->
                        bis.copyTo(zos)
                    }
                    zos.closeEntry()
                }
            }
        }
        zipFile
    }

    companion object {
        private const val MAX_IN_MEMORY_LOGS = 250
        private const val MAX_LOGCAT_CHUNK = 3800

        private val TIME_FORMAT = ThreadLocal.withInitial {
            SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        }
        private val DATE_FORMAT = ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
        }
        private val STAMP_FORMAT = ThreadLocal.withInitial {
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        }
    }
}
