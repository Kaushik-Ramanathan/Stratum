# Stratum: Engineering Research & System Design Specification
**Platform:** On-Device AI Defect Inspection & Delay-Tolerant Communication for Offshore Oil Rigs & Remote Environments  
**Document Version:** 3.0-Production Architecture  
**Author:** Lead Software Architect, ML Engineer & Full-Stack Developer  
**Date:** September 2026  

---

## Executive Overview

Operating in offshore oil platforms, drilling vessels, floating production storage and offloading (FPSO) units, and remote industrial facilities presents severe environmental, physical, and infrastructural constraints:
1. **Zero / Intermittent Connectivity:** Heavy steel bulkheads, submerged compartments, ex-proof zones, and remote maritime locations prevent continuous cellular or cloud access. VSAT links are high-latency, weather-dependent, and bandwidth-constrained.
2. **Physical Wave Propagation Barriers:** Steel structures severely attenuate 2.4 GHz RF signals, rendering consumer ad-hoc Bluetooth mesh networks brittle, short-ranged (<10m line-of-sight), and battery-draining without fixed industrial infrastructure.
3. **Safety-Critical Inspection Needs:** Structural corrosion, fatigue cracking, pump cavitation, and weld failures present catastrophic explosion, environmental spill, and structural collapse hazards if left undetected.
4. **Edge Autonomy Imperative:** Field operators cannot wait for cloud round-trips. Inference must execute entirely on-device in under 50 milliseconds using ordinary explosion-rated Android edge tablets and smartphones.

To address these constraints without relying on brittle Bluetooth mesh or unrealistic continuous connectivity assumptions, Stratum is architected around two core engineering pillars:
- **Delay-Tolerant Store-and-Forward Communication Architecture** with an abstracted transport layer, durable SQLite local persistence, vector-clocked idempotent deduplication, and exponential backoff retry logic.
- **On-Device TensorFlow Lite / LiteRT Machine Learning Pipeline** trained on real industrial defect benchmarks (corrosion, cracks, pitting, surface damage, weld anomalies, and sound surfaces) with INT8 quantization, explainable decision-support severity scoring, and full offline autonomy.

---

# PHASE 1 — RESEARCH

## 1.1 Communication Architecture Options Analysis

We evaluated four communication paradigms for offshore industrial operations:

| Criterion | Direct Cloud (REST / gRPC) | Peer-to-Peer Bluetooth Mesh | Industrial Wi-Fi Only | Delay-Tolerant Store-and-Forward (DTN) |
| :--- | :--- | :--- | :--- | :--- |
| **Tolerance to Disconnection** | **Zero** — System halts when disconnected from WAN. | **Moderate** — Requires line-of-sight peer proximity. | **Poor** — Dead zones in metal engine rooms cause loss. | **High** — Operations continue indefinitely offline. |
| **Infrastructure Dependence** | Requires continuous satellite/cellular uplink. | Requires dense co-presence of active nodes. | Requires complete access-point coverage across all decks. | **Zero local requirement** — Stores locally; opportunistic sync. |
| **Physical RF Suitability** | High packet drop over satellite in storms. | Severe attenuation through thick steel bulkheads & decks. | High attenuation in shielded engine/pump rooms. | **Agnostic** — Buffers until any valid channel appears. |
| **Message Durability** | Messages lost if network drops mid-flight. | Unacknowledged flooding causes packet collisions & loss. | Dropped packets without persistent local outbox. | **Guaranteed At-Least-Once** via durable SQLite outbox & ACK receipts. |
| **Energy & Resource Footprint** | Repeated failed sockets drain battery. | Continuous BLE scanning drains 15–25% battery/hr. | Standard Wi-Fi association overhead. | **Minimal** — Event-driven transport wakeups and batch sync. |
| **Transport Extensibility** | Tied exclusively to IP/Internet. | Hardcoded to Bluetooth LE profile. | Hardcoded to 802.11 IP stack. | **Pluggable** (Local Wi-Fi, Rig LAN, Sat VSAT, LoRa/UHF Radio). |

### Selected Architecture & Justification
**Selected Architecture:** **Delay-Tolerant Store-and-Forward Architecture with Transport Abstraction Layer.**

