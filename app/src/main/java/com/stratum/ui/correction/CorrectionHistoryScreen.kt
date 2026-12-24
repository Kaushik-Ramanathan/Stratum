package com.stratum.ui.correction

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    Column(Modifier.fillMaxSize()) {
        WorkspaceHeader("Corrections") {
            TextButton(onClick = onAdapt) {
                Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                Text(" Adapter")
            }
        }
        if (corrections.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())
            .padding(horizontal = Gutter, vertical = Gap), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (key, label) ->
                Choice(if (key == "PENDING" && unusedCount > 0) "$label · $unusedCount" else label,
                    selectedFilter == key, Modifier.widthIn(min = 58.dp)) { selectedFilter = key }
            }
        }
        when {
            loaded == null -> Loading("Loading corrections…")
            corrections.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BlankSlate(Icons.Outlined.EditNote, "No corrections yet", "Edits to inspection results appear here.")
            }
            filteredCorrections.isEmpty() -> EmptyState("No matches", "Choose another filter.")
            else -> LazyColumn(contentPadding = PaddingValues(horizontal = Gutter, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filteredCorrections, key = { it.id }) { correction ->
                    val open = openId == correction.id
                    Column(Modifier.fillMaxWidth().darkRow(open)) {
                        Row(Modifier.fillMaxWidth().clickable { openId = if (open) null else correction.id }
                            .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            RowSymbol(Icons.Outlined.EditNote)
                            Column(Modifier.weight(1f).padding(horizontal = Gap)) {
                                Text(correction.correctedClass ?: correction.originalClass,
                                    style = MaterialTheme.typography.titleMedium)
                                Detail(dateFormat.format(Date(correction.timestamp)))
                            }
                            if (!correction.usedInTraining) Detail("Pending", color = Caution)
                            ExpandArrow(open)
                        }
                        Reveal(open) {
                            Row(Modifier.padding(start = 16.dp, end = 4.dp, bottom = 14.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
    }
    deleting?.let { record ->
        ConfirmAction("Delete correction?", "Remove this record from the local log permanently.", "Delete",
            { deleting = null }) {
            deleting = null
            scope.launch { db.correctionDao().deleteCorrectionById(record.id) }
        }
    }
}
