# Stratum

**Offline-First Edge AI Defect Inspection & Local Wi-Fi DTN Platform**

![Android](https://img.shields.io/badge/Android-API%2026--34-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-1.9.22-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)
![FastAPI](https://img.shields.io/badge/FastAPI-Gateway%20v3.1-009688?logo=fastapi&logoColor=white)
![TFLite](https://img.shields.io/badge/TensorFlow%20Lite-INT8%203.28%20MB-FF6F00?logo=tensorflow&logoColor=white)
![Python](https://img.shields.io/badge/Python-3.10%2B-3776AB?logo=python&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-yellow.svg)

Stratum is an offline-first industrial defect inspection, worker safety, and delay-tolerant local Wi-Fi communication platform built for connectivity-constrained environments—such as offshore rigs, ship compartments, bridges, refineries, and machinery rooms—where cloud and cellular access are unavailable.

> **Release:** `v1.0.0` (`versionCode = 2`) · **Application ID:** `com.stratum`  
> **Architecture Deep Dive:** [STRATUM_COMPLETE_ARCHITECTURE.md](STRATUM_COMPLETE_ARCHITECTURE.md) · **Hotspot Guide:** [WINDOWS_WIFI_SETUP.md](WINDOWS_WIFI_SETUP.md)

---

## Table of Contents

- [Features](#features)
- [System Architecture](#system-architecture)
- [Repository Structure](#repository-structure)
- [Prerequisites](#prerequisites)
- [Reproducing Locally](#reproducing-locally)
  - [1. Clone the Repository](#1-clone-the-repository)
  - [2. Run & Test the Local Wi-Fi Gateway](#2-run--test-the-local-wi-fi-gateway)
  - [3. Build & Test the Android App](#3-build--test-the-android-app)
  - [4. Two-Phone Local Wi-Fi Demonstration](#4-two-phone-local-wi-fi-demonstration)
  - [5. End-to-End Platform Verification](#5-end-to-end-platform-verification)
  - [6. Reproduce ML Model Evaluation & Retraining](#6-reproduce-ml-model-evaluation--retraining)
- [Deployed ML Model Performance](#deployed-ml-model-performance)
- [Gateway API Reference](#gateway-api-reference)
- [Security Architecture & Limitations](#security-architecture--limitations)
- [Documentation Index](#documentation-index)
- [Dataset Attribution](#dataset-attribution)
- [License](#license)

---

## Features

- **100% On-Device 5-Class Defect Detection** — Captures inspection images with CameraX and runs quantized **MobileNetV3-Large v2** (`3.28 MB`) locally via TensorFlow Lite with zero cloud dependency. Generates visual-signature bounding boxes, thermal saliency overlays, and deterministic risk scores via `SeverityEngine`.
- **Correction Logging & Experimental Adapter (`ADAPT (EXP)`)** — Lets inspectors log false positives (`FP`), missed defects (`FN`), reclassifications, and adjusted bounds linked to active Room/SQLCipher sessions and GPS coordinates. Includes an explicitly labelled experimental 4-class pure-Kotlin MLP adapter (`ModelAdapter`, using `backbone.tflite` 960-dim embeddings) supporting on-device retraining, persistent checkpoints, and verified rollback without modifying the frozen primary 5-class classifier.
- **Delay-Tolerant Local Wi-Fi Sync & Comms (Zero Internet)** — Connects Android phones directly over a private hotspot/LAN through a FastAPI gateway (`Phone A ↔ Laptop Gateway ↔ Phone B`). Built-in Wi-Fi picker (`SyncScreen`) shows **Nearby Networks** and **Previously Connected** networks with `AndroidKeyStore`-encrypted credentials and automatic DHCP gateway discovery (e.g. `192.168.137.1:8000`). Supports:
  - Broadcast and private worker-to-worker DM chat
  - `.m4a` voice-note attachments with SHA-256 verification
  - Structured defect report syncing and `CRITICAL_SOS` priority preemption
  - Persistent encrypted offline outbox (`outbox_messages`) with SHA-256 deduplication, bounded exponential backoff (`2s..300s` + jitter), automatic reconnect flush, and delivery ACKs
  - Verified model adapter checkpoint sync
- **Worker Safety & Compliance Exports** — Accelerometer drop/crash detection (`DropPhysicsEvaluator`, hardened against walking, pocket, and hand-tap false positives) triggers a cancellable 5-second Emergency SOS countdown. Sessions export to **A4 PDF** and **RFC-4180 CSV** reports via Android Share Sheet or direct gateway upload.
- **Zero-CDN Offline Supervisor Console** — Built-in web dashboard served directly from `GET /` on the FastAPI gateway with live device tracking, defect registry, message feed, and checkpoint status—requiring zero external internet assets.

---

## System Architecture

```mermaid
flowchart LR
    subgraph PhoneA["Android Phone A (com.stratum)"]
        CAM["CameraX + TFLite<br/>(MobileNetV3-Large v2)"]
        ADAPT["Experimental Adapter<br/>(ModelAdapter + backbone.tflite)"]
        DB["Room v2 + SQLCipher<br/>(Encrypted Outbox & Sessions)"]
        WIFI["Wi-Fi Picker &<br/>Store-and-Forward DTN"]
    end

    subgraph Laptop["Laptop / Local LAN (No Internet Required)"]
        GW["FastAPI Gateway v3.1<br/>(server/app.py :8000)"]
        GWDB[("SQLite +<br/>gateway_storage/")]
        UI["Offline Supervisor<br/>Web Console (GET /)"]
    end

    subgraph PhoneB["Android Phone B (com.stratum)"]
        PEER["Peer Sync, DMs,<br/>Voice Notes & SOS Alerts"]
    end

    CAM --> DB
    ADAPT --> DB
    DB <--> WIFI
    WIFI <-->|"HTTP REST (RFC1918 LAN)"| GW
    GW <--> GWDB
    GW --> UI
    GW <-->|"HTTP REST (RFC1918 LAN)"| PEER
```

---

## Repository Structure

```text
Stratum/
├── app/
│   ├── build.gradle.kts                      # Android app config (com.stratum, API 26–34)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/
│       │   │   ├── stratum_defect_detector.tflite   # Deployed 5-class INT8 model (3.28 MB)
│       │   │   ├── backbone.tflite                  # Feature extractor for experimental adapter (3.14 MB)
│       │   │   └── labels.txt                       # 5 defect class labels
│       │   ├── java/com/stratum/             # Kotlin + Jetpack Compose source
│       │   │   ├── alert/                    # Drop detection, SOS alerts, notifications, torch
│       │   │   ├── audio/                    # Voice note recording & playback (.m4a)
│       │   │   ├── chat/                     # Offline-first messaging & defect reports
│       │   │   ├── data/                     # Room v2 / SQLCipher database, DAOs, models, repos
│       │   │   ├── export/                   # A4 PDF & RFC-4180 CSV exporters
│       │   │   ├── location/                 # GPS metadata tracking
│       │   │   ├── ml/                       # TFLite engine, saliency, experimental MLP adapter
│       │   │   ├── navigation/               # Compose navigation graph
│       │   │   ├── security/                 # AndroidKeyStore ECDSA & DB key management
│       │   │   ├── severity/                 # Deterministic risk scoring engine
│       │   │   ├── sync/                     # Gateway sync & checkpoint verifier
│       │   │   ├── transport/                # Local Wi-Fi picker, DTN router & outbox engine
│       │   │   └── ui/                       # Home, Inspect, Logs, Chat, Adapt, Sync, Session screens
│       │   └── res/                          # Icons, theme, FileProvider & network security config
│       └── test/java/com/stratum/            # 10 JVM unit test classes (48 tests)
├── server/
│   ├── app.py                                # FastAPI Local Wi-Fi Gateway & Supervisor Console
│   ├── test_gateway.py                       # Pytest suite (10 backend integration tests)
│   └── requirements.txt                      # Minimal gateway & test dependencies
├── scripts/
│   ├── evaluate_final_models.py              # Reproducible pure-NumPy TFLite benchmark
│   ├── test_stratum_platform.py              # 8-test live end-to-end verification suite
│   ├── tflite_numpy_runner.py                # Zero-TF-dependency TFLite interpreter wrapper
│   ├── acquire_and_prepare_dataset.py        # Public dataset acquisition scripts
│   ├── train_and_export_tflite.py            # Model training & quantization pipeline
│   ├── retrain_clean_model.py                # Clean-split retraining pipeline (v3)
│   └── requirements.txt                      # Evaluation & verification dependencies
├── data/
│   ├── models/                               # Versioned TFLite builds (v1, v2, v3, fp16, fp32, int8)
│   ├── processed_v3_clean/                   # Audited zero-leakage split (676/84/84 images)
│   └── *.json                                # Evaluation & audit report artifacts
├── docs/                                     # PRD, agent build spec, research & system design
├── STRATUM_COMPLETE_ARCHITECTURE.md          # Full engineering & architecture reference
├── WINDOWS_WIFI_SETUP.md                     # Windows 11 hotspot & firewall walkthrough
├── final_dataset_quality_audit.{md,json}     # Dataset audit summary
├── final_model_evaluation_report.{md,json}   # Model evaluation summary
├── build.gradle.kts                          # Root Gradle build script
├── settings.gradle.kts                       # Root project settings ("Stratum")
└── gradlew / gradlew.bat                     # Gradle 8.4 wrapper
```

---

## Prerequisites

| Component | Requirement |
| :--- | :--- |
| **JDK** | Java 17 (e.g. Eclipse Temurin 17) |
| **Android SDK** | API 34 (`compileSdk = 34`, `minSdk = 26`, `targetSdk = 34`) via Android Studio or command-line tools |
| **Python** | Python 3.10+ (tested on 3.10.11) |
| **Devices** *(optional)* | 1–2 physical Android phones (API 26–34) with USB debugging or APK sideloading |
| **OS for Hotspot Demo** | Windows 10/11 laptop (or any local Wi-Fi router/AP without internet) |

---

## Reproducing Locally

### 1. Clone the Repository

```bash
git clone https://github.com/Kaushik-Ramanathan/Stratum.git
cd Stratum
```

### 2. Run & Test the Local Wi-Fi Gateway

Create a virtual environment (recommended) and install gateway dependencies:

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r server/requirements.txt
```

*(On macOS/Linux, activate with `source .venv/bin/activate`.)*

Run the automated backend test suite (10 integration tests):

```powershell
python -m pytest server/test_gateway.py -v
```

*(If your Python environment has `hypothesis` installed and triggers plugin conflicts, pass `-p no:hypothesispytest`.)*

Start the gateway server:

```powershell
python server/app.py
```

- Listens on `http://0.0.0.0:8000`
- Open the offline **Supervisor Console** at `http://127.0.0.1:8000`
- Health endpoint: `http://127.0.0.1:8000/api/health` (`gateway_id: "STRATUM-LOCAL-WIFI-GW"`, `protocol_version: "3.1"`)
- Optional environment variables:
  - `STRATUM_DB_PATH` — custom SQLite database path (default: `server/stratum_rig_gateway.db`)
  - `STRATUM_STORAGE_DIR` — custom attachments/checkpoints directory (default: `server/gateway_storage/`)

### 3. Build & Test the Android App

Ensure `ANDROID_HOME` is set—or create a `local.properties` file in the repository root pointing to your Android SDK:

```properties
sdk.dir=C:\\Users\\<YourUser>\\AppData\\Local\\Android\\Sdk
```

*(On macOS: `sdk.dir=/Users/<YourUser>/Library/Android/sdk`; on Linux: `sdk.dir=/home/<YourUser>/Android/Sdk`.)*

Run the JVM unit test suite (10 test classes, 48 tests):

```powershell
.\gradlew.bat testDebugUnitTest
```

Build the debug APK:

```powershell
.\gradlew.bat assembleDebug
```

Output APK location: `app/build/outputs/apk/debug/app-debug.apk`.  
*(On macOS/Linux, use `./gradlew testDebugUnitTest` and `./gradlew assembleDebug`.)*

Install on a connected Android device:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 4. Two-Phone Local Wi-Fi Demonstration

For detailed Windows 11 hotspot and firewall steps, see [WINDOWS_WIFI_SETUP.md](WINDOWS_WIFI_SETUP.md). Quick summary:

1. **Enable Hotspot:** Turn on **Windows Mobile Hotspot** (Settings → Network & internet → Mobile hotspot). No internet connection is needed.
2. **Allow Port 8000:** Open PowerShell as Administrator and allow inbound TCP port `8000` for your hotspot profile:
   ```powershell
   New-NetFirewallRule -DisplayName "Stratum Local Wi-Fi Gateway (TCP 8000)" `
     -Direction Inbound -Protocol TCP -LocalPort 8000 -Action Allow -Profile Private,Public
   ```
3. **Start Gateway:** Run `python server/app.py` and verify `http://192.168.137.1:8000/api/health` (confirm your adapter IP via `ipconfig`).
4. **Connect Both Phones:** Open **Stratum** on Phone A and Phone B, grant Camera, Microphone, Location, and Notification permissions, open the **SYNC** tab, and join the hotspot from **Nearby Networks**.
5. **Auto-Discovery:** Stratum binds sockets directly to the active Wi-Fi interface, probes the DHCP gateway IP on port `8000`, registers both phones, and shows them as `LIVE` in the Supervisor Console.
6. **Try Core Flows:**
   - **Offline Inspection:** Disconnect Wi-Fi, open **INSPECT**, capture an image, toggle **Saliency Heatmap**, tap **VERIFY DEFECT** (queues offline), or **CORRECT (FP/FN)**.
   - **Messaging & Voice Notes:** Open **CHAT** to send broadcasts, private DMs, and `.m4a` voice notes; reconnect Wi-Fi to watch automatic outbox flush and delivery ACKs.
   - **Emergency SOS:** Trigger a broadcast alert from **CHAT** → **BROADCAST** or test the drop-detection countdown cancel button.
   - **Reports:** Open **SESSIONS / EXPORT** from Home to generate and export **A4 PDF** and **CSV** reports.

### 5. End-to-End Platform Verification

With `python server/app.py` running in another terminal:

```powershell
pip install -r scripts/requirements.txt
python scripts/test_stratum_platform.py
```

Runs 8 checks covering gateway health, offline queueing, reconnect sync, idempotent deduplication, `CRITICAL_SOS` priority preemption, bounded exponential backoff, severity scoring, and TFLite defect inference. Set `STRATUM_GATEWAY_URL` if the gateway runs on a different host/port (default: `http://127.0.0.1:8000`).

### 6. Reproduce ML Model Evaluation & Retraining

Evaluate all versioned TFLite models (`v1_quantized`, `v2_quantized`, `v3_clean_quantized`, and the deployed app asset) on the audited clean split (`data/processed_v3_clean/{val,test}`) using the pure-NumPy runner (no TensorFlow installation required):

```powershell
pip install -r scripts/requirements.txt
python scripts/evaluate_final_models.py
```

To retrain models from scratch, uncomment the optional training packages in [scripts/requirements.txt](scripts/requirements.txt) and run the pipeline scripts in order:
1. `scripts/acquire_and_prepare_dataset.py` (or `acquire_and_prepare_expanded_dataset.py`)
2. `scripts/execute_final_dataset_quality_audit.py`
3. `scripts/train_and_export_tflite.py` / `scripts/targeted_model_improvement.py` / `scripts/retrain_clean_model.py`

---

## Deployed ML Model Performance

Evaluated on the audited, zero-leakage clean benchmark (`data/processed_v3_clean`: **676 train / 84 val / 84 test**, 0 cross-split exact overlaps) via `scripts/evaluate_final_models.py` (full output in [data/final_release_model_comparison.json](data/final_release_model_comparison.json)):

| Model | Size | Clean Val Acc (84) | Clean Test Acc (84) | Weighted F1 | Macro F1 | High-Conf Test Errors (`>= 0.65`) | Status |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| `v1_quantized` | 3.28 MB | 98.81% (83/84) | 96.43% (81/84) | 96.30% | 96.20% | 0 | Baseline |
| **`v2_quantized`** | **3.28 MB** | **98.81% (83/84)** | **98.81% (83/84)** | **98.81%** | **98.81%** | **0** | **Deployed (`SHA-256: d7534218...`)** |
| `v3_clean_quantized` | 3.28 MB | 98.81% (83/84) | 97.62% (82/84) | 97.58% | 97.48% | 1 (`71.56%`) | Staged alternative |

**Deployed Asset Spec (`app/src/main/assets/stratum_defect_detector.tflite`):**
- **Size:** `3,439,104` bytes (`3.28 MB`)
- **I/O:** Input `[1, 224, 224, 3]` `FLOAT32` `[0..255]` → Output `[1, 5]` `FLOAT32` Softmax
- **Host CPU Latency (XNNPACK, 30 runs):** `37.63 ms` mean *(on-device mobile latency should be measured on target hardware)*

| Class (`labels.txt`) | Support | Precision | Recall | F1 |
| :--- | :---: | :---: | :---: | :---: |
| `CORROSION_RUST` | 16 | 100.00% | 93.75% | 96.77% |
| `STRUCTURAL_CRACK` | 17 | 100.00% | 100.00% | 100.00% |
| `WELD_DEFECT` | 18 | 94.74% | 100.00% | 97.30% |
| `SURFACE_DAMAGE` | 15 | 100.00% | 100.00% | 100.00% |
| `SOUND_EQUIPMENT` | 18 | 100.00% | 100.00% | 100.00% |

*The single test error (`CORROSION_RUST` predicted as `WELD_DEFECT` at `45.05%` confidence) falls below the `0.65` autonomous threshold and is routed to `REQUIRES_INSPECTION`.*

---

## Gateway API Reference

| Method & Path | Purpose |
| :--- | :--- |
| `GET /` | Offline Supervisor Command Console (HTML, zero CDN) |
| `GET /api/health` | Gateway health, ID (`STRATUM-LOCAL-WIFI-GW`), protocol version (`3.1`) |
| `POST /api/devices/register` | Register device with identity & issue auth token |
| `POST /api/devices/heartbeat` | Update device liveness (`LIVE` / `RECENT_SYNC` / `OFFLINE`) |
| `GET /api/devices` | List registered devices and status |
| `POST /api/sync/push` | Ingest messages, SOS alerts, and defect reports (idempotent via UUID + SHA-256) |
| `GET /api/sync/pull` | Pull pending broadcasts and authenticated private DMs for a device |
| `POST /api/sync/ack` | Record receiver delivery acknowledgements |
| `POST /api/attachments/upload` | Upload validated voice notes, images, or PDF/CSV reports (max 10 MB) |
| `GET /api/attachments/{attachment_id}` | Retrieve authorized attachment |
| `GET /api/checkpoints/latest` | Fetch latest adapter checkpoint metadata |
| `POST /api/checkpoints/upload` | Upload verified binary adapter checkpoint (max 5 MB) |
| `GET /api/checkpoints/{checkpoint_id}/download` | Download verified adapter checkpoint |
| `GET /api/dashboard/stats` | Aggregated telemetry stats for console |
| `GET /api/defects` | Registry of synced defect reports |
| `GET /api/workers` | Worker directory & presence |
| `GET /api/messages` | Shared broadcast/console feed (excludes private worker-to-worker DMs) |

---

## Security Architecture & Limitations

- **Encrypted On-Device Storage:** `DatabaseKeyManager` generates a random 256-bit SQLCipher passphrase wrapped by `AndroidKeyStore` AES-256-GCM (`stratum_sqlcipher_master_key_v1`) with non-destructive legacy rekeying via `changePassword()`. `android:allowBackup="false"` is enforced.
- **Hardware-Backed Identity & Credentials:** `IdentityManager` signs device registration and checkpoints using `AndroidKeyStore` ECDSA (`SHA256withECDSA`). Saved Wi-Fi passphrases (`SavedWifiStore`) and gateway tokens (`GatewayConfig`) are encrypted with AES-256-GCM.
- **Private Message & Attachment Isolation:** `/api/sync/pull` and `/api/attachments/{id}` enforce per-device auth (`401`/`403`) on registered devices and private attachments; private DMs are excluded from `/api/messages`.
- **LAN-Only Cleartext Policy:** `GatewayAddressValidator` restricts plaintext `http://` strictly to RFC1918 private, link-local, or loopback addresses and rejects public hosts.
- **Known Prototype Limitations:**
  - Local hotspot traffic uses plaintext HTTP unless fronted by a local TLS reverse proxy.
  - The Supervisor Web Console (`GET /`) is unauthenticated on the local hotspot subnet.
  - On-device visual AI detects surface defects only and is **not** a certified NDT inspection tool.

---

## Documentation Index

- [STRATUM_COMPLETE_ARCHITECTURE.md](STRATUM_COMPLETE_ARCHITECTURE.md) — Complete system design, database schema, DTN protocol, and ML pipeline reference
- [WINDOWS_WIFI_SETUP.md](WINDOWS_WIFI_SETUP.md) — Step-by-step Windows 11 hotspot, firewall, and multi-device setup guide
- [docs/Stratum_PRD.md](docs/Stratum_PRD.md) — Product requirements document
- [docs/Stratum_AGENT_BUILD_SPEC.md](docs/Stratum_AGENT_BUILD_SPEC.md) — Build specification
- [docs/Stratum_RESEARCH_AND_SYSTEM_DESIGN.md](docs/Stratum_RESEARCH_AND_SYSTEM_DESIGN.md) — Research & system design notes
- [final_dataset_quality_audit.md](final_dataset_quality_audit.md) — Dataset cleaning & deduplication audit
- [final_model_evaluation_report.md](final_model_evaluation_report.md) — Clean model evaluation & readiness report

---

## Dataset Attribution

The training and evaluation benchmarks were constructed from public **CC BY 4.0** industrial defect datasets (see [scripts/acquire_and_prepare_dataset.py](scripts/acquire_and_prepare_dataset.py)):
- `LibreYOLO/corrosion-bi3q3` (Roboflow-100 Benchmark, CC BY 4.0)
- `avinashhm/The-Welding-Defect-Dataset` (CC BY 4.0)
- `khoaliamle/Corrosion_Rust` (CC BY 4.0)

---

## License

This project's source code is licensed under the [MIT License](LICENSE). Third-party dataset images under `data/processed_v3_clean/` remain subject to their original CC BY 4.0 licenses listed above.
