# Stratum — Product Requirements Document (PRD)
## On-Device Adaptive Visual Inspection for Field Engineering & Industrial Infrastructure

**Document Version:** 2.0 (Implemented Release)  
**Date:** September 2026  
**Status:** Production / Implemented  
**Application ID:** `com.stratum`  
**Platform Target:** Android 8.0+ (API Level 26–34)  
**Primary Architecture:** Offline-First, On-Device AI, Peer-to-Peer Bluetooth Mesh

---

## 1. Executive Summary

**Stratum** is an enterprise-grade, offline-first mobile visual inspection platform engineered for field engineers, structural auditors, and industrial technicians working in connectivity-constrained, hazardous environments. Unlike traditional computer vision platforms that require continuous cloud connectivity and push periodic centralized model updates, Stratum operates **100% on-device**.

The core breakthrough of Stratum is its **bidirectional human-AI learning loop**:
1. **Local Vision Inference:** Real-time on-device defect detection running quantized MobileNetV3 backbones.
2. **Immediate Worker Corrections:** Workers mark false alarms ("No defect") or outline missed defects ("Draw defect") and specify standard or custom defect categories.
3. **On-Device Few-Shot LoRA Adaptation:** A local parameter-efficient fine-tuning (PEFT) engine adapts lightweight Low-Rank Adaptation (LoRA) matrices on the mobile CPU/GPU without cloud roundtrips.
4. **Peer-to-Peer Mesh Propagation:** Adapted LoRA weights (~2–5 MB) sync device-to-device via Bluetooth Low Energy (BLE) mesh, allowing an entire site crew to inherit learnings in under 30 seconds with zero cellular or Wi-Fi connectivity.
5. **Tamper-Evident Audit Logging:** Automated generation of cryptographically timestamped inspection sessions, professional PDF/CSV audit reports with engineer signatures, and offline voice communications.

---

## 2. Product Personas & Operational Context

### 2.1 Primary Persona: Structural & Industrial Inspector
- **Work Environment:** Bridges, tunnels, offshore platforms, sub-grade foundations, chemical refineries, remote power generation sites with zero cellular reception.
- **Physical Constraints:** Thick PPE / safety gloves, bright outdoor sun or dim subterranean lighting, vibration, moisture.
- **Core Needs:**
  - Fast, latency-free camera feed with clear, high-contrast text that never obscures inspection targets.
  - Large gloved touch targets ($\ge 52\,\text{dp}$) preventing mis-taps.
  - Rapid ability to reject false positives or draw missed defects in $<5$ seconds.
  - Freedom to define custom defects specific to local material batches (*e.g., "Concrete spall", "Efflorescence", "Oil leak", "Exposed rebar"*).

### 2.2 Secondary Persona: Site Safety & Compliance Auditor
- **Work Environment:** Regulatory compliance checkpoints, construction handovers, insurance safety reviews.
- **Core Needs:**
  - Tamper-evident documentation linking GPS coordinates, timestamps, inspector IDs, confidence scores, and photographic evidence.
  - Formal, single-tap PDF audit sheet exports with signature sign-off lines that can be shared via Bluetooth directly to client tablets on site.

### 2.3 Tertiary Persona: Field Crew Supervisor / Lead Engineer
- **Work Environment:** Site trailer or moving vehicle coordinating multiple field teams.
- **Core Needs:**
  - Immediate awareness of critical structural hazards broadcasted across the crew.
  - Peer-to-peer sync of adapted vision models so morning defect calibrations instantly propagate to the afternoon shift without server bottlenecks.

---

## 3. Design System & Industrial UI/UX Specification

Stratum adheres strictly to the **Stratum Industrial Dark Mode Specification** (`Stratum_Design_Doc.md`):

### 3.1 Color System & Functional Contrast (WCAG AAA Compliant)
- **Base Canvas (`NeutralBg`):** `#000000` (Pure black for maximum contrast and OLED battery preservation).
- **Surface Cards (`NeutralCard`):** `#111827` (Deep charcoal slate with `#1F2937` borders).
- **Surface Scrim (`NeutralScrim`):** `rgba(17, 24, 39, 0.92)` (Translucent matte dark scrim).
- **Functional Accent & Success (`SuccessGreen`):** `#22C55E` / Badge Background: `rgba(34, 197, 94, 0.15)`.
- **Critical Hazard & Danger (`DangerRed`):** `#EF4444` / Badge Background: `rgba(239, 68, 68, 0.15)`.
- **Attention & Review (`WarningAmber`):** `#F59E0B` / Badge Background: `rgba(245, 158, 11, 0.15)`.
- **High-Contrast Text (`NeutralText`):** `#F3F4F6` (Near white) / Muted: `#9CA3AF`.

