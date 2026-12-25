package com.stratum.ui.training

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.stratum.StratumApp
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CheckpointEntity
import com.stratum.ml.ModelManager
import com.stratum.ui.theme.*
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
fun TrainingScreen(onBack: () -> Unit) {
    val app = StratumApp.instance
    val db = remember { StratumDatabase.getInstance(app, app.deviceId) }
    val modelManager = ModelManager.getInstance()
    val syncManager = remember { com.stratum.sync.SyncManager.getInstance(app) }
    val connectivityState by syncManager.connectivityState.collectAsState()
    val isGatewayConnected = connectivityState == com.stratum.transport.ConnectivityState.CONNECTED
    val scope = rememberCoroutineScope()

    var isTraining by remember { mutableStateOf(false) }
    var trainingProgressText by remember { mutableStateOf("Train adapter") }
    var unusedCount by remember { mutableIntStateOf(0) }
    var totalCorrectionsCount by remember { mutableIntStateOf(0) }
    var adapterVersion by remember { mutableIntStateOf(modelManager.adapterVersion) }
    var checkpoints by remember { mutableStateOf<List<CheckpointEntity>>(emptyList()) }
    var restoringId by remember { mutableStateOf<String?>(null) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(adapterVersion) {
        unusedCount = db.correctionDao().getUnusedCorrectionCount()
        totalCorrectionsCount = db.correctionDao().getCorrectionCount()
        checkpoints = db.checkpointDao().getAllCheckpoints()
        adapterVersion = modelManager.adapterVersion
        loaded = true
    }

    fun train() {
        if (isTraining) return
        isTraining = true
        bannerMessage = null
        scope.launch {
            val unused = db.correctionDao().getUnusedCorrections()
            val trainingSet = if (unused.isNotEmpty()) unused else db.correctionDao().getAllCorrectionsOnce()
            if (trainingSet.isEmpty()) {
                bannerMessage = "No field corrections logged yet. Capture & correct frames in Inspect first."
                isTraining = false
                return@launch
            }
            trainingProgressText = "Training on ${countLabel(trainingSet.size, "sample")}…"
            modelManager.triggerRetraining(
                corrections = trainingSet,
                onProgress = { metrics ->
                    trainingProgressText = "Epoch ${metrics.epoch} · ${(metrics.accuracy * 100).toInt()}% training accuracy"
                },
                onComplete = { newAdapter, accuracy ->
                    scope.launch {
                        if (unused.isNotEmpty()) {
                            db.correctionDao().markCorrectionsAsUsed()
                        }
                        unusedCount = db.correctionDao().getUnusedCorrectionCount()
                        totalCorrectionsCount = db.correctionDao().getCorrectionCount()
                        val newVersion = modelManager.adapterVersion
                        adapterVersion = newVersion

                        val cp = CheckpointEntity(
                            id = UUID.randomUUID().toString(),
                            version = newVersion,
                            timestamp = modelManager.lastAdapterTimestamp,
                            sourceDeviceId = app.deviceId,
                            correctionCount = trainingSet.size,
                            accuracyEstimate = accuracy,
                            adapterWeights = newAdapter.serialize(),
                            isActive = true,
                            parentCheckpointId = "V${(newVersion - 1).coerceAtLeast(0)}"
                        )
                        db.checkpointDao().deactivateAllCheckpoints()
                        db.checkpointDao().insert(cp)
                        checkpoints = db.checkpointDao().getAllCheckpoints()
                        if (syncManager.isGatewayConnected()) {
                            syncManager.syncCheckpointsNow()
                        }

                        bannerMessage = "Saved checkpoint V$newVersion (${countLabel(trainingSet.size, "sample")}, ${(accuracy * 100).toInt()}% training accuracy)"
                        trainingProgressText = "Train adapter"
                        isTraining = false
                    }
                },
                onError = { err ->
                    bannerMessage = "Training failed: ${err.message ?: "unknown error"}"
                    trainingProgressText = "Train adapter"
                    isTraining = false
                }
            )
        }
    }

    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        WorkspaceHeader("Model adapter", onBack, "Experimental · v$adapterVersion") {
            Icon(if (isGatewayConnected) Icons.Outlined.Wifi else Icons.Outlined.WifiOff,
                if (isGatewayConnected) "Gateway connected" else "Offline", Modifier.padding(end = Gap))
        }
        if (!loaded) {
            Loading("Reading checkpoints…")
        } else LazyColumn(state = list, flingBehavior = smoothFling()) {
            item {
                Column(Modifier.padding(horizontal = Gutter).fillMaxWidth().inspectionPanel().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(Gap)) {
                    Text("$unusedCount pending", style = MaterialTheme.typography.headlineMedium)
                    LinearProgressIndicator({ (unusedCount / 20f).coerceAtMost(1f) }, Modifier.fillMaxWidth(), trackColor = Line)
                    Detail(when {
                        totalCorrectionsCount == 0 -> "Save a correction to begin."
                        unusedCount == 0 -> "Retraining uses all $totalCorrectionsCount saved corrections."
                        else -> "Batch target · 20 corrections"
                    })
                    Primary(trainingProgressText, Modifier.fillMaxWidth(), enabled = totalCorrectionsCount > 0 &&
                        restoringId == null, busy = isTraining, onClick = ::train)
                }
                bannerMessage?.let { Notice(it, if ("failed" in it) Tone.Urgent else Tone.Info) { bannerMessage = null } }
                Detail("Training only updates the adapter. The camera model stays unchanged.",
                    Modifier.padding(horizontal = Gutter, vertical = 16.dp))
                if (checkpoints.isNotEmpty()) SectionTitle("Checkpoints")
            }
            items(checkpoints, key = { it.id }) { cp ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 6.dp).scrollEntry(list, cp.id).darkRow().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = Gap)) {
                        Text("Version ${cp.version}", style = MaterialTheme.typography.titleMedium)
                        Detail("${countLabel(cp.correctionCount, "sample")}")
                        cp.accuracyEstimate?.let { Detail("Estimated accuracy · %.1f%%".format(it * 100)) }
                    }
                    if (cp.isActive) Status("Active", Tone.Good)
                    else Secondary(if (restoringId == cp.id) "Verifying…" else "Roll back",
                        enabled = !isTraining && restoringId == null) {
                        restoringId = cp.id
                        scope.launch {
                            try {
                                val ok = modelManager.activateSavedCheckpoint(app, cp.id)
                                if (ok) {
                                    adapterVersion = modelManager.adapterVersion
                                    checkpoints = db.checkpointDao().getAllCheckpoints()
                                    bannerMessage = "Rolled back to verified checkpoint V${cp.version}"
                                } else {
                                    bannerMessage = "Rollback rejected: checkpoint V${cp.version} failed integrity verification"
                                }
                            } finally {
                                restoringId = null
                            }
                        }
                    }
                }
            }
        }
    }
}
