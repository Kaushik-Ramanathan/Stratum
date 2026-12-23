package com.stratum.export

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.SessionEntity
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates PDF inspection reports using Android's PdfDocument API.
 */
class PdfExporter {
    companion object {
        // A4 page dimensions in points (1 point = 1/72 inch)
        const val PAGE_WIDTH = 595
        const val PAGE_HEIGHT = 842
        const val MARGIN = 40f
        const val LINE_HEIGHT = 18f
    }

    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private val titlePaint = Paint().apply {
        textSize = 24f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = 0xFF1A73E8.toInt()
    }

    private val headerPaint = Paint().apply {
        textSize = 16f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = 0xFF333333.toInt()
    }

    private val bodyPaint = Paint().apply {
        textSize = 12f
        color = 0xFF555555.toInt()
    }

    private val labelPaint = Paint().apply {
        textSize = 12f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        color = 0xFF333333.toInt()
    }

    private val fpPaint = Paint().apply {
        textSize = 12f
        color = 0xFFC62828.toInt()
    }

    private val fnPaint = Paint().apply {
        textSize = 12f
        color = 0xFF2E7D32.toInt()
    }

    private val linePaint = Paint().apply {
        color = 0xFFCCCCCC.toInt()
        strokeWidth = 1f
    }

    fun exportSession(
        context: Context,
        session: SessionEntity,
        corrections: List<CorrectionEntity>,
        chatMessages: List<com.stratum.chat.ChatMessage> = emptyList()
    ): File {
        val document = PdfDocument()
        var pageNumber = 1
        var pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
        var page = document.startPage(pageInfo)
        var canvas = page.canvas
        var y = MARGIN

        // --- Title ---
        canvas.drawText("Stratum Inspection Report", MARGIN, y + 24f, titlePaint)
        y += 40f

        // --- Subtitle ---
        canvas.drawText("Generated: ${dateFormat.format(Date())}", MARGIN, y, bodyPaint)
        y += LINE_HEIGHT

        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, linePaint)
        y += LINE_HEIGHT

        // --- Session Summary ---
        canvas.drawText("Session Summary", MARGIN, y, headerPaint)
        y += LINE_HEIGHT + 4f

        val sessionFields = listOf(
            "Session ID" to session.id.take(12) + "...",
            "Worker ID" to session.workerId,
            "Start Time" to dateFormat.format(Date(session.startTime)),
            "End Time" to (session.endTime?.let { dateFormat.format(Date(it)) } ?: "Active"),
            "Duration" to formatDuration(session.startTime, session.endTime),
            "Location" to formatLocation(session.latitude, session.longitude, session.locationName),
            "Images Captured" to session.imageCount.toString(),
            "Defects Detected" to session.detectionCount.toString(),
            "Corrections Made" to session.correctionCount.toString(),
            "Adapter Version" to "v${session.adapterVersion}"
        )

        for ((label, value) in sessionFields) {
            canvas.drawText("$label:", MARGIN + 8f, y, labelPaint)
            canvas.drawText(value, MARGIN + 160f, y, bodyPaint)
            y += LINE_HEIGHT
        }

        // Notes
        if (!session.notes.isNullOrBlank()) {
            y += 4f
            canvas.drawText("Notes:", MARGIN + 8f, y, labelPaint)
            y += LINE_HEIGHT
            canvas.drawText(session.notes, MARGIN + 16f, y, bodyPaint)
            y += LINE_HEIGHT
        }

        y += 8f
        canvas.drawLine(MARGIN, y, PAGE_WIDTH - MARGIN, y, linePaint)
        y += LINE_HEIGHT

        // --- Corrections Table ---
        canvas.drawText("Corrections (${corrections.size})", MARGIN, y, headerPaint)
        y += LINE_HEIGHT + 4f

        // Table header
        val colX = floatArrayOf(MARGIN + 8f, MARGIN + 60f, MARGIN + 140f, MARGIN + 270f, MARGIN + 370f)
        canvas.drawText("#", colX[0], y, labelPaint)
        canvas.drawText("Type", colX[1], y, labelPaint)
        canvas.drawText("Original Class", colX[2], y, labelPaint)
        canvas.drawText("Corrected Class", colX[3], y, labelPaint)
        canvas.drawText("Confidence", colX[4], y, labelPaint)
        y += LINE_HEIGHT

