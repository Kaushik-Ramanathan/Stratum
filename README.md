# Stratum

**Offline-first Android platform for industrial defect inspection and local Wi-Fi communication.**

[![CI](https://github.com/Kaushik-Ramanathan/Stratum/actions/workflows/ci.yml/badge.svg)](https://github.com/Kaushik-Ramanathan/Stratum/actions/workflows/ci.yml)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.22-7F52FF?logo=kotlin&logoColor=white)](app/)
[![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?logo=android&logoColor=white)](app/)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Stratum combines on-device computer vision, inspection reporting and delay-tolerant messaging in environments where cellular service and cloud access may be unavailable, such as offshore facilities, ship compartments and industrial plants.

The Android app checks whether a photo resembles a supported inspection surface before running a five-class TensorFlow Lite classifier. It stores inspection records in an encrypted database and queues messages until it can reconnect to a local FastAPI gateway. A browser-based supervisor console brings together device presence, inspection reports and shared messages without requiring an internet connection.

## Features

| Capability | Implementation |
| --- | --- |
| On-device inspection | CameraX, quantized MobileNetV3-Large, confidence-based review, saliency overlays and deterministic severity scoring |
| Offline data storage | Room, SQLCipher and Android Keystore-backed credentials |
| Delay-tolerant communication | Persistent outbox, retry backoff, deduplication, delivery acknowledgements and SOS priority |
| Local collaboration | Wi-Fi gateway discovery, broadcast and private messages, voice notes and attachments |
| Inspection workflow | Correction history, GPS metadata where available, and PDF/CSV session exports |
| Supervisor console | FastAPI, SQLite and a dashboard served locally without external CDN assets |
| Experimental adaptation | Four-class on-device MLP adapter trained on frozen feature embeddings, with checkpoint sync and rollback |

## Model evaluation

Stratum uses a five-tag MobileNetV3-Large classifier and a spatial verifier. The training pipeline split 1,941 photos into 1,553 training and 388 test images. The verifier can ask for a closer photo or manual review when the predictions disagree.

| Android 14 emulator replay | Original v2 | Retrained v4 | v4 with verifier |
| --- | ---: | ---: | ---: |
| Correct tags across all 292 inspection images | 119 | 272 | 247 |
| Defects classified as sound | 97/211 | 2/211 | 0/211 |
| Sound images classified as defective | 34/81 | 12/81 | 7/81 |
| Unrelated photos rejected | 87/96 | 93/96 | 95/96 |

The current app assigned 258 tags, of which 247 were correct (95.74%). It requested manual review on 31 inspections and rejected three. Counting every inspection, 84.59% received the right tag. Both previously missed defects went to manual review.

A separate, harder set of 111 inspections yielded 62 correct tags with 28 reviews or rejections. Wide shots containing multiple welds remain difficult. Use close-ups of one area. These development results do not establish field accuracy or certify equipment condition.

[Training and limitations](docs/ML_AND_VERIFICATION.md) · [Current Android results](data/inspection_review_evaluation.json) · [Earlier comparison](data/inspection_v4_evaluation.json) · [Split manifest](data/inspection_v4.csv)

## Architecture

```mermaid
flowchart LR
    subgraph Android["Android inspection device"]
        Camera["CameraX + TFLite"]
        Storage[("Room + SQLCipher")]
        Outbox["Persistent outbox"]
        Camera --> Storage --> Outbox
    end
    subgraph Gateway["Local Wi-Fi / LAN gateway"]
        API["FastAPI"]
        DB[("SQLite + attachments")]
        Console["Supervisor console"]
        API <--> DB
        API --> Console
    end
    Outbox <-->|"HTTP / REST"| API
    API <-->|"Store and forward"| Peer["Peer Android device"]
```

**Technology stack:** Kotlin, Jetpack Compose, CameraX, TensorFlow Lite, Room, SQLCipher, Android Keystore, Python, FastAPI and SQLite.

## Getting started

Requirements: JDK 17, Android SDK 34 and Python 3.10 or later. Android Studio is recommended for running the app on an API 26+ device.

```bash
git clone https://github.com/Kaushik-Ramanathan/Stratum.git
cd Stratum
```

### 1. Start the local gateway

Create and activate a Python virtual environment.

```bash
python -m venv .venv
source .venv/bin/activate
```

On Windows PowerShell, activate with `.\.venv\Scripts\Activate.ps1`.

```bash
python -m pip install -r server/requirements.txt
python server/app.py
```

Open the [supervisor console](http://127.0.0.1:8000), [API documentation](http://127.0.0.1:8000/docs) or [health endpoint](http://127.0.0.1:8000/api/health). The gateway listens on port 8000.

### 2. Build and run the Android app

Open the repository in Android Studio, configure the Android SDK and run the app on a connected device. Alternatively, build with the Gradle wrapper.

```bash
bash gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows, run `.\gradlew.bat assembleDebug`.

### 3. Try the offline workflow

1. Connect a phone and the gateway computer to the same private Wi-Fi network or hotspot.
2. Open Stratum, start an inspection and capture a defect image.
3. Disconnect the phone from Wi-Fi and verify an inspection or queue a message.
4. Reconnect through the Sync screen and observe delivery on the gateway console.
5. Connect a second phone to try private chat, broadcast messages and voice notes.

**Save a report before ending a session.** On Home, expand a session to share a PDF or CSV. Confirming **End session** permanently deletes the local session and its corrections. Previously exported reports remain available.

See the [Windows hotspot and multi-device guide](WINDOWS_WIFI_SETUP.md) for network setup and troubleshooting.

## Testing

Run the gateway integration suite and Android JVM unit tests from the root.

```bash
python -m pytest server/test_gateway.py -q
bash gradlew testDebugUnitTest
```

On Windows, use `.\gradlew.bat testDebugUnitTest`.

For additional platform verification and model evaluation, see the [ML and verification guide](docs/ML_AND_VERIFICATION.md).

## Repository layout

```text
app/       Android application, embedded models, JVM and on-device tests
server/    FastAPI gateway, supervisor console and integration tests
scripts/   Dataset preparation, model training and evaluation utilities
data/      Model artifacts and evaluation reports
docs/      Engineering documentation and research notes
gradle/    Gradle wrapper
```

## Documentation

- [System architecture](STRATUM_COMPLETE_ARCHITECTURE.md) — component design, protocol, database and ML pipeline
- [Local Wi-Fi setup](WINDOWS_WIFI_SETUP.md) — hotspot configuration and two-device demonstration
- [ML and verification](docs/ML_AND_VERIFICATION.md) — evaluation, dependencies, data sources and limitations
- [Product requirements](docs/Stratum_PRD.md) · [Research and system design](docs/Stratum_RESEARCH_AND_SYSTEM_DESIGN.md)

## Deployment considerations

Stratum is a research and engineering prototype. The local gateway uses plaintext HTTP and its supervisor console is unauthenticated. Use a trusted private network with test data. On-device storage is encrypted and device credentials are protected through Android Keystore. Defect predictions and SOS features require human oversight and are not certified safety or inspection systems.

## License

The project source code is available under the [MIT License](LICENSE). Third-party datasets and assets are governed by their respective terms. See the [data sources](docs/ML_AND_VERIFICATION.md#data-sources) for attribution.
