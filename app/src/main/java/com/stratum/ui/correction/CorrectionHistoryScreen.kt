package com.stratum.ui.correction

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import com.stratum.navigation.Routes
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CorrectionEntity
import com.stratum.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun CorrectionHistoryScreen(onAdapt: () -> Unit) {
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val loaded by remember { db.correctionDao().getAllCorrections() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val dateFormat = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.US) }
    val corrections = loaded.orEmpty()
    var deleting by remember { mutableStateOf<CorrectionEntity?>(null) }
    var selectedFilter by rememberSaveable { mutableStateOf("ALL") }
    val unusedCount = corrections.count { !it.usedInTraining }

    val filteredCorrections = when (selectedFilter) {
        "PENDING" -> corrections.filter { !it.usedInTraining }
        "FP" -> corrections.filter { it.correctionType == "FP" }
        "FN" -> corrections.filter { it.correctionType == "FN" || it.correctionType == "ADJUST" }
        else -> corrections
    }

    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val filters = listOf("ALL" to "All", "PENDING" to "Pending", "FP" to "False alarms", "FN" to "Missed / adjusted")
    val list = rememberLazyListState()
    OnTabReselected(Routes.CORRECTION_HISTORY) { list.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), state = list, flingBehavior = smoothFling(),
        contentPadding = PaddingValues(horizontal = Gutter, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item("heading") {
            PageHeading("Corrections", "Human Feedback") {
                RoundTool(Icons.Outlined.Settings, "Model adapter", onAdapt)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (corrections.isNotEmpty()) item("filters") {
            Row(Modifier.horizontalScroll(rememberScrollState(), flingBehavior = smoothFling()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                filters.forEach { (key, label) ->
                    Choice(if (key == "PENDING" && unusedCount > 0) "$label · $unusedCount" else label,
                        selectedFilter == key, Modifier.widthIn(min = 58.dp)) {
                        selectedFilter = key
                        openId = null
                        scope.launch { list.animateScrollToItem(0) }
                    }
                }
            }
        }
        when {
            loaded == null -> item { Loading("Loading corrections…") }
            corrections.isEmpty() -> item {
                BlankSlate(Icons.Outlined.EditNote, "No corrections yet", "Edits to inspection results appear here.")
            }
            filteredCorrections.isEmpty() -> item { EmptyState("No matches", "Choose another filter.") }
            else -> items(filteredCorrections, key = { it.id }) { correction ->
                val open = openId == correction.id
                Column(Modifier.fillMaxWidth().scrollEntry(list, correction.id).darkRow(open)) {
                    Column(Modifier.fillMaxWidth().clickable {
                        openId = if (open) null else correction.id
                    }
                        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Detail("Log #${correction.id.take(6)}  ·  ")
                            Detail(if (correction.usedInTraining) "Trained" else "Logged", color = Signal)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            val original = correction.originalClass.removePrefix("REQUIRES_INSPECTION (").removeSuffix(")")
                            val corrected = correction.correctedClass
                            Text(original, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium)
                            if (corrected != null && original != corrected) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowForward, "changed to",
                                    Modifier.size(18.dp), tint = Action)
                                Text(corrected, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        Detail("Corrected by " + if (correction.workerId == app.workerId) "you" else correction.workerId)
                    }
                    Reveal(open, onRevealed = { list.revealActions(correction.id) }) {
                        Row(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Detail(dateFormat.format(Date(correction.timestamp)))
                                Text(when (correction.correctionType) {
                                    "FP" -> "False positive"
                                    "FN" -> "Missed defect"
                                    "RECLASSIFY" -> "Reclassified"
                                    else -> "Bounds adjusted"
                                }, style = MaterialTheme.typography.titleSmall)
                                Detail("Session ${correction.sessionId.take(8)}")
                                if (correction.latitude != null && correction.longitude != null)
                                    Detail("GPS %.4f, %.4f".format(Locale.US, correction.latitude, correction.longitude))
                                if (correction.usedInTraining) Detail("Used for training", color = Success)
                            }
                            ToolIcon(Icons.Outlined.DeleteOutline, "Delete correction", { deleting = correction }, Danger)
                        }
                    }
                }
            }
        }
    }
    deleting?.let { record ->
        ConfirmAction("Delete correction?", "Remove this record from the local log permanently.", "Delete",
            { deleting = null }) {
            deleting = null
            scope.launch { db.correctionDao().deleteCorrectionById(record.id) }
        }
    }
}
