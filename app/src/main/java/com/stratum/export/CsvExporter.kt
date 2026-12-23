package com.stratum.export

import android.content.Context
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.SessionEntity
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * CSV export for inspection session data.
 */
class CsvExporter {

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

    fun exportSession(
        context: Context,
        session: SessionEntity,
        corrections: List<CorrectionEntity>,
        chatMessages: List<com.stratum.chat.ChatMessage> = emptyList()
    ): File {
        val dir = File(context.getExternalFilesDir(null), "reports")
        dir.mkdirs()
        val fileName = "stratum_data_${session.id.take(8)}_${System.currentTimeMillis()}.csv"
        val file = File(dir, fileName)

        FileWriter(file).use { writer ->
            // Header
            writer.appendLine(
                "timestamp,type,session_id,worker_id,original_class,corrected_class," +
                "confidence,correction_type,bbox_original,bbox_corrected," +
                "latitude,longitude,image_uri"
            )

            // Session metadata row
            writer.appendLine(
                "${dateFormat.format(Date(session.startTime))}," +
                "SESSION," +
                "${session.id}," +
                "${session.workerId}," +
                ",," + // no class info
                ",," + // no bbox
                "${session.latitude ?: ""},${session.longitude ?: ""}," +
                "\"images:${session.imageCount} detections:${session.detectionCount} corrections:${session.correctionCount}\""
            )

            // Correction rows
            for (correction in corrections) {
                writer.appendLine(
                    "${dateFormat.format(Date(correction.timestamp))}," +
                    "CORRECTION," +
                    "${correction.sessionId}," +
                    "${correction.workerId}," +
                    "${escapeCsv(correction.originalClass)}," +
                    "${escapeCsv(correction.correctedClass ?: "")}," +
                    "${correction.originalConfidence}," +
                    "${correction.correctionType}," +
                    "${escapeCsv(correction.originalBboxJson)}," +
                    "${escapeCsv(correction.correctedBboxJson ?: "")}," +
                    "${correction.latitude ?: ""},${correction.longitude ?: ""}," +
                    "${escapeCsv(correction.imageUri)}"
                )
            }

            // Communications and safety broadcast rows
            for (msg in chatMessages.filter { it.senderId != "system" }) {
                val rowType = if (msg.isAlert) "SAFETY_BROADCAST" else "CHAT_LOG"
                writer.appendLine(
                    "${dateFormat.format(Date(msg.timestamp))}," +
                    "$rowType," +
                    "${session.id}," +
                    "${escapeCsv(msg.senderName)}," +
                    "${escapeCsv(msg.defectReference ?: "")}," +
                    "," + // no corrected class
                    "," + // no confidence
                    "${if (msg.isAlert) "CRITICAL" else "NOTE"}," +
                    "${escapeCsv(msg.text)}," +
                    "," +
                    "${session.latitude ?: ""},${session.longitude ?: ""}," +
                    ""
                )
            }
        }

        return file
    }

    private fun escapeCsv(value: String): String {
        return if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }
}