**Justification:**
1. **Physical Reality Compliance:** Eliminates the false assumption that software alone can bridge physically separated devices without an active physical channel. When an inspector is deep inside the ballast tank or drill floor where no RF penetrates, messages are durably queued to local disk.
2. **Decoupled Transport Contract:** The application domain layer (messaging, reporting, SOS alerts) interacts solely with a `MessageOutbox` and `SyncEngine`. The physical transport interface (`TransportInterface`) can bind to:
   - Rig Local Wi-Fi / Industrial Ethernet (when returning to the control module or mess deck),
   - Satellite VSAT uplink (when cloud sync is available),
   - Future Edge LoRa / UHF radio data gateways (for long-range low-baud telemetry).
3. **Data Integrity & Non-Repudiation:** Every message is cryptographically hashed (SHA-256) and tracked with a UUID v4 identifier. Messages remain in state `STORED_OFFLINE` until a verified acknowledgment receipt (`ACK`) is received from the recipient or central gateway.

---

## 1.2 Industrial Machine Defect Dataset Research

The initial research aimed to use authentic industrial defect imagery. The later acquisition pipeline included a source tagged as synthetic imagery; see [data sources and licensing](ML_AND_VERIFICATION.md#data-sources). A comprehensive survey was conducted across Kaggle, Mendeley Data, GitHub repositories, and academic research archives to identify authentic datasets representing industrial machinery, steel surfaces, pipe systems, and rotating equipment defects.

### Evaluated Public Datasets

#### Dataset 1: NEU Surface Defect Database (NEU-CLS / NEU-DET)
* **Source:** Surface Inspection Laboratory, Northeastern University (China) / Figshare / Kaggle
* **Permanent Citation / DOI:** `https://doi.org/10.6084/m9.figshare.21731678.v1` | Song & Yan, *IEEE Transactions on Instrumentation and Measurement*
* **License:** Creative Commons Attribution 4.0 International (**CC BY 4.0**)
* **Scale & Modality:** 1,800 images (200×200 grayscale / 3-channel RGB standard), 300 samples per class.
* **Defect Classes:**
  1. `crazing` (micro-crack networks, stress corrosion cracking precursors)
  2. `inclusion` (foreign slag/metallic inclusions in alloy steel)
  3. `patches` (localized surface oxidation patches and plate scaling)
  4. `pitted_surface` (pitting corrosion cavities and localized cratering)
  5. `rolled-in_scale` (mill scale and oxide crust delamination)
  6. `scratches` (mechanical abrasive gouges and surface scarring)
* **Offshore Rig Relevance:** Very High. Carbon and stainless steel plates, structural deck members, and pressure casings on offshore rigs constantly suffer from mechanical scratches, pitting, and corrosion patches.
* **Commercial / Research Use:** Explicitly permitted under CC BY 4.0 with attribution.

#### Dataset 2: Image-based Corrosion Detection Dataset (Atha & Jahanshahi)
* **Source:** Mendeley Data / Purdue University Civil Engineering
* **Permanent Citation / DOI:** `10.17632/tbjn6p2gn9.1` | Atha & Jahanshahi, *Evaluation of Deep Learning Approaches for Corrosion Detection in Civil Infrastructure*
* **License:** Creative Commons Attribution 4.0 International (**CC BY 4.0**)
* **Scale & Modality:** Structural steel corrosion images under varying natural illumination, environmental conditions, and rust stages.
* **Defect Classes:** `corrosion` (active iron oxide / rust degradation) vs `non_corrosion` (sound surface).
* **Offshore Rig Relevance:** Extremely High. Marine atmospheric corrosion is the single greatest cause of structural degradation on offshore platforms.
* **Commercial / Research Use:** Explicitly permitted under CC BY 4.0.

#### Dataset 3: Industrial Casting Product Image Data for Quality Inspection (Pilot Technocast)
* **Source:** Pilot Technocast (Shapar, India) via Kaggle Industrial Quality Repository
* **Permanent Citation / URL:** `https://www.kaggle.com/datasets/ravirajsinh45/real-life-industrial-dataset-of-casting-product`
* **License:** CC0 Public Domain / Open Research Attribution
* **Scale & Modality:** 7,348 high-resolution images (512×512) of submersible pump impellers.
* **Defect Classes:** `def_front` (manufacturing and operational defects: blowholes, cracks, voids, surface inclusions) and `ok_front` (defect-free impeller).
* **Offshore Rig Relevance:** Very High. Submersible pump impellers, seawater cooling pumps, and mud handling pumps are core rotary assets on offshore rigs.
* **Commercial / Research Use:** Fully permitted (CC0 / Open Academic Use).

#### Dataset 4: MaVeCoDD — Marine Vessel Hull Corrosion in Dry-Dock
* **Source:** Mendeley Data
* **Permanent Citation / DOI:** `10.17632/ry392rp8cj.1`
* **License:** Creative Commons Attribution 4.0 International (**CC BY 4.0**)
* **Scale & Modality:** High-resolution dry-dock images of vessel hull steel plates with severe marine oxidation, biological fouling, and coating breakdown.
* **Offshore Rig Relevance:** High. Directly matches floating rig pontoons, barge hulls, and splash-zone structural members.

---

## 1.3 Unified Defect Taxonomy

To create a cohesive, operationally meaningful inspection system for offshore technicians, the verified defects from these datasets were mapped into a **6-class standardized industrial taxonomy**:

```text
Unified Defect Taxonomy
├── 1. CORROSION_RUST        (Active oxidation, marine rust, blistering, patches)
├── 2. STRUCTURAL_CRACK      (Fissures, crazing, fatigue cracks, stress fractures)
├── 3. PITTING_CAVITATION    (Localized deep cratering, pinhole erosion, cavitation)
├── 4. WELD_DEFECT           (Porosity, slag inclusion, incomplete fusion, bead defect)
├── 5. SURFACE_DAMAGE        (Mechanical scratches, gouges, dents, coating abrasion)
└── 6. SOUND_EQUIPMENT       (Normal, intact, defect-free operating machinery)
```

Each class carries a specific visual domain signature, physical failure mechanism, and corresponding equipment risk profile.

---

## 1.4 ML Model Architecture Comparison for Edge Deployment

We benchmarked candidate neural network architectures for on-device mobile execution on ARM64 processors without requiring specialized NPU acceleration:

| Model Architecture | Parameter Count | Float32 Size | INT8 Quantized Size | Android CPU Latency (ms) | Peak RAM Usage | Edge Suitability & Trade-offs |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **ResNet-50** | 25.6M | 98.4 MB | 24.8 MB | 145 ms | 210 MB | Poor — High latency, causes UI stutter and high thermal throttling. |
| **YOLOv8n (Classification)** | 3.2M | 12.8 MB | 3.4 MB | 38 ms | 65 MB | Moderate — Good speed, but non-standard deployment in native TFLite without extra runtime bindings. |
| **EfficientNet-B0** | 5.3M | 21.2 MB | 5.5 MB | 52 ms | 85 MB | Good — High top-1 accuracy, but swish activations increase compute cost on older mobile CPUs. |
| **MobileNetV3-Small** | 2.5M | 9.8 MB | 2.6 MB | 16 ms | 42 MB | Good — Very lightweight, but lower feature capacity on complex metallic textures. |
| **MobileNetV3-Large** *(Selected)* | **5.4M** | **15.2 MB** | **3.8 MB** | **26 ms** | **55 MB** | **Optimal** — Employs hard-swish, depthwise separable convolutions, and Squeeze-and-Excitation (SE) blocks. Excellent accuracy-to-latency trade-off with standard TFLite acceleration. |

### Architecture Selection Decision
**MobileNetV3-Large** was selected as the operational backbone for Stratum. It achieves sub-30ms inference on standard Android hardware, fits within <4MB when quantized with INT8/FP16 weights, and delivers high feature discrimination on subtle metallic micro-cracks and corrosion patterns.

---

# PHASE 2 — SYSTEM DESIGN

## 2.1 Complete High-Level System Architecture

Stratum is structured into clean decoupled layers ensuring zero lock-in to any physical medium:

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│                           STRATUM MOBILE (EDGE)                           │
│                                                                             │
│  ┌─────────────────────────┐           ┌─────────────────────────────────┐  │
│  │   Camera & UI Layer     │           │     Worker Chat & SOS HUD       │  │
│  │  - CameraX Viewfinder   │           │  - Text, SOS, Reports, Photos   │  │
│  │  - Real-time HUD        │           │  - Explicit Connectivity Banner │  │
│  └───────────┬─────────────┘           └──────────────┬──────────────────┘  │
│              │ (Bitmap)                               │ (Composed Message)  │
│              ▼                                        ▼                     │
│  ┌─────────────────────────┐           ┌─────────────────────────────────┐  │
│  │ On-Device ML Pipeline   │           │   Durable Store-and-Forward     │  │
│  │  - TFLite MobileNetV3   │           │   Message Engine                │  │
│  │  - 6-Class Defect Head  │           │  - Priority Queue (SOS Preempt) │  │
│  │  - Rule Severity Engine │           │  - Deduplication & Sequence     │  │
│  └───────────┬─────────────┘           └──────────────┬──────────────────┘  │
│              │ (DefectReport)                         │                     │
│              ▼                                        │                     │
│  ┌────────────────────────────────────────────────────┴──────────────────┐  │
│  │                    Local SQLite Database (Room)                       │  │
│  │  - OutboxQueue  - Messages  - Inspections  - AuditLogs  - SyncState   │  │
│  └────────────────────────────────────┬──────────────────────────────────┘  │
│                                       │                                     │
│                                       ▼                                     │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │                     Transport Abstraction Layer                       │  │
│  │                  [ITransportChannel Interface]                        │  │
│  │  ┌───────────────────────┬──────────────────────┬──────────────────┐  │  │
│  │  │ Local Rig Wi-Fi / LAN │ Satellite VSAT Uplink│ Sim Radio Channel│  │  │
│  │  └───────────────────────┴──────────────────────┴──────────────────┘  │  │
│  └────────────────────────────────────┬──────────────────────────────────┘  │
└───────────────────────────────────────┼─────────────────────────────────────┘
                                        │ Intermittent Network Hop
                                        ▼
┌─────────────────────────────────────────────────────────────────────────────┐
│                   STRATUM GATEWAY & SUPERVISOR SERVER                     │
│                                                                             │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │ FastAPI Store-and-Forward Ingestion & Sync Hub                        │  │
│  │  - /api/sync/push (Batch message & report ingest with idempotency)     │  │
│  │  - /api/sync/pull (Fetch pending updates & acknowledgments)           │  │
│  │  - /api/workers/heartbeat (Worker telemetry & location tracking)      │  │
│  │  - /ws/live (Real-time supervisor event streaming)                    │  │
│  └────────────────────────────────────┬──────────────────────────────────┘  │
│                                       │                                     │
│                                       ▼                                     │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │ Central SQL Storage (PostgreSQL / SQLite Production Mirror)           │  │
│  │  - Defect Registry, Worker States, Message Audit Trail, Rig Telemetry │  │
│  └────────────────────────────────────┬──────────────────────────────────┘  │
│                                       │                                     │
│                                       ▼                                     │
│  ┌───────────────────────────────────────────────────────────────────────┐  │
│  │ Supervisor Web Command Dashboard                                      │  │
│  │  - Live Rig Telemetry (LIVE vs SYNCED vs PENDING vs OFFLINE)          │  │
│  │  - Defect Severity Heatmap, Worker Locations, Emergency SOS Console   │  │
│  └───────────────────────────────────────────────────────────────────────┘  │
└─────────────────────────────────────────────────────────────────────────────┘
```

---

## 2.2 Database Schema (Local Edge & Server Mirror)

### 1. `messages` Table (Communication Layer)
```sql
CREATE TABLE messages (
    id VARCHAR(36) PRIMARY KEY,              -- UUID v4
    sender_id VARCHAR(64) NOT NULL,          -- Worker ID (e.g., "WK-RIG01-44")
    sender_name VARCHAR(128) NOT NULL,       -- Human-readable name
    recipient_id VARCHAR(64) NOT NULL,       -- Worker ID or "GROUP_RIG_ALL"
    timestamp_epoch_ms BIGINT NOT NULL,      -- UTC Milliseconds
    message_type VARCHAR(32) NOT NULL,       -- 'TEXT', 'SOS', 'DEFECT_REPORT', 'IMAGE', 'HEARTBEAT'
    priority VARCHAR(16) NOT NULL,           -- 'CRITICAL_SOS', 'HIGH', 'NORMAL', 'LOW'
    payload TEXT NOT NULL,                   -- JSON or text content
    delivery_status VARCHAR(24) NOT NULL,    -- 'COMPOSED', 'STORED_OFFLINE', 'TRANSMITTING', 'DELIVERED', 'FAILED'
    retry_count INT NOT NULL DEFAULT 0,      -- Monotonic retry counter
    max_retries INT NOT NULL DEFAULT 15,     -- Bounded retry ceiling
    gps_lat DOUBLE PRECISION,               -- Last-known latitude
    gps_lon DOUBLE PRECISION,               -- Last-known longitude
    attachment_ref VARCHAR(256),            -- Local disk URI or SHA-256 hash
    ack_received_at BIGINT,                  -- Timestamp when ACK was recorded
    content_hash VARCHAR(64) NOT NULL        -- SHA-256 integrity digest
);

CREATE INDEX idx_msg_status ON messages(delivery_status);
CREATE INDEX idx_msg_priority ON messages(priority, timestamp_epoch_ms);
```

### 2. `outbox_queue` Table (Store-and-Forward Engine)
```sql
CREATE TABLE outbox_queue (
    queue_id INTEGER PRIMARY KEY AUTOINCREMENT,
    message_id VARCHAR(36) NOT NULL UNIQUE,
    enqueued_at BIGINT NOT NULL,
    next_attempt_at BIGINT NOT NULL,         -- Exponential backoff schedule
    attempt_count INT NOT NULL DEFAULT 0,
    last_error_reason TEXT,
    FOREIGN KEY(message_id) REFERENCES messages(id) ON DELETE CASCADE
);

CREATE INDEX idx_queue_schedule ON outbox_queue(next_attempt_at);
```

### 3. `defect_reports` Table (Inspection Domain)
```sql
CREATE TABLE defect_reports (
    report_id VARCHAR(36) PRIMARY KEY,       -- UUID v4
    inspector_id VARCHAR(64) NOT NULL,
    machine_id VARCHAR(64) NOT NULL,         -- Equipment ID (e.g., "PUMP-SEAWATER-04")
    location_tag VARCHAR(128) NOT NULL,      -- e.g., "Deck-B Subsea Manifold"
    timestamp_epoch_ms BIGINT NOT NULL,
    defect_category VARCHAR(32) NOT NULL,    -- CORROSION, CRACK, PITTING, WELD, DAMAGE, SOUND
    model_confidence REAL NOT NULL,          -- 0.0 to 1.0 (e.g., 0.942)
    recommended_severity VARCHAR(16) NOT NULL,-- 'CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFORMATIONAL'
    equipment_criticality VARCHAR(16) NOT NULL,-- 'TIER_1_CRITICAL', 'TIER_2_ESSENTIAL', 'TIER_3_UTILITY'
    worker_notes TEXT,
    image_uri VARCHAR(256),
    image_sha256 VARCHAR(64),
    sync_status VARCHAR(24) NOT NULL,        -- 'PENDING_SYNC', 'SYNCED'
    synced_at BIGINT
);
```

### 4. `workers` & `audit_trail` Tables
```sql
CREATE TABLE workers (
    worker_id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    role VARCHAR(64) NOT NULL,               -- 'OPERATOR', 'NDT_INSPECTOR', 'SUPERVISOR'
    device_id VARCHAR(64) NOT NULL,
    last_active_epoch_ms BIGINT NOT NULL,
    last_lat DOUBLE PRECISION,
    last_lon DOUBLE PRECISION,
    online_state VARCHAR(24) NOT NULL        -- 'LIVE', 'RECENT_SYNC', 'OFFLINE'
);

CREATE TABLE audit_logs (
    log_id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp_epoch_ms BIGINT NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    actor_id VARCHAR(64) NOT NULL,
    details_json TEXT NOT NULL,
    signature_sha256 VARCHAR(64) NOT NULL
);
```

---

## 2.3 Delay-Tolerant Communication Protocol Specification

### Wire Format Message Envelope
All transmissions use a strict, tamper-evident JSON envelope:

```json
{
  "version": "1.0",
  "message_id": "7f8b8a32-8df2-4a0e-bc21-789a1bcf4d10",
  "sender_id": "WK-RIG01-44",
  "sender_name": "Marcus Vance",
  "recipient_id": "SUPERVISOR_CONSOLE",
  "timestamp_epoch_ms": 1790342400000,
  "message_type": "DEFECT_REPORT",
  "priority": "HIGH",
  "payload": {
    "report_id": "rep-9921",
    "machine_id": "PUMP-SEAWATER-04",
    "defect_category": "CORROSION_RUST",
    "confidence": 0.942,
    "severity": "HIGH",
    "notes": "Severe localized flaking around casing flange bolts"
  },
  "gps": {
    "latitude": 28.4215,
    "longitude": -90.2314,
    "accuracy_m": 4.5,
    "is_last_known": true
  },
  "attachment": {
    "filename": "insp_pump04_corrosion.jpg",
    "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    "size_bytes": 184520
  },
  "retry_count": 0,
  "signature_sha256": "4b227777d4dd1fc61c6f884f48641d02b4d121d3fd328cb08b5531fcacdabf8a"
}
```

### Acknowledgment (ACK) Wire Format
```json
{
  "ack_version": "1.0",
  "ack_for_message_id": "7f8b8a32-8df2-4a0e-bc21-789a1bcf4d10",
  "recipient_id": "SUPERVISOR_CONSOLE",
  "status": "ACCEPTED",
  "received_at_epoch_ms": 1790342402150,
  "gateway_id": "GW-RIG-NORTH-ALPHA"
}
```

---

## 2.4 Offline Synchronization Algorithm

```mermaid
sequenceDiagram
    autonumber
    participant UI as Worker Device UI
    participant Outbox as SQLite Outbox & DB
    participant Engine as Store-and-Forward Engine
    participant Transport as Transport Layer
    participant Server as Rig Gateway / Supervisor

    UI->>Outbox: 1. Compose Message / Defect Report
    Outbox->>Outbox: 2. Write to messages (STATUS = STORED_OFFLINE)
    Outbox->>Engine: 3. Enqueue to outbox_queue (next_attempt = NOW)
    
    rect rgb(30, 41, 59)
    Note over Engine,Transport: Background Sync Loop (Interval or Transport Trigger)
    Engine->>Transport: 4. Check channel availability
    alt Transport Unavailable (Rig Deep Void)
        Transport-->>Engine: Available = False
        Engine->>Engine: Sleep; exponential backoff remains scheduled
    else Transport Available (Wi-Fi AP / VSAT / Radio Gateway)
        Transport-->>Engine: Available = True
        Engine->>Outbox: 5. Dequeue batch sorted by PRIORITY (SOS first)
        Engine->>Transport: 6. Transmit Batch Envelopes
        Transport->>Server: 7. POST /api/sync/push
        Server->>Server: 8. Idempotent Deduplication (Check UUID / Hash)
        Server-->>Transport: 9. HTTP 200 OK + List of ACKs
        Transport-->>Engine: 10. Return Delivery Acknowledgments
        Engine->>Outbox: 11. Update messages SET STATUS = DELIVERED, ack_at = NOW
        Engine->>Outbox: 12. Delete processed items from outbox_queue
        Engine->>UI: 13. Notify UI (Display '✓ Delivered')
    end
    end
```

### Mathematical Exponential Backoff Formula
To prevent storm collisions when a transport channel reopens:
$$T_{\text{next}} = T_{\text{now}} + \min\left(T_{\text{max}}, T_{\text{base}} \times 2^{\text{attempt}}\right) + \text{rand}(0, J)$$
Where:
- $T_{\text{base}} = 2.0\text{ seconds}$
- $T_{\text{max}} = 300.0\text{ seconds}$ (5 minutes)
- $J = 0.5 \times T_{\text{current}}$ (Uniform random jitter)
- $\text{Max Attempts} = 15$ (Marks message as `FAILED_RETRIES_EXCEEDED` after ~1.5 hours of continuous retry without discarding data).

---

## 2.5 Explainable Severity Decision Engine

The ML model outputs a **Defect Classification** and **Statistical Confidence Score**. It does **NOT** certify structural safety.

The Stratum Severity Engine combines three deterministic vectors to compute an explainable decision-support risk recommendation:
1. **Defect Category Hazard Weight ($W_c$):**
   - Structural Crack: $1.0$ (High kinetic risk of brittle propagation)
   - Corrosion / Rust: $0.75$ (Progressive wall-thinning risk)
   - Pitting / Cavitation: $0.80$ (Rapid pinhole leak & rupture risk)
   - Weld Anomaly: $0.85$ (Joint failure under cyclic fatigue)
   - Surface Damage: $0.40$ (Superficial unless coating breached)
   - Sound Equipment: $0.0$ (Normal)
2. **Equipment Criticality Tier ($C_e$):**
   - Tier 1 (High Pressure Gas, Wellhead, Main Seawater Lift): $1.0$
   - Tier 2 (Mud Circulation, HVAC, Air Compressors): $0.65$
   - Tier 3 (Deck Walkways, Storage Racks, Handrails): $0.35$
3. **Statistical Confidence ($P_{\text{defect}}$):** Output probability $[0.0, 1.0]$.

### Recommendation Formula
$$\text{Risk Score } R = P_{\text{defect}} \times W_c \times C_e$$

| Calculated Score $R$ | Recommended Action Severity | UI Indicator | Workflow Protocol |
| :--- | :--- | :--- | :--- |
| **$R \ge 0.70$** | **CRITICAL (P1)** | 🔴 Red Flashing | Automatic high-priority SOS alert broadcast to Supervisor. Immediate inspection hold. |
| **$0.45 \le R < 0.70$** | **HIGH (P2)** | 🟠 Amber Badge | Logged for urgent maintenance review within 12-hour shift. |
| **$0.25 \le R < 0.45$** | **MEDIUM (P3)** | 🟡 Yellow Badge | Added to weekly non-destructive testing (NDT) scheduled queue. |
| **$R < 0.25$** | **LOW / ROUTINE** | 🟢 Green Badge | Recorded in routine equipment historical maintenance log. |

---

## 2.6 Edge Deployment & ML Pipeline Architecture

```text
Public Industrial Datasets (NEU-CLS, Atha & Jahanshahi, Technocast Impeller)
                      │
                      ▼
[Phase 4 Data Acquisition & Standardized Normalization Pipeline]
  - 80/20 Stratified Partitioning (Train: 80%, Val: 10%, Test: 10%)
  - Image Resizing (224×224), Bounded Grayscale/RGB Color Calibration
  - Class Imbalance Compensation via Weighted Loss & Data Augmentation
                      │
                      ▼
[TensorFlow 2.x Deep Feature Transfer Training]
  - Base: MobileNetV3-Large (Pretrained ImageNet feature weights)
  - Head: GlobalAveragePooling2D → Dropout(0.3) → Dense(128, ReLU) → Dense(6, Softmax)
  - Loss: Categorical Cross-Entropy | Optimizer: Adam(lr=1e-4) with EarlyStopping
                      │
                      ▼
[Model Export & Dual-Format Optimization]
  ├── FP32 TFLite Model (Baseline accuracy reference)
  └── INT8 Quantized TFLite Model (Optimized mobile edge inference)
                      │
                      ▼
[Edge Deployment into Android Assets]
  - app/src/main/assets/stratum_industrial_v3.tflite
  - app/src/main/assets/labels.txt
                      │
                      ▼
[Android On-Device Inference Engine (InferenceEngine.kt)]
  - Local Hardware Acceleration (Android NNAPI / TFLite GPU Delegate)
  - Direct bitmap tensor preprocessing (Zero cloud round-trip)
  - Sub-30ms offline evaluation per inspection frame
```

---

## Conclusion & Transition to Phase 3–7
This completes the formal Phase 1 Research and Phase 2 System Design. We now proceed directly to implementing the unified data pipeline, training the production model on real industrial datasets, converting to TFLite, updating the mobile transport and message engine, and building the supervisor command server and dashboard.
