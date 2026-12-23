package com.stratum.export

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.SessionEntity
import com.stratum.transport.LocalNetworkTransport
import com.stratum.transport.UploadedAttachmentInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Export coordinator for PDF and CSV reports with Android Share Sheet
 * and local Wi-Fi gateway upload support.
 */
class ExportManager(private val context: Context) {
    companion object {
        const val TAG = "ExportManager"
    }

    private val pdfExporter = PdfExporter()
    private val csvExporter = CsvExporter()

    suspend fun exportPdf(
        session: SessionEntity,
        corrections: List<CorrectionEntity>,
        chatMessages: List<com.stratum.chat.ChatMessage> = emptyList()
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val file = pdfExporter.exportSession(context, session, corrections, chatMessages)
            Log.i(TAG, "PDF exported: ${file.absolutePath} (${file.length()} bytes)")
            Result.success(file)
        } catch (e: Exception) {
            Log.e(TAG, "PDF export failed", e)
            Result.failure(e)
        }
    }

    suspend fun exportCsv(
        session: SessionEntity,
        corrections: List<CorrectionEntity>,
        chatMessages: List<com.stratum.chat.ChatMessage> = emptyList()
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val file = csvExporter.exportSession(context, session, corrections, chatMessages)
            Log.i(TAG, "CSV exported: ${file.absolutePath} (${file.length()} bytes)")
            Result.success(file)
        } catch (e: Exception) {
            Log.e(TAG, "CSV export failed", e)
            Result.failure(e)
        }
    }

    /**
     * Upload an exported PDF or CSV inspection report directly to the laptop-hosted
     * local Wi-Fi gateway without needing Bluetooth or internet access.
     */
    suspend fun uploadReportToGateway(
        file: File,
        transport: LocalNetworkTransport,
        recipientId: String = "SUPERVISOR_CONSOLE"
    ): Result<UploadedAttachmentInfo> = withContext(Dispatchers.IO) {
        try {
            if (!transport.isConfigured()) {
                return@withContext Result.failure(IllegalStateException("Gateway IP is not configured"))
            }
            val mime = when {
                file.name.endsWith(".pdf", ignoreCase = true) -> "application/pdf"
                file.name.endsWith(".csv", ignoreCase = true) -> "text/csv"
                else -> "application/octet-stream"
            }
            val uploaded = transport.uploadAttachment(
                file = file,
                recipientId = recipientId,
                contentType = mime
            )
            if (uploaded != null) {
                Log.i(TAG, "Report uploaded to local Wi-Fi gateway: ${uploaded.attachmentId}")
                Result.success(uploaded)
            } else {
                Result.failure(IllegalStateException("Gateway unreachable or rejected report upload"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gateway report upload failed", e)
            Result.failure(e)
        }
    }

    /**
     * Open Android share sheet for an exported file.
     */
    fun shareFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )

            val intent = Intent(Intent.ACTION_SEND).apply {
                type = when {
                    file.name.endsWith(".pdf") -> "application/pdf"
                    file.name.endsWith(".csv") -> "text/csv"
                    else -> "application/octet-stream"
                }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

            context.startActivity(Intent.createChooser(intent, "Share Report").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to share file", e)
        }
    }
}