        canvas.drawLine(MARGIN, y - 4f, PAGE_WIDTH - MARGIN, y - 4f, linePaint)

        for ((index, correction) in corrections.withIndex()) {
            // Check if we need a new page
            if (y > PAGE_HEIGHT - MARGIN - LINE_HEIGHT) {
                document.finishPage(page)
                pageNumber++
                pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                page = document.startPage(pageInfo)
                canvas = page.canvas
                y = MARGIN
            }

            val paint = if (correction.correctionType == "FP") fpPaint else fnPaint
            canvas.drawText("${index + 1}", colX[0], y, bodyPaint)
            canvas.drawText(correction.correctionType, colX[1], y, paint)
            canvas.drawText(correction.originalClass, colX[2], y, bodyPaint)
            canvas.drawText(correction.correctedClass ?: "—", colX[3], y, bodyPaint)
            canvas.drawText("${(correction.originalConfidence * 100).toInt()}%", colX[4], y, bodyPaint)
            y += LINE_HEIGHT
        }

        // --- FieldMesh Communications & Defect Logs ---
        val relevantMessages = chatMessages.filter { it.senderId != "system" }
        if (relevantMessages.isNotEmpty()) {
            y += 12f
            if (y > PAGE_HEIGHT - MARGIN - 80f) {
                document.finishPage(page)
                pageNumber++
                pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                page = document.startPage(pageInfo)
                canvas = page.canvas
                y = MARGIN
            }

            canvas.drawLine(MARGIN, y - 4f, PAGE_WIDTH - MARGIN, y - 4f, linePaint)
            y += LINE_HEIGHT
            canvas.drawText("Stratum Comms & Defect Log Excerpts (${relevantMessages.size})", MARGIN, y, headerPaint)
            y += LINE_HEIGHT + 4f

            val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (msg in relevantMessages) {
                if (y > PAGE_HEIGHT - MARGIN - LINE_HEIGHT * 2) {
                    document.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                    page = document.startPage(pageInfo)
                    canvas = page.canvas
                    y = MARGIN
                }

                val prefix = if (msg.isAlert) "🚨 [PRIORITY SAFETY] " else "💬 "
                val timeStr = timeFormat.format(Date(msg.timestamp))
                val refStr = if (!msg.defectReference.isNullOrBlank()) " [Ref: ${msg.defectReference}]" else ""
                val lineText = "$timeStr | ${msg.senderName}: $prefix${msg.text}$refStr"
                
                val msgPaint = if (msg.isAlert) fpPaint else bodyPaint
                val truncatedText = if (lineText.length > 78) lineText.take(75) + "..." else lineText
                canvas.drawText(truncatedText, MARGIN + 8f, y, msgPaint)
                y += LINE_HEIGHT
            }
        }

        // --- Footer ---
        y = PAGE_HEIGHT - MARGIN
        canvas.drawLine(MARGIN, y - LINE_HEIGHT, PAGE_WIDTH - MARGIN, y - LINE_HEIGHT, linePaint)
        canvas.drawText(
            "Stratum v1.0.0 | Session: ${session.id.take(8)} | Page $pageNumber",
            MARGIN, y, bodyPaint
        )

        document.finishPage(page)

        // Save to file
        val dir = File(context.getExternalFilesDir(null), "reports")
        dir.mkdirs()
        val fileName = "stratum_report_${session.id.take(8)}_${System.currentTimeMillis()}.pdf"
        val file = File(dir, fileName)

        FileOutputStream(file).use { output ->
            document.writeTo(output)
        }
        document.close()

        return file
    }

    private fun formatDuration(start: Long, end: Long?): String {
        val durationMs = (end ?: System.currentTimeMillis()) - start
        val minutes = (durationMs / 60000).toInt()
        val hours = minutes / 60
        return if (hours > 0) "${hours}h ${minutes % 60}m" else "${minutes}m"
    }

    private fun formatLocation(lat: Double?, lng: Double?, name: String?): String {
        return when {
            name != null -> name
            lat != null && lng != null -> "%.5f, %.5f".format(lat, lng)
            else -> "Unknown"
        }
    }
}