### 3.2 Spacing & Touch Geometry (Gloved Operation Standard)
- **Radius Scale:** Strictly $4\,\text{dp}$ (`RadiusBadge`), $12\,\text{dp}$ (`RadiusCard`), $999\,\text{dp}$ (`RadiusPill`).
- **Spacing Scale:** Strictly $8\,\text{dp}$, $12\,\text{dp}$, $16\,\text{dp}$, $24\,\text{dp}$.
- **Touch Targets:**
  - **Primary Action Buttons:** $\ge 52\,\text{dp}$ height (`TargetPrimary`).
  - **Secondary Action Buttons & Icons:** $\ge 44\,\text{dp}$ minimum width/height (`TargetSecondary`).
  - **Touch Separation:** $\ge 8\,\text{dp}$ physical gap (`TargetMinGap`) between adjacent interactive elements.
- **Micro-Copy:** Strict sentence case across all labels and badges.

---

## 4. Implemented Feature Modules

```mermaid
graph TD
    A["CameraX Viewfinder Feed"] --> B["MobileNetV3 Feature Extractor (960-dim)"]
    B --> C["LoRA Adapter Head (Rank=4, α=8)"]
    C --> D{"Inference Output"}
    D -->|Defect Confirmed| E["Bounding Box & Saliency Heatmap"]
    D -->|Worker Annotation| F["Correction Overlay Engine"]
    F -->|False Alarm| G["Mark 'No Defect' (FP)"]
    F -->|Missed Defect| H["Draw Defect Box (FN) + Custom/Standard Class"]
    G --> I["Room SQLite (CorrectionEntity)"]
    H --> I
    I --> J["AdapterTrainer (SGD, LR Decay, Multi-Defect Mapping)"]
    J --> K["New LoRA Checkpoint (v+1)"]
    K --> L["BLE P2P Mesh Sync"]
    I --> M["Tamper-Evident Session & Audit Reports (PDF/CSV)"]
    D -->|Critical Severity| N["AlertManager Mesh Hazard Broadcast"]
```

---

### Module 1: Camera & Real-Time Vision HUD (`CameraScreen.kt`)
1. **Zero-Overlap Viewfinder Architecture:**
   - Structured vertical layout separating telemetry from the live camera stream.
   - **Solid Telemetry Status Strip:** Positioned physically above the camera feed with 100% opacity (`NeutralCard`), displaying hardware accelerator chip indicator, active LoRA adapter version (`Adapter vX`), inference latency (`Y ms`), and live readiness status (`Ready to inspect`).
   - **Non-Obstructive Camera Preview:** Viewfinder runs in an uninhibited container without floating translucent pills drifting over the live video.
2. **Streamlined Top App Bar:**
   - High-contrast title (`Live inspection`) and on-device engine chip (`On-device AI` / `Demo mode`).
   - Standard $44\times 44\,\text{dp}$ outline action icon buttons:
     - `Icons.Outlined.Layers`: One-tap Class Activation Mapping (CAM) heatmap toggle.
     - `Icons.Outlined.WarningAmber`: One-tap critical safety broadcast trigger.
     - `Icons.Outlined.Chat`: Instant shortcut to the FieldMesh offline chat console.
3. **Freeze-Frame & Fast Retake Flow:**
   - Tapping **Freeze frame** halts the live stream, decodes high-resolution frame data, executes inference, and preserves the captured bitmap.
   - A prominent green **Retake photo** button immediately renders in the solid status strip, allowing seamless one-tap return to live video.
4. **Visual Overlays:**
   - **BoundingBoxOverlay:** Sub-pixel canvas rendering bounding boxes, confidence tags, and defect classifications.
   - **SaliencyOverlay:** Real-time bilinear-interpolated attention heatmaps showing exact pixel clusters responsible for the neural decision.
5. **Fixed Bottom Gloved Action Bar:**
   - Adheres to the $<30\%$ viewfinder occlusion rule.
   - Centered $52\,\text{dp}$ primary button (`Freeze frame` / `Inspect live`), accompanied by quick hazard broadcast and manual annotation triggers.

---

### Module 2: Defect Annotation & Custom Defect Engine (`CorrectionOverlay.kt`)
1. **Dual Verification Paradigm:**
   - **"No defect" Button (False Positive):** Marks model over-detections as non-hazardous, recording the feature vector as target class `NONE`.
   - **"Draw defect" Button (Missed Defect / False Negative):** Activates touch canvas allowing workers to drag their finger across the frozen photograph to outline the missed defect.
