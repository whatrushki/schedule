package app.what.schedule.feedback

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.what.domain.services.AttachedFile
import app.what.domain.services.FeedbackSharer
import app.what.foundation.network.monitor.NetworkMonitor
import app.what.foundation.services.AppLogger.Companion.Auditor
import app.what.foundation.utils.CurrentActivityHolder
import app.what.schedule.BuildConfig
import app.what.schedule.utils.AppUserIdProvider
import io.ktor.client.HttpClient
import io.ktor.client.plugins.retry
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class AndroidFeedbackSharer(
    private val context: Context,
    private val httpClient: HttpClient,
    private val endpointUrl: String = "https://what-assistant.whatrushki-tech.workers.dev/api/feedback"
) : FeedbackSharer {

    override fun pickFiles(onFilesPicked: (List<AttachedFile>) -> Unit) {
        val activity = CurrentActivityHolder.currentActivity as? ComponentActivity
        if (activity == null) {
            Auditor.err("FeedbackSharer", "Current activity is not ComponentActivity, cannot launch picker", null)
            return
        }

        val key = "feedback_picker_${System.currentTimeMillis()}"
        var launcher: androidx.activity.result.ActivityResultLauncher<String>? = null
        launcher = activity.activityResultRegistry.register(
            key,
            ActivityResultContracts.GetMultipleContents()
        ) { uris: List<Uri> ->
            launcher?.unregister()
            if (uris.isEmpty()) return@register

            CoroutineScope(Dispatchers.IO).launch {
                val result = mutableListOf<AttachedFile>()
                val attachmentsDir = File(context.cacheDir, "feedback_attachments").apply { mkdirs() }

                for (uri in uris) {
                    try {
                        var name = "attachment_${System.currentTimeMillis()}"
                        var size = 0L

                        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (cursor.moveToFirst()) {
                                if (nameIndex != -1) name = cursor.getString(nameIndex) ?: name
                                if (sizeIndex != -1) size = cursor.getLong(sizeIndex)
                            }
                        }

                        val ext = name.substringAfterLast('.', "")
                        val tempFile = File.createTempFile("att_", if (ext.isNotBlank()) ".$ext" else "", attachmentsDir)
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            tempFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }

                        if (size == 0L) {
                            size = tempFile.length()
                        }

                        result.add(
                            AttachedFile(
                                name = name,
                                path = tempFile.absolutePath,
                                sizeBytes = size,
                                mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
                            )
                        )
                    } catch (e: Exception) {
                        Auditor.err("FeedbackSharer", "Failed to process attached file: ${e.message}", e)
                    }
                }

                withContext(Dispatchers.Main) {
                    onFilesPicked(result)
                }
            }
        }

        launcher.launch("*/*")
    }

    override suspend fun sendFeedback(
        isBug: Boolean,
        title: String,
        description: String,
        attachedFiles: List<AttachedFile>,
        userId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val resolvedUserId = userId.ifBlank {
                AppUserIdProvider.getOrCreateUserId(context)
            }
            val deviceInfo = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})"
            val appVersion = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

            val combinedLogsBytes = if (isBug) {
                try {
                    val auditLogs = Auditor.exportLogs().takeIf { it.isNotBlank() } ?: "Нет записей аудита"
                    val netLogs = NetworkMonitor.exportRequests().takeIf { it.isNotBlank() } ?: "Нет сетевых логов"

                    buildString {
                        appendLine("========================================")
                        appendLine("SCHEDULE DIAGNOSTIC LOGS")
                        appendLine("========================================")
                        appendLine("Версия: $appVersion")
                        appendLine("Устройство: $deviceInfo")
                        appendLine()
                        appendLine("========================================")
                        appendLine("ЖУРНАЛ АУДИТА (AUDIT LOGS)")
                        appendLine("========================================")
                        appendLine(auditLogs)
                        appendLine()
                        appendLine("========================================")
                        appendLine("СЕТЕВЫЕ ЗАПРОСЫ (NETWORK MONITOR)")
                        appendLine("========================================")
                        appendLine(netLogs)
                    }.encodeToByteArray()
                } catch (e: Exception) {
                    Auditor.err("FeedbackSharer", "Failed to collect diagnostic logs: ${e.message}", e)
                    null
                }
            } else null

            val resolvedFiles = attachedFiles.mapIndexedNotNull { index, att ->
                val fileBytes = att.bytes ?: if (att.path.isNotBlank()) {
                    val f = File(att.path)
                    if (f.exists()) f.readBytes() else null
                } else null
                fileBytes?.let { bytes -> Triple("file_${index + 1}", att, bytes) }
            }

            val boundary = "----WhatScheduleBoundary${UUID.randomUUID().toString().replace("-", "")}"
            val multipartBody = buildMultipartBody(
                boundary = boundary,
                fields = mapOf(
                    "type" to if (isBug) "bug" else "feature",
                    "title" to title,
                    "description" to description,
                    "device_info" to deviceInfo,
                    "app_version" to appVersion,
                    "user_id" to resolvedUserId
                ),
                files = buildList {
                    if (combinedLogsBytes != null) {
                        add(
                            MultipartFile(
                                fieldName = "diagnostic_logs",
                                fileName = "schedule_diagnostic_logs.txt",
                                mimeType = "text/plain; charset=utf-8",
                                bytes = combinedLogsBytes
                            )
                        )
                    }
                    for ((fieldName, att, fileBytes) in resolvedFiles) {
                        add(
                            MultipartFile(
                                fieldName = fieldName,
                                fileName = att.name,
                                mimeType = att.mimeType ?: "application/octet-stream",
                                bytes = fileBytes
                            )
                        )
                    }
                }
            )

            val response = httpClient.post(endpointUrl) {
                header(HttpHeaders.Connection, "close")
                retry {
                    maxRetries = 0
                }
                setBody(
                    ByteArrayContent(
                        bytes = multipartBody,
                        contentType = ContentType.MultiPart.FormData.withParameter("boundary", boundary)
                    )
                )
            }

            if (response.status.value !in 200..299) {
                val body = runCatching { response.bodyAsText() }.getOrDefault("")
                val serverError = runCatching {
                    Json.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content
                }.getOrNull()
                val reason = serverError?.takeIf { it.isNotBlank() } ?: body.takeIf { it.isNotBlank() } ?: "код ${response.status.value}"
                error("Сервер обратной связи вернул ошибку (${response.status.value}): $reason")
            }
        }
    }

    private data class MultipartFile(
        val fieldName: String,
        val fileName: String,
        val mimeType: String,
        val bytes: ByteArray
    )

    private fun buildMultipartBody(
        boundary: String,
        fields: Map<String, String>,
        files: List<MultipartFile>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        for ((name, value) in fields) {
            out.writeMultipartPart(
                boundary = boundary,
                headers = listOf("Content-Disposition: form-data; name=\"${sanitizeHeaderParam(name)}\""),
                content = value.encodeToByteArray()
            )
        }
        for (file in files) {
            out.writeMultipartPart(
                boundary = boundary,
                headers = listOf(
                    "Content-Disposition: form-data; name=\"${sanitizeHeaderParam(file.fieldName)}\"; filename=\"${sanitizeHeaderParam(file.fileName)}\"",
                    "Content-Type: ${file.mimeType.replace("\r", "").replace("\n", "")}"
                ),
                content = file.bytes
            )
        }
        out.write("--$boundary--\r\n".encodeToByteArray())
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeMultipartPart(
        boundary: String,
        headers: List<String>,
        content: ByteArray
    ) {
        write("--$boundary\r\n".encodeToByteArray())
        for (header in headers) {
            write("$header\r\n".encodeToByteArray())
        }
        write("\r\n".encodeToByteArray())
        write(content)
        write("\r\n".encodeToByteArray())
    }

    private fun sanitizeHeaderParam(value: String): String =
        value.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "")
            .replace("\n", "")
}
