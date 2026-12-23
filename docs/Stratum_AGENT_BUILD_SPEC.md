# Stratum — Agent Build Spec
> Derived from Stratum_PRD.md. This file is written for a coding agent (Claude Code, Cursor, etc.), not for human judges. Drop this file directly into the agent's working directory or paste it as the first message. Keep Stratum_PRD.md alongside it for narrative context if the agent needs to justify design decisions.

## 0. Read Order
1. This file first — it defines scope, stack, and task order.
2. `Stratum_PRD.md` — only if you need justification for a design decision (personas, societal impact, why a feature exists). Do not implement anything from the PRD that contradicts the scope lock in Section 1 below.

## 1. Scope Lock (Hackathon MVP — do not exceed)
Build ONLY the six MVP features below. Everything under "Post-MVP" and "Months 4-6" in the PRD is explicitly OUT OF SCOPE — do not scaffold, stub, or partially implement it.

- On-device inference (real-time camera → defect detection)
- Worker correction UI (FP/FN tap-to-correct)
- On-device model adaptation (LoRA adapter retraining)
- Explainability overlay (saliency map)
- Offline peer-to-peer sync (BLE/WiFi Direct checkpoint sharing)
- Inspection session export (PDF/CSV)

Non-goals (do not build): real-time video streaming, 3D reconstruction, general chat/assistant features, any cloud-first data path, autonomous remediation.

## 2. Target Platform & Stack (pinned choices — do not substitute without flagging)
| Layer | Choice | Notes |
|---|---|---|
| App framework | React Native | Cross-platform for hackathon speed. If agent strongly prefers native Swift/Kotlin for GPU/BLE access, flag the tradeoff before switching — don't switch silently. |
| ML runtime | TensorFlow Lite + GPU Delegate | Metal (iOS), OpenGL/Vulkan (Android) |
| Vision model | MobileNetV3 (INT8 quantized), frozen backbone | Pre-trained; do not retrain the backbone itself |
| Adaptation | LoRA adapter layers on top of frozen backbone (~2–5MB) | This is the ONLY trainable component |
| Local storage | SQLite + SQLCipher (encryption at rest) | Corrections, sessions, checkpoints |
| P2P networking | BLE (Core Bluetooth / Android Bluetooth API), WiFi Direct / Multipeer Connectivity | TLS over BLE for sync |
| Cloud (optional, non-blocking) | Firebase or equivalent | Analytics/metadata only — must be opt-in and must not be a dependency for any core-loop feature to function |

If any pinned choice is infeasible in the actual build environment, stop and report the blocker rather than silently substituting a different stack.

## 3. Suggested Project Structure
```
/app
  /inference        — camera capture, TFLite inference wrapper, bounding-box rendering
  /correction        — tap-to-correct overlay UI, FP/FN capture, local storage writes
  /adaptation         — on-device retraining trigger, LoRA fine-tune loop, checkpoint versioning
  /explainability     — saliency/attention map generation + overlay rendering
  /sync               — BLE/WiFi Direct discovery, checkpoint transfer, conflict resolution
  /session            — session metadata capture, PDF/CSV export
  /storage            — SQLite schema, SQLCipher setup, migrations
/models
  backbone.tflite      — frozen MobileNetV3
  adapter_base.tflite  — initial LoRA adapter weights
/docs
  Stratum_PRD.md
  Stratum_AGENT_BUILD_SPEC.md   (this file)
```
Agent may deviate from folder names but should keep the six features cleanly separated — do not entangle correction-capture logic with retraining logic in one module, since they run on different triggers/schedules.

## 4. Build Order (sequential — each task should be demoable before starting the next)

### Task 1 — On-device inference
**Build:** Camera feed → TFLite inference → bounding boxes + confidence + class label rendered on screen.
**Done when:**
- Runs at <500ms per frame on a mid-tier test device/emulator.
- No network call occurs during inference (verify by running in airplane mode).
- Confidence score is visibly rendered per detection.

### Task 2 — Worker correction UI
**Build:** Tap-to-mark FP (false positive) or FN (false negative) on a detection; for FN, allow drawing a bounding box for the missed defect.
**Done when:**
- A correction survives app restart (persisted to SQLite).
- Tap-to-save completes in <100ms (no visible lag).
- A correction history view shows at least 20 stored corrections without performance degradation.

### Task 3 — On-device model adaptation
**Build:** Retraining trigger (every 4 hours OR on-demand OR when ≥10 corrections accumulate) that fine-tunes only the LoRA adapter layers using stored corrections.
**Done when:**
- Retraining does not block the inference UI (must run async/background).
- Retraining of 50 corrections completes in <5 minutes on target hardware.
- The updated checkpoint is loaded automatically on next inference session without a manual reload step.
- Battery/measured resource overhead is logged so it can be checked against the <5%/24h target — even a rough instrumented log is acceptable for hackathon scope.

### Task 4 — Explainability overlay
**Build:** Saliency/attention map rendered over the camera frame showing which region drove the detection decision.
**Done when:**
- Overlay renders in <200ms after a detection.
- Visually distinguishable difference between a true-positive hotspot (aligned with the actual visual defect) and a false-positive hotspot (visibly not aligned) — this is the actual demo moment, prioritize making this difference legible on screen, not just technically present.

### Task 5 — Offline peer-to-peer sync
**Build:** Two devices on the same local network/BLE range discover each other and exchange the trained adapter checkpoint (not raw images, not raw corrections).
**Done when:**
- Sync completes in <30 seconds over BLE between two physical/emulated devices.
- Conflict resolution rule (latest timestamp wins for the checkpoint) is implemented and does not crash on simultaneous sync attempts.
- Each device retains its own correction log even after adopting a peer's checkpoint.
- Works with zero internet/cloud connectivity present — test in airplane mode with only BLE/WiFi Direct active.

### Task 6 — Session export
**Build:** Session metadata (GPS, timestamp, worker ID, image count, detections, corrections) exportable as PDF or CSV.
**Done when:**
- Export completes in <10 seconds.
- Exported file includes geolocation, defect locations, and worker notes.
- Timestamps and worker ID fields are not editable post-export (basic audit-trail integrity for the demo).

## 5. Definition of Done (whole build)
Do not consider the build demo-ready until ALL of the following are true simultaneously, not just each task individually:
- [ ] App runs end-to-end (camera → detection → correction → retrain → improved inference) with zero network calls at any point.
- [ ] Two devices can demonstrate peer sync live, in airplane mode.
- [ ] A visible, on-screen before/after shows the model's accuracy or confidence changing after corrections are applied (this is the single most important demo beat — do not deprioritize it in favor of polish elsewhere).
- [ ] Session export produces a real file, not a placeholder/mock.

## 6. Explicit Instruction to the Agent
Prioritize the before/after model-improvement demo (Task 3's visible effect) and the offline peer sync (Task 5) above UI polish. These two are the mechanisms that make this PRD's uniqueness claim real — a good-looking app that skips them is not a successful build of this spec.