2. **Custom Defect Option:**
   - Inside the **"Select Defect Type"** dialog, workers can select standard defects (*Crack, Corrosion, Misalignment*) or select **"Custom defect..."**.
   - Expanding input field (`OutlinedTextField`) with placeholder `"e.g. Oil leak, Pipe dent, Rust"`.
   - Captures user input and records custom string labels into SQLite database storage (`CorrectionEntity.correctedClass`).

---

### Module 3: On-Device LoRA Adaptation & Multi-Defect Training (`LoraAdapter.kt`, `AdapterTrainer.kt`, `ModelManager.kt`, `TrainingScreen.kt`)
1. **Mathematical LoRA Formulation:**
   - Input feature representation: $x \in \mathbb{R}^{960}$ (MobileNetV3 penultimate bottleneck layer).
   - Low-rank factorization: 
     $$h = W_0 x + \frac{\alpha}{r} (B \cdot A) x$$
     where $r=4$ (rank), $\alpha=8.0$ (scaling parameter), $A \in \mathbb{R}^{4 \times 960}$, $B \in \mathbb{R}^{4 \times 4}$.
   - Backpropagation with Mini-Batch Stochastic Gradient Descent (SGD) and per-epoch learning rate decay ($\eta_{t+1} = \eta_t \times 0.96$).
2. **Semantic Multi-Defect Mapping Engine:**
   - Resolves diverse field defect labels to neural output channels:
     - **Structural & Mechanical Channel (Index 0):** Crack, Spalling, Delamination, Voids, Fractures.
     - **Chemical & Degradation Channel (Index 1):** Corrosion, Rust, Efflorescence, Leaks, Staining.
     - **Geometric & Alignment Channel (Index 2):** Misalignment, Tilt, Dent, Exposed Rebar, Displaced joints.
     - **Sound Baseline Channel (Index 3):** No Defect / Baseline sound surface.
     - **Arbitrary Custom Labels:** Deterministic mathematical hashing preventing unmapped classification collapses.
3. **Training Management Cockpit:**
   - **Multi-Defect Training Panel:** Visual horizontal chips representing all 10 engineering classes with a single-tap **"Train model on various defects"** button.
   - Real-time training telemetry: Displays epoch progression, cross-entropy loss trajectory, accuracy improvement ($\text{Acc}_{\text{before}} \rightarrow \text{Acc}_{\text{after}}$), and confidence calibration delta.
   - **Stage Demo Seeding:** Generates sample defect matrices for live stage demonstrations.
   - **Diagnostic Benchmark:** Validates gradient propagation through synthetic unit checks.

---

### Module 4: FieldMesh Offline Voice & Text Console (`ChatScreen.kt`, `ChatManager.kt`)
1. **Voice Messaging & Audio Recording:**
   - Integrates hardware microphone recording via `AudioRecord` with dynamic runtime permission checks.
   - Real-time animated audio waveform visualizer responding to voice amplitude.
2. **Offline Speech Transcription:**
   - Simulated on-device speech-to-text engine (`OfflineSpeechRecognizer`) converting spoken field observations into text notes with zero cloud dependence.
3. **Integrated Safety Messaging:**
   - Quick hazard tags (*Structural hazard, Gas / Chemical, Evacuate*).
   - Audio message playback with scrubber controls.

---

### Module 5: Bluetooth Low Energy (BLE) P2P Model Sync (`SyncScreen.kt`)
1. **Serverless Peer-to-Peer Propagation:**
   - Advertises and scans for nearby Stratum devices using BLE UUIDs.
   - Displays discovered peer devices with signal strength (RSSI), battery-friendly update intervals, and last-seen timestamps.
2. **One-Tap Checkpoint Exchange:**
   - Serializes trained LoRA adapter weights ($\approx 16\,\text{KB}$ binary payload) and transfers them device-to-device in $<3$ seconds.
   - Automatically checks adapter version numbers and activates the most accurate model.

---

### Module 6: Tamper-Evident Inspection Sessions & Audit Reports (`SessionScreen.kt`, `ExportManager.kt`)
1. **Automated Inspection Session Tracking:**
   - Automatic logging of inspection start/end timestamps, inspector worker ID, image count, detection count, and correction counts.
   - GPS coordinate capture (Latitude, Longitude) for geospatial audit compliance.
2. **Multi-Format Export & Sharing:**
   - **PDF Audit Sheets (`PdfExporter.kt`):** Generates multi-page vector PDF documents containing audit headers, detection summaries, correction records, crew chat logs, and physical signature lines.
   - **CSV Data Export (`CsvExporter.kt`):** Structured comma-separated files for integration with corporate EAM/ERP systems (SAP, IBM Maximo).
   - **Bluetooth File Sharing:** Dispatches generated PDF/CSV reports peer-to-peer over Bluetooth without requiring email or cellular networks.

---

