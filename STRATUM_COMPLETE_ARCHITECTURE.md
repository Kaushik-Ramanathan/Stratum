# Stratum — Complete Project & Architecture Reference

> **Repository Root:** `C:\Stratum`  
> **Application ID:** `com.stratum` (`versionCode = 2`, `versionName = "1.0.0"`, Android API 26–34, Kotlin `1.9.22`, Jetpack Compose)  
> **Gateway Backend:** FastAPI `3.1.0` + SQLite Local Wi-Fi Gateway & Offline Supervisor Web Console  
> **On-Device ML:** Quantized MobileNetV3-Large v2 (5-class TFLite / LiteRT primary classifier) + Experimental Pure-Kotlin 4-Class On-Device Model Adapter (`ModelAdapter`, separate from primary inference)

---

## Table of Contents

1. [What Stratum Does](#1-what-stratum-does)
2. [End-to-End System Architecture](#2-end-to-end-system-architecture)
3. [Complete Repository & File Inventory](#3-complete-repository--file-inventory)
4. [Technology Stack, Build Configuration & Permissions](#4-technology-stack-build-configuration--permissions)
5. [On-Device Machine Learning & Explainability Pipeline](#5-on-device-machine-learning--explainability-pipeline)
6. [Dataset Evolution, Quality Audit & Model Lineage](#6-dataset-evolution-quality-audit--model-lineage)
7. [Offline-First Local Wi-Fi Sync & Store-and-Forward Architecture](#7-offline-first-local-wi-fi-sync--store-and-forward-architecture)
8. [Hardware Safety, Sensors, Voice, Security & Exports](#8-hardware-safety-sensors-voice-security--exports)
9. [Encrypted Local Persistence Layer (Room v2 + SQLCipher)](#9-encrypted-local-persistence-layer-room-v2--sqlcipher)
10. [Local Wi-Fi Gateway Server & Offline Supervisor Dashboard](#10-local-wi-fi-gateway-server--offline-supervisor-dashboard)
11. [Android UI/UX Design System & Screen Map](#11-android-uiux-design-system--screen-map)
12. [Testing & Verification Ecosystem](#12-testing--verification-ecosystem)
13. [Build & Execution Commands](#13-build--execution-commands)
14. [Real-Code Architectural Nuances, Gaps & Technical Debt](#14-real-code-architectural-nuances-gaps--technical-debt)

---

## 1. What Stratum Does

**Stratum** is an **offline-first, edge-AI industrial defect inspection, worker safety, and delay-tolerant local Wi-Fi communication platform** engineered for connectivity-constrained environments such as offshore oil rigs, FPSO vessels, ballast tanks, bridges, tunnels, refineries, and heavy machinery rooms.

In these environments, thick carbon-steel bulkheads and remote locations eliminate cellular/cloud connectivity, making cloud computer-vision APIs unusable. Stratum solves this across four core pillars:

1. **100% On-Device AI Defect Detection & Explainability:** Captures live frames via CameraX, runs a quantized **MobileNetV3-Large (v2)** 5-class TFLite classifier locally (`37.63 ms` host CPU mean via native TFLite XNNPACK; zero cloud roundtrips), localizes defects with visual-signature bounding boxes, overlays thermal saliency heatmaps, and computes deterministic engineering risk scores via an **Explainable Severity Decision Engine**.
2. **Human-in-the-Loop Correction Logging & Experimental On-Device Adapter:** Field inspectors wearing PPE gloves can verify detections, reject false positives (`FP`), draw missed defects (`FN`), reclassify, or adjust bounds. Corrections persist to an encrypted local SQLite database linked to real inspection sessions and GPS fixes. An **experimental** 4-class pure-Kotlin MLP model adapter (`ModelAdapter`, running on `backbone.tflite` 960-dim embeddings) supports on-device training, persistent versioned checkpoints across app restarts, and verified rollback—explicitly labelled as separate from the frozen 5-class primary TFLite detector.
3. **Simple Local Wi-Fi Sync & Delay-Tolerant Networking (DTN):**
   - **Device-Style Wi-Fi Picker (`SyncScreen`):** Lets inspectors connect just like standard phone Wi-Fi settings—scanning and selecting **Nearby Networks** (with signal strength, security indicators, and a clean password dialog) and viewing/reconnecting to **Previously Connected** networks (with encrypted credential storage and one-tap forget).
   - **Zero-Config Local Gateway Discovery & Durable DTN Store-and-Forward:** Automatically binds HTTP sockets to the active `TRANSPORT_WIFI` network, probes the Wi-Fi DHCP gateway (e.g., Windows 11 Mobile Hotspot `192.168.137.1:8000`) or remembered per-SSID host, and synchronizes three intelligence categories completely without internet:
     - **Model Intelligence:** Verified `ModelAdapter` checkpoint upload/download with SHA-256 + binary validation and version/timestamp conflict resolution.
     - **Human Intelligence:** Multi-device broadcast & private DM chat, `.m4a` voice-note attachments, and structured defect reports.
     - **Safety Intelligence:** Priority Emergency SOS and critical defect alert broadcasts (`CRITICAL_SOS` preempts routine traffic).
   - **Durable Encrypted Outbox:** Messages and reports persist in an encrypted Room/SQLCipher `outbox_messages` table with SHA-256 idempotency, bounded exponential backoff, and automatic flush on Wi-Fi reconnect.
4. **Worker Safety Automation & Compliance Auditing:** Continuous 3-axis accelerometer monitoring detects airborne phone drops (sustained free-fall `>= 120 ms` + `>= 28 m/s²` landing impact) and severe crashes (rejecting walking, pocketing, and single hand taps) to trigger a 5-second cancellable Emergency SOS countdown, plus glove-friendly chopping gestures to toggle the camera flashlight. Inspection sessions export to structured **A4 PDF** and **RFC-4180 CSV** reports shareable via Android Share Sheet or uploaded directly to the local Wi-Fi gateway.

---

## 2. End-to-End System Architecture

```mermaid
flowchart TD
    subgraph EDGE["Stratum Android Edge App (com.stratum)"]
        direction TB
        UI["Jetpack Compose UI (7 Screens, Stitch Swiss Dark System)"]
        CAM["CameraX Viewfinder & Frame Capture"]
        SENS["DropDetector (Accelerometer) + TorchHelper"]
        VOICE["VoiceRecorder (.m4a + SpeechRecognizer) & VoicePlayer"]

        subgraph ML["On-Device ML & Decision Layer"]
            IE["InferenceEngine (MobileNetV3-Large TFLite)"]
            SEV["SeverityEngine (Deterministic Risk Scoring)"]
            SAL["SaliencyGenerator (Pixel Thermal + Spatial CAM)"]
            ADAPT["ModelManager + ModelAdapter (Pure Kotlin MLP) + AdapterTrainer"]
        end

        subgraph DATA["Encrypted Local Storage & Exports"]
            DB["Room v2 DB + SQLCipher (KeyStore Random Key)"]
            WSTORE["SavedWifiStore & GatewayConfig (AndroidKeyStore AES-256-GCM)"]
            EXP["ExportManager (PdfExporter / CsvExporter / Share Sheet / Gateway Upload)"]
            ID["IdentityManager (AndroidKeyStore ECDSA) & LocationTracker (Real GPS)"]
        end

        subgraph COMMS["Offline-First Local Wi-Fi Sync & DTN Layer"]
            WIFI["WifiNetworkManager (Nearby Scan + WifiNetworkSpecifier + DHCP Gateway)"]
            CHAT["ChatManager & AlertManager"]
            DTN["StoreAndForwardEngine (SQLCipher Outbox) + TransportRouter"]
            LAN["LocalNetworkTransport (Wi-Fi Bound HTTP REST)"]
            RAD["SimulatedRadioTransport (UHF Radio Sim)"]
            SYNC["SyncManager + CheckpointVerifier"]
        end
    end

    subgraph GATEWAY["Local Wi-Fi Gateway Server (server/app.py on Laptop Hotspot)"]
        API["FastAPI Hub v3.1 (REST: /api/health, /devices, /sync, /attachments, /checkpoints)"]
        GWDB["SQLite (stratum_rig_gateway.db) + gateway_storage/{attachments,checkpoints}"]
        DASH["Offline Supervisor Command Console (Zero-CDN HTML5 / CSS / JS)"]
    end

    subgraph PEERS["Other Android Stratum Devices on Same Local Wi-Fi"]
        PEER["Android Phone 2..N (Stratum App)"]
    end

    subgraph OFFLINE_ML["Offline ML Training & Dataset Audit Pipeline (scripts/ & data/)"]
        HF["Public Hugging Face Defect Datasets"]
        AUDIT["Dataset Quality Audit (dHash + Visual Audit -> v3_clean)"]
        TRAIN["TF/Keras & PyTorch Split-Graph Fine-Tuning -> TFLite INT8"]
    end

    CAM --> IE
    IE --> SEV
    IE --> SAL
    IE --> UI
    UI --> ADAPT
    ADAPT <--> DB
    UI --> EXP
    DB --> EXP
    SENS --> CHAT
    VOICE --> CHAT
    UI --> CHAT
    UI <--> WIFI
    WIFI <--> WSTORE
    WIFI --> SYNC
    CHAT --> DTN
    DTN <--> DB
    DTN --> LAN
    DTN --> RAD
    SYNC --> LAN
    SYNC --> ADAPT
    ID --> SYNC
    LAN <-->|"Private Local Wi-Fi / Hotspot (No Internet)"| API
    API <--> GWDB
    API --> DASH
    PEER <-->|"Same Local Wi-Fi Hotspot"| API
    HF --> AUDIT --> TRAIN -. "assets/*.tflite" .-> IE
```

---

## 3. Complete Repository & File Inventory

### 3.1 Top-Level Structure

| Path | Description |
| :--- | :--- |
| `app/` | Native Android application (`com.stratum`), Compose UI, ML assets, Room v2 / SQLCipher DB, Wi-Fi picker, DTN sync, JUnit tests |
| `server/` | FastAPI Local Wi-Fi Gateway (`server/app.py`), pytest suite (`server/test_gateway.py`), SQLite DB (`server/stratum_rig_gateway.db`), and `gateway_storage/` |
| `scripts/` | 24 Python scripts for dataset ingestion, EDA, dHash & visual quality audits, TFLite quantization, v2/v3 retraining, pure-NumPy TFLite graph evaluation (`tflite_numpy_runner.py`, `evaluate_final_models.py`), and E2E platform tests (all using project-relative paths) |
| `data/` | Dataset snapshots (`processed/`, `processed_v2_improved/`, `processed_v3_clean/`, `audit_excluded_images/`), 9 versioned `.tflite` models in `data/models/`, and JSON audit/training reports |
| `docs/` | `Stratum_PRD.md`, `Stratum_RESEARCH_AND_SYSTEM_DESIGN.md`, `Stratum_AGENT_BUILD_SPEC.md` |
| `tmp_stitch/` & `logo_preview/` | Google Stitch HTML/CSS UI design references (`DESIGN.md`, `code.html`, `screen.png`) and brand logo PNG iterations |
| Root reports & build files | `STRATUM_COMPLETE_ARCHITECTURE.md`, `WINDOWS_WIFI_SETUP.md`, `README.md`, `final_dataset_quality_audit.{md,json}`, `final_model_evaluation_report.{md,json}`, `final_clean_dataset_report.json`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradlew` / `gradlew.bat` |

### 3.2 Android Application Source Tree (`app/src/main/java/com/stratum/`)

| Package | File | Responsibility |
| :--- | :--- | :--- |
| **Root** | `StratumApp.kt` | `Application` singleton; computes `deviceId` (`ANDROID_ID`) and `workerId` (`worker-<8 chars>`); initializes `ModelManager` |
| **Root** | `MainActivity.kt` | Edge-to-edge dark activity; starts `SyncManager`; refreshes `LocationTracker` on resume; requests `POST_NOTIFICATIONS`; mounts `AppNavigation`, global top critical hazard banner, and global 5-second Emergency SOS Countdown modal; starts/stops `DropDetector` on resume/pause |
| **navigation** | `AppNavigation.kt` | Compose `NavHost` routing across 7 screens (`home`, `camera`, `correction_history`, `training`, `sync`, `session`, `chat`) with tab state saving/restoration |
| **ml** | `ModelManager.kt` | ML singleton coordinating `InferenceEngine`, `AdapterTrainer`, `SaliencyGenerator`, persistent checkpoint restoration on startup (`restoreActiveCheckpoint`), verified checkpoint activation/rollback (`activateSavedCheckpoint`), online few-shot adaptation (`adaptOnline` with `markCorrectionUsed`), and batch retraining |
| **ml** | `InferenceEngine.kt` | Primary 5-class TFLite interpreter (`stratum_defect_detector.tflite`), dedicated lazy `backboneInterpreter` (`backbone.tflite` `[1,7,7,960]` for adapter feature extraction without shape crashes), FLOAT32/INT8/UINT8 packing, configurable confidence threshold + `REQUIRES_INSPECTION` fallback, visual-signature bounding-box localizer, properly closed `AssetFileDescriptor`/`FileInputStream` |
| **ml** | `ModelAdapter.kt` | Experimental pure-Kotlin 3-layer trainable MLP classification head (`960 → 128 → 32 → 4`, 127,268 params, ~497 KB binary checkpoint serialization), analytical SGD backprop, `adaptFewShot()`, channel weight importance (redundant dead `cacheZ1` calculation removed) |
| **ml** | `AdapterTrainer.kt` | Mini-batch SGD (`batch=4`, `LR_DECAY=0.96`) with few-shot demo mode (`20 epochs, lr=0.015` when `<=5` samples) and accuracy/confidence evaluators |
| **ml** | `SaliencyGenerator.kt` | Dual-mode heatmap engine: pixel-level defect energy × 2D Gaussian thermal overlay + spatial feature weighted bilinear CAM |
| **ml** | `Tensor.kt` | Pure-Kotlin flat-array math primitives (`matMul`, `matVecMul`, `outerProduct`, `transpose`, `relu`, `softmax`, `crossEntropyLoss`, `heInit`, `globalAvgPool`, `bilinearUpscale`, `normalize01`) |
| **severity** | `SeverityEngine.kt` | Deterministic engineering risk engine (`R = P × W_defect × C_equipment`), 3 equipment criticality tiers, 6 severity levels, label normalizer, protocol guidance & disclaimer |
| **location** | `LocationTracker.kt` | Real device GPS manager (`FusedLocationProviderClient` + offline `LocationManager` fallback); gracefully handles denied permissions, disabled GPS, and unavailable fixes with zero fabricated default coordinates |
| **data/model** | `Models.kt` | Plain models (`Detection`, `DefectClass`, `RealLifeDefects`, `TrainingMetrics`, `CheckpointInfo`, `PeerDevice`, `SyncStatus`, `SyncResult`), 5 Room entities (`CorrectionEntity`, `SessionEntity`, `CheckpointEntity`, `SyncRecordEntity`, `OutboxMessageEntity`), `RectF` JSON & `FloatArray↔ByteArray` extensions |
| **data/db** | `StratumDatabase.kt` | Room **v2** database (`stratum.db`) with non-destructive `MIGRATION_1_2` (no `fallbackToDestructiveMigration`), encrypted via SQLCipher `SupportFactory` using a KeyStore-protected random 256-bit key (`DatabaseKeyManager`) |
| **data/db** | `Converters.kt`, `CorrectionDao.kt`, `SessionDao.kt`, `CheckpointDao.kt`, `SyncRecordDao.kt`, `OutboxMessageDao.kt` | Type converters and reactive Flow / suspend SQL queries for all 5 encrypted tables |
| **data/repository** | `CorrectionRepository.kt`, `SessionRepository.kt`, `CheckpointRepository.kt` | IO-dispatched repository wrappers (session lifecycle, count increments, checkpoint activation/rollback/pruning) |
| **transport** | `WifiModels.kt` | Pure, JVM-testable Wi-Fi models (`WifiSecurity`, `NearbyWifiNetwork`, `SavedWifiNetwork`, `PreviousWifiDisplayItem`, `WifiPartitionResult`) and `WifiScanUtils` (SSID normalization, WPA/WPA2/WPA3/OWE/WEP/EAP parsing, RSSI bar mapping, little-endian IPv4 DHCP conversion, scan deduplication, Previous vs. Nearby partitioning, passphrase validation) |
| **transport** | `SavedWifiStore.kt` | Persistent store of previously connected Wi-Fi networks (`SharedPreferences` JSON metadata + `AndroidKeyStore` AES-256-GCM encrypted passphrases + per-SSID remembered gateway host/port) |
| **transport** | `WifiNetworkManager.kt` | Android API 26–34 Wi-Fi scanner & connector: listens to Wi-Fi/Location state, scans nearby SSIDs, tracks active Wi-Fi + DHCP/LinkProperties default gateway IP, connects via `WifiNetworkSpecifier` (API 29+) or `WifiConfiguration` (API 26–28), binds process/transport network, handles disconnect/forget and System Wi-Fi Panel fallback |
| **transport** | `GatewayConfig.kt` | Persistent local Wi-Fi gateway settings, `AndroidKeyStore` AES-256-GCM encrypted per-gateway device auth tokens (with seamless legacy plaintext upgrade), and `GatewayAddressValidator` enforcing RFC1918 / local-only plaintext HTTP security |
| **transport** | `TransportModels.kt` | DTN wire schema (`MessageEnvelope` + SHA-256 `contentHash`, `TransportType`, `ConnectivityState`, `MessagePriority`, `DeliveryStatus`, `AckReceipt`, `TransmissionResult`, `GatewayHealthResult`, `ConnectedGatewayDevice`, `DeviceRegistrationResult`, `UploadedAttachmentInfo`, `RemoteCheckpointMetadata`, `CheckpointUploadResponse`) |
| **transport** | `TransportChannel.kt` | Pluggable transport interface (`isAvailable`, `transmitBatch`, `pollIncoming`) |
| **transport** | `LocalNetworkTransport.kt` | Wi-Fi-bound (`explicitWifiNetwork` / `TRANSPORT_WIFI`) `HttpURLConnection` REST client with defense-in-depth local-only plaintext HTTP enforcement, supporting `/api/health`, device registration & heartbeats, `/api/devices`, `/api/sync/push`, `/api/sync/pull`, `/api/sync/ack`, multipart attachments (`.m4a`, images, reports) with SHA-256 verification, and `.ckpt` model checkpoint upload/download |
| **transport** | `SimulatedRadioTransport.kt` | Configurable Industrial UHF Radio simulator (packet drop rate, per-envelope latency injection) |
| **transport** | `TransportRouter.kt` | Reactive `ConnectivityManager.NetworkCallback` + 4-second periodic connectivity prober selecting Local Wi-Fi Gateway → Simulated Radio → Offline |
| **transport** | `StoreAndForwardEngine.kt` | Room/SQLCipher-backed DTN priority outbox, 4-second sync loop + instant SOS & reconnect flush, HTTP 401 seamless re-auth hook, batch-of-10 chunking, ACK reconciliation, bounded exponential backoff (`2s..300s` + 30% jitter, max 15 retries, never silently deletes failed data) |
| **sync** | `SyncManager.kt` | Local Wi-Fi Gateway sync coordinator wiring `WifiNetworkManager`, `StoreAndForwardEngine`, `LocalNetworkTransport`, `CheckpointVerifier`, `IdentityManager`, `ModelManager`, `ChatManager`, and `AlertManager`; performs zero-config DHCP gateway auto-discovery, device registration, outbox flush, incoming message pull + ACK, `.m4a` voice attachment downloads, and verified model checkpoint sync |
| **sync** | `CheckpointVerifier.kt` | Pure-Kotlin checkpoint verifier & conflict resolver: validates SHA-256, 32-byte header magic (`0x4C4F5241`), format version `1`, dimensions `(960, 128, 32, 4)`, exact float count (`127,268`), finite weights (rejects NaN/Inf), and version/timestamp conflict resolution |
| **chat** | `ChatManager.kt` | Offline-first worker comms, broadcast & private DM targeting, voice notes with `.m4a` attachments, defect report composer, safety broadcast & worker-in-danger logger with real `LocationTracker` GPS; enqueues durably to `StoreAndForwardEngine` and ingests remote gateway envelopes |
| **alert** | `AlertManager.kt` | 5-second Emergency SOS countdown state machine, AI critical detection threshold monitor (`>= 0.70f`, 10s throttle), real GPS tagging, local/remote hazard alerts, alarm `ToneGenerator` & waveform haptics |
| **alert** | `DropDetector.kt` | 3-axis accelerometer listener (`SENSOR_DELAY_GAME`) + pure JVM-testable `DropPhysicsEvaluator` detecting sustained airborne free-fall + landing impact, extreme/sustained crash shock (filtering walking & single hand taps), and glove-friendly up-to-down flashlight gestures |
| **alert** | `NotificationHelper.kt` | Android `IMPORTANCE_HIGH` alarm notification channel (`stratum_emergency_alerts`) with lockscreen visibility and custom vibration pattern |
| **alert** | `TorchHelper.kt` | Camera2 `CameraManager` rear LED flashlight controller with live `TorchCallback` state sync |
| **audio** | `VoiceRecorder.kt`, `VoicePlayer.kt` | AAC `.m4a` (`64kbps`, `44.1kHz`) microphone recorder with concurrent Android `SpeechRecognizer` live transcription, plus leak-free `MediaPlayer` voice note player with error listener & runnable cleanup |
| **export** | `ExportManager.kt`, `PdfExporter.kt`, `CsvExporter.kt` | Multi-page A4 `PdfDocument` and RFC-4180 CSV session exporters (including corrections & chat/safety logs) with Android `FileProvider` Share Sheet and direct Wi-Fi Gateway upload |
| **security** | `IdentityManager.kt`, `DatabaseKeyManager.kt` | `IdentityManager`: hardware-backed `AndroidKeyStore` ECDSA (`SHA256withECDSA`) keypair (`stratum_worker_identity_v1`) for device registration & checkpoint signing. `DatabaseKeyManager`: 256-bit cryptographically random SQLCipher key wrapped by `AndroidKeyStore` AES-256-GCM (`stratum_sqlcipher_master_key_v1`) with non-destructive `changePassword()` migration from legacy `SHA-256(deviceId)` databases |
| **ui/** | `home/HomeScreen.kt`, `camera/CameraScreen.kt`, `camera/CameraViewModel.kt`, `correction/CorrectionOverlay.kt`, `correction/CorrectionHistoryScreen.kt`, `training/TrainingScreen.kt`, `sync/SyncScreen.kt`, `chat/ChatScreen.kt`, `session/SessionScreen.kt` | All 7 Compose screens + ViewModel + Correction Dialog |
| **ui/components & theme** | `BoundingBoxOverlay.kt`, `SaliencyOverlay.kt`, `StratumBottomNav.kt`, `StratumBrandLogo.kt`, `Color.kt`, `DesignSystem.kt`, `Theme.kt` | Stitch Swiss Dark design tokens, shared 6-tab bottom bar, vector overlays, hexagonal brand logo |

### 3.3 Python Scripts Inventory (`scripts/`)

| Script | Purpose |
| :--- | :--- |
| `acquire_and_prepare_dataset.py` | Original 3-source dataset downloader (551 images, 80/10/10 split) |
| `acquire_and_prepare_expanded_dataset.py` | 16-thread downloader expanding to 900 images across 5 classes with dHash deduplication (`Hamming > 4`) |
| `exploratory_data_analysis.py` | EDA script: class balance, RGB channel stats, brightness/contrast diagnostics, cross-split dHash leakage & outlier checks (`data/eda_report.json`) |
| `prepare_model.py` | Builds frozen ImageNet `MobileNetV3Large` feature extractor (`7×7×960`) and exports FP16 `app/src/main/assets/backbone.tflite` |
| `train_and_export_tflite.py` | Trains regularized Keras MobileNetV3-Large v1 classifier, exports FP32 & Dynamic-Range INT8 TFLite, deploys to `app/src/main/assets/`, writes `data/training_evaluation_report.json` |
| `audit_and_optimize_models.py` | FlatBuffer structural graph inspector (`FlatBufferTFLiteRunner`), multi-level exact/dHash/mirror leakage audit, representative-dataset FP16 & Full-INT8 static quantization, validation threshold sweep (`data/model_optimization_audit_report.json`) |
| `targeted_model_improvement.py` | Reconstructs the 126-op TFLite MobileNetV3 graph in PyTorch (`MobileNetV3SplitGraph`), removes 11 horizontal-flip duplicates in `SURFACE_DAMAGE`, fine-tunes Op `#94..#120`, exports **v2** FP32 & Quantized models (`data/targeted_model_improvement_report.json`) |
| `final_model_verification_audit.py` | End-to-end comparison of v1 vs v2 across untouched 90-image test, label-audited test, and validation sets (`data/final_model_verification_audit.json`) |
| `execute_final_dataset_quality_audit.py` | Full 900-image audit: quarantines 56 compromised images to `data/audit_excluded_images/`, builds zero-leakage 844-image `data/processed_v3_clean`, generates `final_dataset_quality_audit.{md,json}` & `final_clean_dataset_report.json` |
| `retrain_clean_model.py` | Retrains Op `#94..#120` on `data/processed_v3_clean` with Mixup, Focal Loss, and L2-SP regularization; exports **v3 Clean** FP32 & Quantized models; benchmarks latency/RAM; writes `final_model_evaluation_report.{md,json}` |
| `test_stratum_platform.py` | Automated 8-test end-to-end verification suite covering FastAPI gateway health, DTN queueing/sync/ACKs, deduplication, SOS preemption, backoff, severity engine, and TFLite inference latency |
| `run_preliminary_audit.py`, `audit_deep_inspection.py`, `check_outliers.py`, `inspect_all_candidates.py`, `inspect_audit_flagged.py`, `inspect_candidate_details.py`, `inspect_class_breakdowns.py`, `inspect_green_candidates.py`, `inspect_proto_clusters.py`, `inspect_specific_images.py`, `inspect_suspicious_rust.py` | Diagnostic forensic scripts used during the 900-image dataset quality audit to cluster ImageNet backbone embeddings, flag chromatic/domain outliers (green PCBs, tiles, cars, foam, mislabeled rust), and verify individual samples |

---

## 4. Technology Stack, Build Configuration & Permissions

### 4.1 Android Build & Libraries (`app/build.gradle.kts`)
- **Gradle / Kotlin:** AGP `8.2.2`, Kotlin `1.9.22`, KSP `1.9.22-1.0.17`, Compose Compiler `1.5.10`, Java/JVM `17`.
- **SDK Targets:** `minSdk = 26` (Android 8.0 Oreo), `compileSdk = 34`, `targetSdk = 34`, `versionCode = 2`, `versionName = "1.0.0"`.
- **UI & Navigation:** Compose BOM `2024.02.00` (Material 3, Material Icons Extended), `activity-compose:1.8.2`, `navigation-compose:2.7.6`, `lifecycle-viewmodel-compose:2.7.0`, `accompanist-permissions:0.34.0`.
- **Camera:** CameraX `1.3.1` (`core`, `camera2`, `lifecycle`, `view`).
- **ML Runtime:** `tensorflow-lite:2.16.1`, `tensorflow-lite-gpu:2.16.1`, `tensorflow-lite-gpu-api:2.16.1`, `tensorflow-lite-support:0.4.4`.
- **Storage & Encryption:** Room `2.6.1` (`runtime`, `ktx`, KSP `compiler`), `net.zetetic:android-database-sqlcipher:4.5.4`, `androidx.sqlite:sqlite-ktx:2.4.0`.
- **Other:** `play-services-location:21.0.1`, `kotlinx-coroutines-android:1.7.3`, `org.json:json:20231013`, JUnit `4.13.2`, Espresso `3.5.1`.

### 4.2 Manifest Permissions (`app/src/main/AndroidManifest.xml`)
- **Local Wi-Fi & Network:** `INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`, `NEARBY_WIFI_DEVICES`
- **Camera & Audio:** `CAMERA` (`required="true"`), `RECORD_AUDIO` (`microphone required="false"`)
- **Location:** `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` (Android Wi-Fi scanning + GPS metadata for inspection sessions/reports)
- **Safety & System:** `VIBRATE`, `FOREGROUND_SERVICE`, `POST_NOTIFICATIONS`, legacy external storage (`READ <=32`, `WRITE <=29`)
- **Network Security & File Sharing:** `network_security_config.xml` for private LAN HTTP; portrait-locked `MainActivity` with `adjustResize`; `FileProvider` at `${applicationId}.fileprovider` exposing `external-files-path/reports/`.

---

## 5. On-Device Machine Learning & Explainability Pipeline

The Android ML layer combines **two co-existing inference/learning paradigms** plus **pixel saliency** and **explainable severity scoring**.

### 5.1 Primary Production Classifier (`InferenceEngine.kt`)

1. **Initialization Cascade:**
   - Configures `Interpreter.Options()` with `GpuDelegate()` + 4 CPU threads (falling back to 4-thread CPU if GPU delegate fails on quantized ops).
   - **Priority 1:** Memory-maps `app/src/main/assets/stratum_defect_detector.tflite` (`isEndToEndClassifier = true`).
   - **Priority 2:** Falls back to `app/src/main/assets/backbone.tflite` (`isEndToEndClassifier = false`).
   - **Priority 3:** Enters deterministic Demo Mode (`isDemoMode = true`).
2. **Preprocessing & Forward Pass:**
   - Scales bitmap to `224 × 224 × 3` RGB.
   - Dynamically checks `inTensor.dataType()` to support both **FLOAT32 `[0.0, 255.0]`** (matching MobileNetV3's in-graph `Rescaling` layer) and **INT8 / UINT8** quantized tensors using `scale` and `zeroPoint`.
   - Outputs 5-class Softmax probabilities matching `app/src/main/assets/labels.txt`:
     1. `CORROSION_RUST` ("Corrosion & Rust")
     2. `STRUCTURAL_CRACK` ("Structural Crack")
     3. `WELD_DEFECT` ("Weld Anomaly")
     4. `SURFACE_DAMAGE` ("Surface Damage")
     5. `SOUND_EQUIPMENT` ("Sound Equipment")
3. **Configurable Confidence Threshold & `REQUIRES_INSPECTION` Safeguard:**
   - Default autonomous threshold: **`0.65f`** (persisted in `SharedPreferences` `stratum_ml_config`, clamped to `[0.35f, 0.95f]`).
   - Hard minimum detection floor: **`0.35f`**.
   - **Conservative Runner-Up Catch:** Even when `SOUND_EQUIPMENT` is top-1, if `topProb < confidenceThreshold` AND the runner-up is a defect with `runnerUpProb >= 0.25f`, `InferenceEngine` switches to that runner-up defect and flags `requiresInspection = true` (`predictionStatus = "REQUIRES_INSPECTION"`).
   - Any defect with `0.35f <= confidence < confidenceThreshold` is prefixed `REQUIRES_INSPECTION (<Label>)` for mandatory human inspection.
4. **Visual-Signature Bounding Box Localization (`estimateDefectBoundingBox`):**
   - Downsamples frame to `64 × 64` and builds a class-specific pixel energy map:
     - **Corrosion / Rust:** Elevated red chroma (`R > 60 && R > 1.08G && R > 1.18B`).
     - **Cracks / Spalling / Rebar:** 3×3 Sobel gradient magnitude (`mag > 50`).
     - **Leaks / Voids:** Deep shadow luminance (`gray < 55`).
     - **Efflorescence:** High white mineral luminance (`R,G > 165, B > 160`).
     - **Dents / Misalignment:** Directional horizontal-vs-vertical gradient shear.
   - Thresholds at `40%` of `maxEnergy`, wraps cluster with a `25%` breathing margin, or uses a central fallback box `[20%..80%, 22%..78%]` if `< 4` active pixels.
5. **Heuristic Computer-Vision Fallback (`analyzeDefectSignatures`):**
   - Used if TFLite fails or in demo mode; computes rust ratio, Sobel edge/crack ratio, efflorescence, dark cavity ratio, and tilt shear across 10 defect labels calibrated to `0.62–0.72` confidence.

### 5.2 On-Device Model Adapter & Active Learning (`ModelManager`, `ModelAdapter`, `AdapterTrainer`, `Tensor`)

Pure-Kotlin on-device training stack requiring zero external ML training libraries:

- **`Tensor.kt`:** Flat row-major matrix operations, `heInit` (Box-Muller Gaussian), `relu`/`reluDerivative`, `softmax`, `crossEntropyLoss`, `globalAvgPool`, `bilinearUpscale`, `normalize01`.
- **`ModelAdapter.kt`:** Trainable 3-layer MLP classification head targeting MobileNetV3's `960`-dim features (`backbone.tflite` outputs `7 × 7 × 960`):
  - **Architecture:** `Input(960) → Linear(960, 128) + ReLU → Linear(128, 32) + ReLU → Linear(32, 4) + Softmax`
  - **Classes (`DefectClass`):** `CRACK (0)`, `CORROSION (1)`, `MISALIGNMENT (2)`, `NONE (3)` (10 real-life structural labels map into these 4 classes).
  - **Trainable Parameters:** `960×128 + 128 + 128×32 + 32 + 32×4 + 4 = 127,268` floats.
  - **Binary Checkpoint Format (~497 KB / `509,104` bytes, `.ckpt`):** Little-endian 32-byte header (`MAGIC = 0x4C4F5241`, `VERSION = 1`, `inputDim`, `hidden1`, `hidden2`, `numClasses`, `totalFloats`, `reserved`) followed by raw `Float32` weight arrays.
  - **Online Backprop:** Analytical Softmax + Cross-Entropy SGD (`backward()`) and `adaptFewShot()` (15–18 SGD steps with `0.93×` per-step LR decay).
- **`AdapterTrainer.kt`:** Mini-batch SGD (`BATCH_SIZE = 4`, `LR_DECAY = 0.96/epoch`); auto-selects few-shot demo hyperparameters (`20 epochs, lr = 0.015`) when `<= 5` corrections exist vs standard (`12 epochs, lr = 0.002`).
- **`ModelManager.kt`:**
  - `initialize()`: loads `InferenceEngine` and calls `restoreActiveCheckpoint(context)` to restore the active persisted Room checkpoint (verified via `CheckpointVerifier`), preserving trained checkpoints across app force-stop and restart instead of wiping them.
  - `adaptOnline()`: called on `CorrectionOverlay` commit (18 few-shot steps, `lr = 0.04`), increments `adapterVersion`, persists an active `CheckpointEntity` with actual `deviceId` and parent version, and marks the correction `usedInTraining = true`.
  - `triggerRetraining()` / `activateSavedCheckpoint()`: invoked from `TrainingScreen` exclusively on real logged corrections (zero fabricated synthetic fallback or fake recall metrics), verifying checkpoints before rollback and syncing updates when connected to the local Wi-Fi gateway.

### 5.3 Saliency / Explainability Overlays (`SaliencyGenerator.kt`)

- **Mode 1 — Pixel-Accurate Defect Saliency (`generateDefectSaliency`, used by `CameraViewModel`):** Downsamples bitmap to `180px` width, multiplies per-pixel defect energy (rust chroma, Sobel fissure gradients, or directional shear) by a 2D Gaussian envelope centered on the detection bounding box (`score = 0.20 * spatialWeight + 0.80 * pixelEnergy * spatialWeight`), and maps values onto a transparent-background infrared palette (`< 0.18` transparent → Cyan → Green → Yellow → Orange → Hot Crimson Red).
- **Mode 2 — Spatial CAM Fallback (`generateFullResolutionSaliency`):** Projects `ModelAdapter.getClassWeightImportance()` (`Σ |W1|·|W2|·|W3|` per channel) onto the `7 × 7 × 960` spatial map and bilinearly upscales to output resolution.

### 5.4 Explainable Severity Decision Engine (`SeverityEngine.kt`)

Separates **statistical classification** from **deterministic engineering risk assessment**:

$$R = P_{\text{defect}} \times W_{\text{defect}} \times C_{\text{equipment}}$$

| Factor | Configuration |
| :--- | :--- |
| **Defect Hazard Weights ($W$)** | `STRUCTURAL_CRACK = 1.00`, `WELD_DEFECT = 0.85`, `PITTING_CAVITATION = 0.80`, `CORROSION_RUST = 0.75`, `SURFACE_DAMAGE = 0.40`, `SOUND_EQUIPMENT = 0.00` (default unknown `0.50`) |
| **Equipment Criticality Tiers ($C$)** | **Tier 1 Critical (`1.00`):** Wellhead, Gas, Pressure, Lift, BOP, Valve-HP · **Tier 2 Essential (`0.65`):** Pump, Mud, Compressor, Gen, Turbine, Motor · **Tier 3 Utility (`0.35`):** Walkways, Storage Racks, Handrails |
| **Action Thresholds** | `R >= 0.65` → **CRITICAL** (immediate isolation / priority alert) · `0.42 <= R < 0.65` → **HIGH** (12h shift NDT review) · `0.20 <= R < 0.42` → **MEDIUM** (weekly PM schedule) · `R < 0.20` → **LOW** (routine monitor) · `P < threshold` → **REQUIRES_INSPECTION** (manual verification) · `SOUND_EQUIPMENT` (`P >= threshold`) → **SOUND** |

Outputs structured `SeverityRecommendation` with `rationale`, `protocolGuidance`, and mandatory disclaimer (*"DECISION-SUPPORT RECOMMENDATION ONLY: Not a certified engineering structural assessment."*).

---

## 6. Dataset Evolution, Quality Audit & Model Lineage

The acquisition pipeline references the following Hugging Face repositories. See [data sources and licensing](docs/ML_AND_VERIFICATION.md#data-sources) for provenance and license status:
- `xanoutas/industrial-defects-detection` (cracks, rust/corrosion, dents, scratches, discoloration)
- `khoaliamle/Corrosion_Rust` (MIT listed by publisher — rust vs. sound industrial surfaces)
- `avinashhm/The-Welding-Defect-Dataset` (license unverified — bad/cracked/porous welds vs. good welds)
- `LibreYOLO/corrosion-bi3q3` (CC BY 4.0 — Roboflow-100 corrosion, crack, surface slippage)

### 6.1 Dataset Progression

| Version / Path | Images | Split (Train / Val / Test) | Audit Summary |
| :--- | :---: | :---: | :--- |
| Initial README baseline | 551 | 440 / 55 / 56 | Initial 3-source benchmark (`87.50%` FP32 & INT8 test acc) |
| `data/processed` (v1) | 900 | 720 / 90 / 90 | Expanded 180/class with perceptual dHash deduplication (`Hamming > 4`) |
| `data/processed_v2_improved` | 900 | Cleaned train/val, raw 90 test | Removed 11 horizontal-flip copies in `SURFACE_DAMAGE` & k-NN audited train/val |
| `data/processed_v3_clean` | **844** | **676 / 84 / 84** | Full 900-image audit quarantined **56 compromised samples** to `data/audit_excluded_images/`: 15 PCBs, 11 horizontal-flip copies, 9 distant factory halls, 8 mislabels, 7 ceramic tiles, 3 automotive cars, 3 MVTec foams. Mathematically verified **0 direct & 0 mirror cross-split leakages**. |

Clean class counts (`data/processed_v3_clean`): `CORROSION_RUST` 164 (132/16/16), `STRUCTURAL_CRACK` 174 (140/17/17), `WELD_DEFECT` 179 (143/18/18), `SURFACE_DAMAGE` 148 (118/15/15), `SOUND_EQUIPMENT` 179 (143/18/18).

### 6.2 Training Methodology (v1 → v2 → v3 Clean)

- **v1 (`train_and_export_tflite.py`):** Keras `MobileNetV3Large` (`include_top=False`) + `GAP` → `Dropout(0.4)` → `Conv2D(128, 1×1, ReLU, L2=1e-4)` → `Dropout(0.3)` → `Conv2D(5, 1×1, L2=1e-4)` → `Softmax`. Phase A: 6 epochs head (`lr=1e-3`); Phase B: 12 epochs top 30 backbone layers (`lr=1e-4`, label smoothing `0.1`, EarlyStopping, ReduceLROnPlateau). Produces a 126-operator, 262-tensor TFLite graph.
- **v2 & v3 Clean (`targeted_model_improvement.py`, `retrain_clean_model.py`):** Bypasses a Windows WDAC block on TensorFlow's `_pywrap_tfe.pyd` by loading the TFLite FlatBuffer schema directly (`FlatBufferTFLiteRunner`), reconstructing the exact 126-op graph as a PyTorch `MobileNetV3SplitGraph` (freezing trunk `Op #0..#93` → Tensor `#229` `[B, 7, 7, 160]`, fine-tuning `Op #94..#120` with AdamW, CosineAnnealingLR, Mixup `Beta(0.2,0.2)`, class-balanced Focal Loss `gamma=1.15`, label smoothing `0.05`, and L2-SP anchor regularization `4e-3`), and writing weights back into valid FP32 and Dynamic-Range INT8 TFLite FlatBuffers.

### 6.3 Verified Model Artifacts & Performance Table

SHA-256 checksums verified directly from disk:

| File | Size | Format | Clean Test Acc (84 imgs) | Weighted F1 | Mean CPU Latency | SHA-256 (Prefix) | Status |
| :--- | :---: | :--- | :---: | :---: | :---: | :---: | :--- |
| `app/src/main/assets/backbone.tflite` | 3.14 MB | MobileNetV3-L FP16 (`7×7×960`) | — | — | — | `D8F2648E...` | **Bundled Feature Extractor** (used by `extractFeatures()` for experimental adapter) |
| `app/src/main/assets/stratum_defect_detector.tflite` | 3.28 MB | Dynamic-Range INT8 (**v2**) | **98.81%** (83/84) | **98.81%** | **37.63 ms** (host CPU TFLite XNNPACK) | `D7534218...` | **SELECTED & DEPLOYED IN APK** (byte-identical to `v2_quantized`, 0 high-conf test errors) |
| `data/models/stratum_mobilenetv3_quantized.tflite` | 3.28 MB | Dynamic-Range INT8 (v1) | 96.43% (81/84) | 96.30% | — | `2E9E1749...` | Baseline (`v1_backup` match) |
| `data/models/stratum_mobilenetv3_v2_quantized.tflite` | 3.28 MB | Dynamic-Range INT8 (v2) | **98.81%** (83/84) | **98.81%** | 37.63 ms (host CPU) | `D7534218...` | **Selected final release model** (sole test error at 45.05% routed to `REQUIRES_INSPECTION`) |
| `data/models/stratum_mobilenetv3_v3_clean_quantized.tflite` | 3.28 MB | Dynamic-Range INT8 (v3 clean) | 97.62% (82/84) | 97.58% | — | `017962F7...` | Alternative candidate (1 high-conf test error at 71.56% on `CORROSION_RUST_0013.jpg`) |
| `data/models/stratum_mobilenetv3_fp16.tflite` | 5.97 MB | Float16 weights | — | — | — | `BA050D96...` | Audit comparison build |
| `data/models/stratum_mobilenetv3_int8_full.tflite` | 3.48 MB | Full Static INT8 (150-img cal) | — | — | — | `6CE12AC8...` | Audit comparison build |
| `data/models/*_fp32.tflite` (v1, v2, v3) | 11.85 MB | Float32 reference | — | — | ~8 ms | `13DE3B9F` / `F1606D99` / `F866116D` | Training reference builds |

### 6.4 Selected Model (`v2_quantized`) Per-Class Clean Test Metrics (`data/processed_v3_clean/test`, 84 Images)

| Class | Support | Precision | Recall | F1 Score | Misclassifications |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `CORROSION_RUST` | 16 | 100.00% | 93.75% | **96.77%** | 1 (`CORROSION_RUST_0001.jpg` → `WELD_DEFECT` at 45.05%, caught by `< 0.65` `REQUIRES_INSPECTION`) |
| `STRUCTURAL_CRACK` | 17 | 100.00% | 100.00% | **100.00%** | 0 |
| `WELD_DEFECT` | 18 | 94.74% | 100.00% | **97.30%** | 0 |
| `SURFACE_DAMAGE` | 15 | 100.00% | 100.00% | **100.00%** | 0 |
| `SOUND_EQUIPMENT` | 18 | 100.00% | 100.00% | **100.00%** | 0 |

*(Full side-by-side comparison of `v1_quantized`, `v2_quantized`, `v3_clean_quantized`, and the deployed APK asset is recorded in `data/final_release_model_comparison.json` via `scripts/evaluate_final_models.py`. Caveat: `v2_quantized` was trained prior to v3's 36-image non-test quarantine, though exact cross-split overlap against the 84 clean test images is mathematically `0`. On-device Android latency requires a physical phone benchmark and is not extrapolated from host x86 CPU timing.)*

---

## 7. Offline-First Local Wi-Fi Sync & Store-and-Forward Architecture

Stratum uses a **Local Wi-Fi Gateway + Delay-Tolerant Networking (DTN)** architecture designed to work over a private offline hotspot (such as Windows 11 Mobile Hotspot) with **zero internet access** and **device-style Wi-Fi selection**.

```mermaid
sequenceDiagram
    autonumber
    participant U as User (SyncScreen)
    participant WM as WifiNetworkManager + SavedWifiStore
    participant SM as SyncManager
    participant DTN as StoreAndForwardEngine (SQLCipher)
    participant TR as TransportRouter + LocalNetworkTransport
    participant GW as Local Wi-Fi Gateway (FastAPI v3.1)

    U->>WM: Select nearby or previously connected Wi-Fi (enter password if secured)
    WM->>WM: Connect via WifiNetworkSpecifier (API 29+) / WifiConfiguration (API 26-28)
    WM->>WM: Save SSID + AES-256-GCM encrypted password; bind Wi-Fi Network
    WM->>SM: onWifiLinkChanged(network, ssid, dhcpGatewayIp)
    SM->>TR: Bind explicit Wi-Fi Network & auto-probe candidate gateway (/api/health)
    TR->>GW: GET http://<gatewayIp>:8000/api/health
    GW-->>TR: HEALTHY (STRATUM-LOCAL-WIFI-GW v3.1)

    SM->>GW: POST /api/devices/register (ECDSA pubkey & fingerprint -> device_token)
    SM->>DTN: Flush pending encrypted outbox (CRITICAL_SOS preempts routine)
    DTN->>GW: POST /api/attachments/upload (.m4a) + POST /api/sync/push (batch <= 10)
    GW-->>DTN: ACKs (ACCEPTED / DUPLICATE_ACCEPTED) -> mark DELIVERED in Room
    SM->>GW: GET /api/sync/pull + POST /api/sync/ack (deliver chat, voice, SOS)
    SM->>GW: GET /api/checkpoints/latest -> upload/download verified .ckpt weights
```

### 7.1 Simple Device-Style Wi-Fi Discovery, Connection & Saved History (`WifiNetworkManager`, `SavedWifiStore`, `WifiModels`)

- **Nearby Wi-Fi Scanning:** Uses `WifiManager.startScan()` + `BroadcastReceiver` (`SCAN_RESULTS_AVAILABLE_ACTION`, `WIFI_STATE_CHANGED_ACTION`, `NETWORK_STATE_CHANGED_ACTION`, `PROVIDERS_CHANGED_ACTION`) with immediate cached-scan population when Android foreground scan throttling applies. Dual-band SSIDs are deduplicated by keeping the strongest RSSI and sorted strongest-first.
- **Security Classification (`WifiScanUtils.parseSecurity`):** Distinguishes `OPEN` (including OWE), `WEP`, `WPA_WPA2`, `WPA2_WPA3` transition, pure `WPA3` (SAE-only), and `EAP` (Enterprise), validating WPA2/WPA3 passphrases (`8..63` chars) before attempting connection.
- **Connecting & Disconnecting:**
  - **Android 10–14 (API 29–34):** Uses `WifiNetworkSpecifier.Builder().setSsid(...)` (selecting `setWpa3Passphrase` only for pure WPA3 and `setWpa2Passphrase` for WPA/WPA2/WPA2-WPA3) with `NetworkRequest` (`TRANSPORT_WIFI`, `NET_CAPABILITY_INTERNET` removed for offline local hotspots), binds the process & `LocalNetworkTransport` directly to the granted `Network`, and supports clean disconnection or Android's native `Settings.Panel.ACTION_WIFI` bottom sheet.
  - **Android 8–9 (API 26–28):** Configures `WifiConfiguration` and switches via `WifiManager.addNetwork` / `enableNetwork` / `reconnect`.
- **Previously Connected Networks (`SavedWifiStore.kt`):** Persists up to 30 previously connected SSIDs (from both in-app connections and passive system Wi-Fi detection, plus legacy `configuredNetworks` on API < 29). Saved passphrases are encrypted at rest with a hardware-backed `AndroidKeyStore` **AES-256-GCM** key (`stratum_wifi_cred_key_v1`) so previously connected networks remain available for one-tap reconnection across Android 10–14, with a **Forget** option and automatic password re-prompt if a router/hotspot password changes.
- **Zero-Config Gateway Auto-Discovery (`SyncManager.autoDiscoverGatewayOnWifi`):** Extracts the Wi-Fi DHCP / `LinkProperties` default IPv4 gateway (e.g., `192.168.137.1` on Windows 11 Mobile Hotspot) and probes candidate `(host, port)` pairs in priority order: (1) remembered gateway host for that SSID, (2) currently saved `GatewayConfig`, and (3) `<dhcpGatewayIp>:8000`. If a laptop gateway is hosted on a shared router instead of a hotspot, a subtle top-bar tune icon opens an optional **Sync Server** override dialog and remembers the host per SSID.

### 7.2 Durable Delay-Tolerant Store-and-Forward Stack (`StoreAndForwardEngine`, `TransportRouter`, `LocalNetworkTransport`)

- **Envelope (`TransportModels.kt`):** UUID v4 `id`, `senderId`, `senderName`, `recipientId` (`GROUP_RIG_ALL` or specific worker ID), `messageType` (`TEXT`, `VOICE_NOTE`, `EMERGENCY_SOS`, `CRITICAL_ALERT`, `DEFECT_REPORT`, `IMAGE`, `HEARTBEAT`), `priority` (`CRITICAL_SOS=100`, `HIGH=75`, `NORMAL=50`, `LOW=25`), `payloadJson`, GPS + `isLastKnownGps`, attachment path/ID/SHA-256/content-type, `retryCount`, `maxRetries=15`, `DeliveryStatus`, and `contentHash = SHA256("id:senderId:type:payload")`.
- **Wi-Fi Socket Binding & Local HTTP Security:**
  - `LocalNetworkTransport` opens `HttpURLConnection` directly through the bound `TRANSPORT_WIFI` `Network` (`network.openConnection(url)`) so mobile cellular data never hijacks local offline hotspot requests.
  - `GatewayAddressValidator` restricts plaintext `http://` strictly to private RFC1918 / link-local / loopback / `.local` addresses (`192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`, `169.254.x.x`, `127.x.x.x`), blocking public hosts over HTTP.
- **Engine (`StoreAndForwardEngine.kt`):**
  - Persists every queued and delivered envelope to the encrypted Room/SQLCipher `outbox_messages` table (`OutboxMessageDao`) and restores pending items on startup.
  - `Mutex`-protected queue with ID + SHA-256 `seenHashes` deduplication.
  - Dispatches up to 10 eligible envelopes every `4,000 ms` (sorted by `priority.weight DESC, timestampEpochMs ASC`), preempts immediately on `CRITICAL_SOS`, resets retry timers & flushes immediately when Wi-Fi reconnects, and transparently re-authenticates via `onAuthRequired` on HTTP `401`.
  - **Bounded Exponential Backoff with Jitter:**
    $$T_{\text{delay}} = \min\left(300\,\text{s},\; 2\,\text{s} \times 2^{\min(\text{retry}, 8)}\right) + \text{rand}\left(0,\; 0.3 \times T_{\text{capped}}\right)$$
    Halts auto-retry at `maxRetries = 15` (`nextAttempt = Long.MAX_VALUE`) without silently deleting queued data (`retryFailedMessages()` re-queues manually).
- **Verified Model Checkpoint Synchronization (`CheckpointVerifier.kt` + `SyncManager.kt`):**
  - Resolves version conflicts deterministically (higher `adapterVersion` wins; ties break by newest `adapterTimestamp`).
  - Signs uploads with `IdentityManager` ECDSA and validates every downloaded `.ckpt` payload (SHA-256, header magic `0x4C4F5241`, format version `1`, `(960, 128, 32, 4)` dimensions, `127,268` floats, and finite-value scan rejecting NaN/Inf) in a staged `ModelAdapter` before activating it in `ModelManager` and persisting to `checkpoints` / `sync_records`.

---

## 8. Hardware Safety, Sensors, Voice, Security & Exports

### 8.1 Fall/Drop Detection & Gesture Torch (`DropDetector.kt` + `TorchHelper.kt`)

Active whenever `MainActivity` is in the foreground (`Sensor.TYPE_ACCELEROMETER`, `SENSOR_DELAY_GAME`):

| Mode | Physics / Thresholds | Action |
| :--- | :--- | :--- |
| **Airborne Phone Drop** | Free-fall `mag < 2.2 m/s²` (`< 0.22g`) for `>= 4` consecutive samples (`>= 120 ms`), followed in `1..800 ms` by hard landing `mag >= 28.0 m/s²` (`> 2.85g`), 10s debounce | Launches **5-second Emergency SOS Countdown** |
| **Severe Crash / Violent Impact** | Outside 3s torch-gesture guard (`SOS_GESTURE_GUARD_MS`): either extreme single crash (`mag >= 44.0 m/s²` AND `jerk >= 24.0 m/s²`) OR 2 consecutive severe shock samples (`mag >= 36.0 m/s²` AND `jerk >= 20.0 m/s²`), rejecting walking, pocketing, and single hand taps | Launches **5-second Emergency SOS Countdown** |
| **Torch OFF → ON Gesture** | Low-pass gravity filter (`0.85g + 0.15x`) isolates world downward acceleration `aDown > 4.5 m/s²`, followed in `30..450 ms` by hard stop (`|aDown| >= 19.5` OR `dynamicMag >= 21.0`), vertical/cross purity `>= 2.2`, rejecting lateral cross movement (`|linX| > 5.8` or `aHoriz > 7.0`) | Turns **ON** back LED torch + heavy click haptic |
| **Torch ON → OFF Gesture** | After `800 ms` minimum delay: slight downward flick (`aDown >= 3.5`, `|linX| <= 4.5`, `aDown >= 0.75 * aHoriz`) | Turns **OFF** back LED torch + haptic |

### 8.2 Emergency Alerts & Notifications (`AlertManager.kt` + `NotificationHelper.kt`)
- **5-Second SOS Countdown Modal (`MainActivity.kt`):** Full-screen dark modal with 1-second audio beeps + 100ms vibration pulses and a prominent `CANCEL (FALSE ALARM)` button. Uncancelled expiration dispatches `broadcastWorkerInDangerAlert()`.
- **AI-Initiated Hazard Broadcast:** Every `CameraViewModel` inference feeds `AlertManager.checkAndAlert()`. Any non-sound defect `>= 0.70f` displays a persistent top red alert banner across all screens, fires `ToneGenerator` emergency ringback + waveform vibration `[0, 250, 100, 350, 100, 500]`, posts an `IMPORTANCE_HIGH` alarm notification (`stratum_emergency_alerts`), logs to `ChatManager`, and broadcasts via DTN (`CRITICAL_SOS`) through the local Wi-Fi gateway with a 10s per-class throttle.

### 8.3 Voice Recording, Attachments & Transcription (`VoiceRecorder.kt`, `VoicePlayer.kt`)
- Records microphone audio to `cacheDir/voice_notes/voice_<ts>.m4a` (`MPEG_4`, `AAC`, `64 kbps`, `44.1 kHz`) while concurrently running Android `SpeechRecognizer` (`EXTRA_PARTIAL_RESULTS = true`) for live transcripts.
- `LocalNetworkTransport` uploads `.m4a` voice notes via `/api/attachments/upload` with SHA-256 verification before pushing message metadata, and receiving phones download verified `.m4a` files into `cacheDir/voice_notes/rx_<id>.m4a` for real audio playback via `VoicePlayer` (`MediaPlayer`).

### 8.4 Report Exports & Sharing (`ExportManager.kt`, `PdfExporter.kt`, `CsvExporter.kt`)
- **PDF:** Multi-page A4 (`595 × 842 pt`) native `PdfDocument` containing session metadata, notes, color-coded corrections table (FP red, FN green), and chat/safety log excerpts.
- **CSV:** RFC-4180 escaped rows of type `SESSION`, `CORRECTION`, `CHAT_LOG`, and `SAFETY_BROADCAST` with timestamps, real GPS (when available), and bbox JSONs.
- **Delivery:** Saved in `getExternalFilesDir/reports/`, shared via `FileProvider` through the Android Share Sheet (`ExportManager.shareFile`), or uploaded directly to the Local Wi-Fi Gateway (`/api/attachments/upload`).

### 8.5 Hardware Cryptographic Identity, Database Keystore & Credential Protection (`IdentityManager.kt`, `DatabaseKeyManager.kt`, `SavedWifiStore.kt`, `GatewayConfig.kt`)
- **`IdentityManager`:** Stores a hardware-backed ECDSA keypair (`stratum_worker_identity_v1`, `SHA256withECDSA`) in `AndroidKeyStore`. Its Base64 public key and SHA-256 fingerprint authenticate `/api/devices/register` (preventing device identity hijacking) and sign uploaded model checkpoints.
- **`DatabaseKeyManager`:** Generates a cryptographically random 256-bit SQLCipher passphrase wrapped at rest by an `AndroidKeyStore` AES-256-GCM master key (`stratum_sqlcipher_master_key_v1`). Non-destructively migrates existing databases encrypted with the legacy `SHA-256(deviceId)` key via SQLCipher `changePassword()` (`PRAGMA rekey`) without losing persisted user data.
- **`SavedWifiStore` & `GatewayConfig`:** Protect saved Wi-Fi passphrases (`stratum_wifi_cred_key_v1`) and per-gateway device auth tokens (`stratum_gateway_token_key_v1`) using `AndroidKeyStore` AES-256-GCM. `android:allowBackup="false"` prevents KeyStore-bound encrypted artifacts from being restored onto devices lacking the hardware key.

---

## 9. Encrypted Local Persistence Layer (Room v2 + SQLCipher)

Database: `stratum.db` (Room `2.6.1`, **schema v2** with non-destructive `MIGRATION_1_2` and no destructive fallback), encrypted at rest using SQLCipher `4.5.4` (`SupportFactory` backed by `DatabaseKeyManager`'s `AndroidKeyStore`-protected 256-bit random key).

```mermaid
erDiagram
    sessions {
        TEXT id PK
        TEXT workerId
        INTEGER startTime
        INTEGER endTime
        REAL latitude
        REAL longitude
        TEXT locationName
        INTEGER imageCount
        INTEGER detectionCount
        INTEGER correctionCount
        TEXT notes
        INTEGER adapterVersion
        INTEGER exported
    }

    corrections {
        TEXT id PK
        TEXT sessionId FK
        TEXT imageUri
        TEXT originalBboxJson
        TEXT correctedBboxJson
        TEXT correctionType
        TEXT originalClass
        TEXT correctedClass
        REAL originalConfidence
        INTEGER timestamp
        TEXT workerId
        BLOB featureVector
        BLOB spatialFeatures
        INTEGER usedInTraining
        REAL latitude
        REAL longitude
    }

    checkpoints {
        TEXT id PK
        INTEGER version
        INTEGER timestamp
        TEXT sourceDeviceId
        INTEGER correctionCount
        REAL accuracyEstimate
        BLOB adapterWeights
        INTEGER isActive
        TEXT parentCheckpointId
    }

    sync_records {
        TEXT id PK
        TEXT peerDeviceId
        TEXT peerDeviceName
        TEXT direction
        TEXT checkpointId
        INTEGER checkpointVersion
        INTEGER timestamp
        INTEGER success
        INTEGER bytesTransferred
    }

    outbox_messages {
        TEXT id PK
        TEXT senderId
        TEXT senderName
        TEXT recipientId
        INTEGER timestampEpochMs
        TEXT messageType
        TEXT priority
        TEXT payloadJson
        REAL gpsLat
        REAL gpsLon
        INTEGER isLastKnownGps
        TEXT attachmentPath
        TEXT attachmentId
        TEXT attachmentSha256
        TEXT attachmentContentType
        INTEGER retryCount
        INTEGER maxRetries
        TEXT deliveryStatus
        INTEGER ackReceivedAt
        TEXT contentHash
        INTEGER nextAttemptEpochMs
    }

    sessions ||--o{ corrections : "groups"
    checkpoints ||--o{ sync_records : "transferred in"
```

---

## 10. Local Wi-Fi Gateway Server & Offline Supervisor Dashboard

Implemented in `server/app.py` (`FastAPI 3.1.0`, `GATEWAY_ID = "STRATUM-LOCAL-WIFI-GW"`, protocol `3.1`, Uvicorn on `0.0.0.0:8000`) backed by `server/stratum_rig_gateway.db` (WAL mode) and `server/gateway_storage/{attachments,checkpoints}`.

### 10.1 SQLite Tables (`stratum_rig_gateway.db`)
- `workers`: `worker_id` (PK), `name`, `role`, `device_id`, `last_seen_epoch_ms`, `last_lat`, `last_lon`, `status` (`LIVE`, `RECENT_SYNC`, `OFFLINE`).
- `devices`: `device_id` (PK), `worker_id`, `worker_name`, `device_name`, `public_key`, `key_fingerprint`, `token_hash` (SHA-256 per-device bearer token), `adapter_version`, `adapter_timestamp`, `last_seen_epoch_ms`, `status`.
- `messages`: `id` (PK), `sender_id`, `sender_name`, `recipient_id`, `timestamp_epoch_ms`, `message_type`, `priority`, `payload` (JSON), `delivery_status`, `content_hash`, `received_at_epoch_ms`.
- `message_deliveries`: per-recipient delivery ACK tracking (`message_id`, `recipient_device_id`, `acked_at_epoch_ms`).
- `attachments`: validated `.m4a`/media/report metadata (`attachment_id`, `uploader_device_id`, `recipient_id`, `filename`, `content_type`, `size_bytes`, `sha256`, `storage_path`).
- `checkpoints`: validated `.ckpt` model adapter checkpoints (`checkpoint_id`, `version`, `timestamp_epoch_ms`, `source_device_id`, `source_worker_id`, `correction_count`, `accuracy_estimate`, `size_bytes`, `sha256`, `signature_base64`, `storage_path`).
- `defect_reports`: `report_id` (PK), `inspector_id`, `machine_id`, `defect_category`, `confidence`, `severity`, `equipment_criticality`, `location_tag`, `worker_notes`, `image_uri`, `timestamp_epoch_ms`, `sync_status`, `received_at_epoch_ms`.
- `audit_logs`: `id` (PK autoincrement), `timestamp_epoch_ms`, `event_type`, `actor_id`, `details`.

### 10.2 REST Endpoints & Offline Web Console

| Method & Route | Purpose |
| :--- | :--- |
| `GET /api/health` | Returns `HEALTHY`, `gateway_id: "STRATUM-LOCAL-WIFI-GW"`, `protocol_version: "3.1"`, connected/registered device counts, and `latest_checkpoint_version` |
| `POST /api/devices/register` | Registers Android device with ECDSA public key/fingerprint (rejects hijack attempts with mismatched fingerprint), issues per-device `device_token` |
| `POST /api/devices/heartbeat` | Authenticated (`X-Device-Id`, `X-Device-Token`) heartbeat updating device `LIVE` status, display name, and `adapter_version` |
| `GET /api/devices` | Lists all registered Android devices with `LIVE` / `RECENT_SYNC` / `OFFLINE` status and `adapter_version` |
| `POST /api/sync/push` | Batch DTN ingestion. Deduplicates on `messages.id` & `content_hash` (`DUPLICATE_ACCEPTED`), extracts `DEFECT_REPORT` payloads into `defect_reports`, returns `acknowledgments[]` |
| `GET /api/sync/pull` | Returns unacknowledged broadcast (`GROUP_RIG_ALL`) and private DM messages for the authenticated worker (strict `403` isolation against querying another worker's private messages) |
| `POST /api/sync/ack` | Marks pulled message IDs delivered for the authenticated device |
| `POST /api/attachments/upload` | Multipart upload (`<= 10 MB`, strict extension/MIME/SHA-256 validation) for voice notes (`.m4a`), images, and reports |
| `GET /api/attachments/{attachment_id}` | Streams validated attachment bytes with `X-Content-SHA256` header (enforces recipient privacy isolation) |
| `GET /api/checkpoints/latest` | Returns metadata for the highest-version (tie-broken by newest timestamp) verified model checkpoint |
| `POST /api/checkpoints/upload` | Validates binary header (`CHECKPOINT_MAGIC`, version `1`, `(960, 128, 32, 4)` dims, `127,268` finite floats, SHA-256), resolves version/timestamp conflicts (`STALE_IGNORED` vs `ACCEPTED`), stores `.ckpt` file |
| `GET /api/checkpoints/{checkpoint_id}/download` | Streams verified `.ckpt` binary weights with `X-Checkpoint-SHA256`, version, and timestamp headers |
| `GET /api/dashboard/stats`, `/api/defects`, `/api/workers`, `/api/messages` | Live telemetry endpoints feeding the Supervisor Console (`status` computed dynamically from `last_seen_epoch_ms`; seeded sample workers carry `null` GPS instead of fabricated coordinates; `/api/messages` excludes private worker-to-worker DMs) |
| `GET /` | 100% offline, zero-CDN **Supervisor Command Console** (inline CSS + Vanilla JS auto-polling every 3s): KPI cards (`MODEL CP` version, connected devices, critical hazards, defects, DTN bundles), Machinery Defect Registry, DTN Message Stream (with inline audio playback), Critical SOS Monitor, Connected Android Devices (`Adapter vX`), **Model Checkpoint Hub**, Personnel Fleet, and simulated offline batch test button |

---

## 11. Android UI/UX Design System & Screen Map

### 11.1 Stitch "Swiss Dark Minimalist / Rugged Industrial Telemetry" Theme
- **Colors (`Color.kt`):** Pure OLED black `#000000`, surface `#0C0C0C`, panels `#121212` / `#181818`, hairline borders `#222222` / `#262626`, crisp white `#FFFFFF`, muted `#8E8E93`, functional status accents (`#10B981` green, `#34D399` emerald, `#F59E0B` amber, `#EF4444` red, `#06B6D4` cyan).
- **Geometry & Ergonomics (`DesignSystem.kt`):** Sharp `0dp–2dp` corners, monospace uppercase telemetry tags, gloved touch targets (`52dp` primary, `44dp` secondary, `>=8dp` spacing).
- **Navigation (`StratumBottomNav.kt`):** Persistent 6-column equal-width bottom bar (`HOME`, `INSPECT`, `LOGS`, `CHAT`, `ADAPT`, `SYNC`) with 1px vertical dividers, white active underline, and live badge counts.

### 11.2 All 7 Screens + Overlay (`AppNavigation.kt`)

| Route | Composable | Capabilities |
| :--- | :--- | :--- |
| `home` | `HomeScreen` | Brand monogram, pulsing `OFFLINE READY` pill, active distress alert banner, 3 core pillar cards (`01 INSPECT`, `02 ADAPT (EXP)`, `03 WI-FI SYNC`), live telemetry bar (`Adapter vX.0`, clickable `SESSIONS / EXPORT ↗` link to `SessionScreen`, Wi-Fi gateway state + queue count), primary `START INSPECTION` CTA |
| `camera` | `CameraScreen` + `CameraViewModel` | CameraX back-camera preview (`ImageCapture`), live gateway + real battery % + queue badge, center crosshairs, `BoundingBoxOverlay` (L-bracket reticles + `% CONF` tag), `SaliencyOverlay` toggle, Torch toggle, Inspect shutter, Draw Box, session/GPS header + inference latency, `Close` new-capture button, `VERIFY DEFECT` (posts structured report with real GPS), and `CORRECT (FP/FN)` trigger |
| *(Dialog)* | `CorrectionOverlay` | 4 triage modes (`RECLASSIFY`, `FALSE_POSITIVE`, `MISSED_DEFECT`, `ADJUST_BOUNDS`), touch-drag bbox drawing canvas, 10-category + custom defect picker, real unused-correction count, resolves active Room session + real GPS, inserts `CorrectionEntity`, triggers `ModelManager.adaptOnline()` for experimental adapter |
| `correction_history` | `CorrectionHistoryScreen` | Local training buffer (`X / 20` progress bar), filter chips (`ALL`, `PENDING`, `FP`, `FN`), accurate badges (`FALSE POSITIVE`, `MISSED DEFECT`, `RECLASSIFIED`, `BOUNDS ADJUST`), real GPS or session ID metadata, delete row, quick `ADAPT` jump |
| `training` | `TrainingScreen` | Explicit banner disclosing experimental adapter scope separate from primary 5-class detector, real `TRAIN ACC` and `CORRECTIONS (X NEW)` counts (zero fabricated recall/FP figures), `X / 20` buffer bar, `RETRAIN NOW` button (trains strictly on real logged corrections and syncs checkpoint if gateway live), checkpoint history with verified `ROLLBACK` |
| `sync` | `SyncScreen` | **Simple Wi-Fi Picker:** Connected Wi-Fi card (`SYNC NOW` + `DISCONNECT / CHANGE WI-FI`), **Previously Connected** networks list (in-range one-tap reconnect + Forget dialog), **Nearby Networks** live Wi-Fi scan list (signal bars, security lock, familiar password dialog), conditional Wi-Fi/Location enable prompts, **Open System Wi-Fi Settings** fallback, and optional top-bar **Sync Server** override dialog for shared routers |
| `chat` | `ChatScreen` | Keyboard-adaptive (`imePadding()`, hides bottom nav when typing) multi-device comms stream, `ALL DEVICES` broadcast or private DM selector, `BROADCAST` worker-in-danger SOS dialog (pre-filled with real GPS when available and real worker display name), voice note recording with live STT transcript & real `.m4a` playback, defect reference tagging, delivery status badges, clear chat |
| `session` | `SessionScreen` | Create/end sessions (with real GPS fix when available), view stats (images/detections/corrections), one-tap **Export PDF**, **Export CSV**, Android Share Sheet, and **Sync GW** direct Wi-Fi gateway upload |

---

## 12. Testing & Verification Ecosystem

| Suite | File(s) | What It Verifies |
| :--- | :--- | :--- |
| **Android JVM Unit Tests (10 files, 48 tests)** | `ModelAdapterTest.kt` (3) | Softmax sum-to-1 invariant, binary serialize/deserialize round-trip, SGD loss reduction & confidence increase |
| | `ModelVerificationRegressionTest.kt` (5) | 5-class canonical taxonomy alignment, `SeverityEngine` key normalization, risk tier scoring (`CRITICAL`/`HIGH`/`LOW`/`SOUND`), `REQUIRES_INSPECTION` threshold fallback, DTN `CRITICAL_SOS` preemption |
| | `ChatManagerTest.kt` (4) | Text, voice note, and safety broadcast `ChatMessage` creation and JSON round-trip |
| | `SyncConflictResolverTest.kt` (5) | Checkpoint conflict resolution matrix (higher version wins, timestamp tie-break, identical tie no-op) |
| | `CheckpointVerifierTest.kt` (9) | Binary header magic, SHA-256 integrity, truncated payload rejection, NaN & Infinity weight rejection, incompatible format version & class dimension rejection, conflict resolution |
| | `StoreAndForwardEngineTest.kt` (5) | Offline queueing & reconnect delivery, `CRITICAL_SOS` priority preemption, ID/hash deduplication, bounded exponential backoff retention without silent deletion, Room `MIGRATION_1_2` metadata |
| | `WifiGatewayTransportTest.kt` (3) | End-to-end loopback HTTP integration of `GatewayAddressValidator` (RFC1918 local-only HTTP enforcement), `/api/health`, device registration, 2-device chat relay + ACK, and `.m4a` voice attachment upload/download + SHA-256 |
| | `WifiNetworkUtilsTest.kt` (6) | SSID normalization, Open/OWE/WEP/WPA-WPA2/WPA2-WPA3/WPA3/EAP capability parsing, passphrase validation, little-endian DHCP gateway IPv4 decoding (`192.168.137.1`), dual-band scan deduplication, and Previous vs. Nearby partitioning |
| | `DropPhysicsEvaluatorTest.kt` (5) | Anti-false-positive verification: walking, pocket bumps, table set-downs, and torch gestures do NOT trigger SOS; genuine airborne drop + hard landing and violent crash DO trigger SOS |
| | `DatabaseKeyAndLocationTest.kt` (3) | 256-bit cryptographically random SQLCipher hex key generation, deterministic legacy SHA-256 migration digest, and `DeviceLocationSnapshot` formatting with zero fabricated coordinates |
| **Gateway Server Pytest Suite (10 tests)** | `server/test_gateway.py` | Health check, 2-device registration & hijack protection, broadcast/DM relay & cross-worker privacy isolation, SOS preemption, defect report sync, voice-note `.m4a` attachment SHA-256 & isolation, `.ckpt` checkpoint verification & conflict resolution, idempotent duplicate prevention, zero-CDN offline Supervisor Dashboard, private DM exclusion from `/api/messages`, and real GPS persistence |
| **Python E2E Platform Suite (8 tests)** | `scripts/test_stratum_platform.py` | 8 live tests: FastAPI health, offline queueing, authenticated device registration + delayed push + ACK, duplicate idempotency, SOS preemption, backoff ceilings, severity engine calculations, and deployed TFLite model integrity/inference (`37.63 ms` host CPU mean on native TFLite XNNPACK) |
| **Python ML Audit Suites** | `evaluate_final_models.py`, `tflite_numpy_runner.py`, `audit_and_optimize_models.py`, `final_model_verification_audit.py`, `execute_final_dataset_quality_audit.py`, `retrain_clean_model.py` | Clean 84-image val/test comparison across v1/v2/v3/deployed APK asset (`data/final_release_model_comparison.json`), FlatBuffer structural integrity, dHash/mirror leakage checks, and confusion matrices |

---

## 13. Build & Execution Commands

```powershell
# 1. Launch the Local Wi-Fi Gateway & Offline Supervisor Dashboard (http://0.0.0.0:8000)
python server/app.py

# 2. Run the Gateway Server automated test suite (10 tests)
python -m pytest server/test_gateway.py -p no:hypothesispytest -v

# 3. Run the 8-test Automated Platform Verification Suite (while server is running)
python scripts/test_stratum_platform.py

# 4. Run the Clean Dataset Model Evaluation Comparison (v1 vs v2 vs v3 vs deployed asset)
python scripts/evaluate_final_models.py

# 5. Run all Android JVM Unit Tests (48 tests)
.\gradlew.bat testDebugUnitTest

# 6. Compile & Build Android Debug APK (app/build/outputs/apk/debug/app-debug.apk)
.\gradlew.bat assembleDebug
```

---

## 14. Honest Engineering Scope, Security Boundaries & Remaining Limitations

All major issues from the pre-release audit (startup checkpoint deletion, `extractFeatures()` shape crash, hardcoded telemetry/GPS/`Pier 44`, legacy `SHA-256(deviceId)` SQLCipher key, private DMs in `/api/messages`, obsolete BLE files, `C:\project2` script paths, and `DropDetector` false-positive sensitivity) have been resolved in v1.0.0. The following honest engineering boundaries remain:

1. **Experimental Scope of `ModelAdapter` (Separate from Primary 5-Class Detector):**  
   `stratum_defect_detector.tflite` is a frozen 5-class classifier, whereas `ModelAdapter` is a 4-class MLP (`960 → 128 → 32 → 4`) operating on `backbone.tflite` embeddings and locked into the checkpoint wire format (`CheckpointVerifier` & `server/app.py`). Rather than faking integration or rewriting the model architecture, `ModelAdapter` is kept as an explicitly labelled **experimental** on-device adaptation module (`ADAPT (EXP)`), while human corrections are accurately logged to Room/SQLCipher with real sessions and GPS and train only on real user corrections. Unifying live primary inference with on-device adaptation would require a joint 5-class backbone+head redesign.
2. **Local Network Prototype Transport Security:**  
   Plaintext HTTP is permitted in `network_security_config.xml` for offline RFC1918 local Wi-Fi hotspots (and strictly blocked for public hosts in `GatewayAddressValidator` and `LocalNetworkTransport.openConnection()`). On a shared/untrusted LAN without HTTPS/TLS, traffic between phones and the laptop gateway is vulnerable to local passive eavesdropping; production deployment should terminate TLS with a pinned local CA or self-signed certificate. Furthermore, the local Supervisor Web Console (`GET /`, `/api/dashboard/stats`, `/api/defects`, `/api/workers`) is unauthenticated for ease of classroom/local-hotspot demo use (private worker-to-worker DMs and private attachments remain protected and excluded).
3. **Physical-Device Verification Status:**  
   Because no physical Android devices were connected via USB/ADB during the automated release build (`adb devices -l` empty), hardware-dependent workflows (live CameraX capture, physical phone-to-phone Wi-Fi hotspot relay, real Android Keystore SQLCipher migration on device, physical accelerometer drop testing, GPS satellite acquisition, and on-device mobile CPU/GPU TFLite latency) remain **NOT VERIFIED ON PHYSICAL HARDWARE** until tested on two physical Android phones following the demonstration guide in `README.md`.
4. **Visual NDT Disclaimer:**  
   Optical camera inspection detects surface defects only; sub-surface cracks and internal corrosion still require ultrasonic or radiographic NDT inspection.