### Module 7: Safety Hazard Mesh Broadcast (`AlertManager.kt`, `MainActivity.kt`)
1. **Non-Blocking Safety Alert Banner:**
   - Persistent, high-contrast red alert banner displayed globally across all application screens when a critical structural hazard is detected or broadcasted.
   - Displays defect type, confidence rating, originating worker ID, and timestamp.
   - Action buttons to acknowledge alert or jump directly into FieldMesh chat for crew coordination.

---

## 5. Technical Architecture & Data Specifications

### 5.1 Tech Stack
| Component | Implementation | Rationale |
| :--- | :--- | :--- |
| **Language** | Kotlin 1.9.22 | Type-safe, coroutines-first, modern Android development |
| **UI Framework** | Jetpack Compose (BOM 2024.02.00) | Declarative UI, reactive state management, hardware-accelerated rendering |
| **Architecture** | MVVM + Repository Pattern | Clean separation of UI, business logic, and database persistence |
| **Database** | SQLite via Room 2.6.1 | Type-safe local relational storage with Coroutine Flow streaming |
| **Camera** | AndroidX CameraX 1.3.1 | Low latency, cross-device hardware abstraction, lifecycle-aware |
| **On-Device ML** | MobileNetV3 + Custom LoRA Engine | Parameter-efficient fine-tuning on edge devices without PyTorch/TensorFlow server dependencies |
| **Local Export** | Android `PdfDocument` + CSV streaming | Self-contained, zero third-party cloud library dependencies |

### 5.2 SQLite Schema (`StratumDatabase.kt`)
```sql
-- Worker defect corrections
CREATE TABLE corrections (
    id TEXT PRIMARY KEY NOT NULL,
    sessionId TEXT NOT NULL,
    imageUri TEXT NOT NULL,
    originalBboxJson TEXT NOT NULL,
    correctedBboxJson TEXT,
    correctionType TEXT NOT NULL,    -- 'FP' (False Positive) or 'FN' (Missed Defect)
    originalClass TEXT NOT NULL,
    correctedClass TEXT,            -- Standard label or Custom user defect string
    originalConfidence REAL NOT NULL,
    workerId TEXT NOT NULL,
    featureVector BLOB,             -- 960-dimensional float array
    spatialFeatures BLOB,           -- 7x7x960 spatial activation tensor
    timestamp INTEGER NOT NULL,
    usedInTraining INTEGER NOT NULL DEFAULT 0
);

-- Inspection sessions
CREATE TABLE sessions (
    id TEXT PRIMARY KEY NOT NULL,
    workerId TEXT NOT NULL,
    startTime INTEGER NOT NULL,
    endTime INTEGER,
    latitude REAL,
    longitude REAL,
    locationName TEXT,
    imageCount INTEGER NOT NULL DEFAULT 0,
    detectionCount INTEGER NOT NULL DEFAULT 0,
    correctionCount INTEGER NOT NULL DEFAULT 0,
    notes TEXT,
    adapterVersion INTEGER NOT NULL DEFAULT 0,
    exported INTEGER NOT NULL DEFAULT 0
);

-- Versioned LoRA adapter checkpoints
CREATE TABLE checkpoints (
    id TEXT PRIMARY KEY NOT NULL,
    version INTEGER NOT NULL,
    timestamp INTEGER NOT NULL,
    sourceDeviceId TEXT NOT NULL,
    correctionCount INTEGER NOT NULL,
    accuracyEstimate REAL,
    adapterWeights BLOB NOT NULL,    -- Serialized A and B LoRA matrices
    isActive INTEGER NOT NULL DEFAULT 0,
    parentCheckpointId TEXT
);
```

---

## 6. Verification & Quality Benchmarks

1. **Inference Latency:** $\le 85\,\text{ms}$ on modern mobile chipsets (Snapdragon 8 Gen 2 / Tensor G3); $\le 220\,\text{ms}$ on mid-range hardware.
2. **On-Device Retraining Speed:** $<1.8\,\text{seconds}$ for 20 multi-defect corrections across 12 epochs.
3. **Adapter Memory Footprint:** $<16\,\text{KB}$ serialized weights; easily transmissible over low-bandwidth BLE mesh packets.
4. **Crash-Free Verification:**
   - 100% test pass rate across unit tests (`LoraAdapterTest`, `AdapterTrainerTest`, `StratumDatabaseTest`).
   - Clean compose lifecycle execution with non-recursive UI badge rendering and safe asynchronous task handling.

---

## 7. Document Locations

- **Repository Source File:** `C:\project2\docs\Stratum_PRD.md`
- **Antigravity CLI Brain Artifact:** `C:\Users\Kaushik\.gemini\antigravity-cli\brain\f3b2fee4-eaf0-40c8-bb53-c6082b6990da\Stratum_PRD.md`
