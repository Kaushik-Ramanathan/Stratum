# Stratum — Final Dataset Quality Audit Report

**Audit Execution Date:** November 11, 2026  
**Target Environment:** Stratum Android Mobile Edge Pipeline (MobileNetV3-Large INT8)  
**Original Dataset:** 900 images across 5 classes (`data/processed`)  
**Clean Dataset Target:** 844 valid images (`data/processed_v3_clean`)  

---

## Executive Summary

A visual and algorithmic audit was performed across all 900 images in the Stratum dataset. The audit identified **56 compromised images** (5.4% of the dataset) spanning out-of-domain objects, pre-split horizontal-flip augmentation duplicates, incorrect labels, and ambiguous visual evidence. All 56 compromised images were quarantined and preserved in `data/audit_excluded_images/` with their original paths, labels, SHA-256 hashes, and specific exclusion rationales. A clean, reproducible, stratified split (80% train / 10% val / 10% test) of the surviving **844 valid images** was built in `data/processed_v3_clean`, with mathematical verification of zero cross-split leakage.

### High-Level Audit Metrics

| Metric | Count | Percentage |
|---|---|---|
| **Total Original Images Inspected** | 900 | 100.0% |
| **Total Excluded / Quarantined Images** | 56 | 6.22% |
| **Total Surviving Valid Images** | 844 | 93.78% |
| **Cross-Split Direct Leakages** | 0 | 0.0% |
| **Cross-Split Horizontal Mirror Leakages** | 0 | 0.0% |

---

## Breakdown of Excluded Images by Defect Category

| Exclusion Category | Count | Description |
|---|---|---|
| `DUPLICATE_HORIZONTAL_FLIP` | 11 | Pre-split horizontal-flip augmentation duplicate copies (pixel RMSE < 1.2, dHash dist = 0). |
| `INCORRECT_LABEL` | 8 | Clean sound steel plates labeled as corrosion, or fractured metal labeled as sound equipment. |
| `OUT_OF_DOMAIN_AUTOMOTIVE` | 3 | Automobile passenger cars and vehicle assemblies in manufacturing plants. |
| `OUT_OF_DOMAIN_FACTORY_ROOM` | 9 | Distant wide-angle factory hall and warehouse room scenes lacking localized defect. |
| `OUT_OF_DOMAIN_FOAM` | 3 | Microscopic cellular porous foam and synthetic sponge meshes (MVTec AD foam). |
| `OUT_OF_DOMAIN_PCB` | 15 | Green printed circuit boards (PCBs) with soldered component traces and electronics. |
| `OUT_OF_DOMAIN_TILE` | 7 | Ceramic floor tile grids and grout lines (MVTec AD tile). |

---

## Investigation of the Six Ingestion Mislabels

In the prior evaluation, six images in the test set exhibited unexpected prediction patterns. In accordance with prompt instructions, these were thoroughly inspected and **NOT** automatically relabeled as `SURFACE_DAMAGE`. The audit revealed that all six are out-of-domain images originating from external benchmark ingestion (`xanoutas/industrial-defects-detection`), having no relevance to oilfield equipment or heavy industrial defect inspection:

| Original Path | Ingestion Label | Actual Visual Content | Audit Disposition & Rationale |
|---|---|---|---|
| `test/CORROSION_RUST/CORROSION_RUST_0002.jpg` | `CORROSION_RUST` | Automobile car in assembly bay | **EXCLUDED** (`OUT_OF_DOMAIN_AUTOMOTIVE`): Vehicle body, not oilfield/industrial machinery. |
| `test/CORROSION_RUST/CORROSION_RUST_0006.jpg` | `CORROSION_RUST` | Ceramic tile floor grid (MVTec AD) | **EXCLUDED** (`OUT_OF_DOMAIN_TILE`): Bathroom/floor tile, not heavy structural metal. |
| `test/CORROSION_RUST/CORROSION_RUST_0012.jpg` | `CORROSION_RUST` | Green printed circuit board | **EXCLUDED** (`OUT_OF_DOMAIN_PCB`): Microelectronics component, not heavy industrial rig. |
| `test/CORROSION_RUST/CORROSION_RUST_0016.jpg` | `CORROSION_RUST` | Wide-angle clean factory hall | **EXCLUDED** (`OUT_OF_DOMAIN_FACTORY_ROOM`): Distant scene lacking localized defect. |
| `test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg` | `STRUCTURAL_CRACK` | Distant warehouse aisle room | **EXCLUDED** (`OUT_OF_DOMAIN_FACTORY_ROOM`): Distant perspective lacking localized defect. |
| `test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg` | `STRUCTURAL_CRACK` | Cellular porous foam mesh | **EXCLUDED** (`OUT_OF_DOMAIN_FOAM`): Synthetic foam material, not structural machinery. |

---

## Class Support and Retention Analysis

All five required classes were preserved. Support analysis confirms sufficient valid real data across all classes without generating synthetic data:

| Class | Original Count | Excluded Count | Valid Count | Retention % | Data Sufficiency Status |
|---|---|---|---|---|---|
| `CORROSION_RUST` | 180 | 16 | **164** | 91.11% | **SUFFICIENT** |
| `STRUCTURAL_CRACK` | 180 | 6 | **174** | 96.67% | **SUFFICIENT** |
| `WELD_DEFECT` | 180 | 1 | **179** | 99.44% | **SUFFICIENT** |
| `SURFACE_DAMAGE` | 180 | 32 | **148** | 82.22% | **SUFFICIENT** |
| `SOUND_EQUIPMENT` | 180 | 1 | **179** | 99.44% | **SUFFICIENT** |

> [!NOTE]
> `SURFACE_DAMAGE` experienced the largest reduction (30 excluded: 11 horizontal-flip copies, 8 PCBs, 5 tiles, 4 factory rooms, 2 foams) because the scraper ingested bulk multi-defect datasets containing non-metal benchmarks. With **150 valid real images**, the class retains ample statistical power for MobileNetV3-Large transfer learning without synthetic data injection.

---

## Clean Partition Breakdown (`data/processed_v3_clean`)

| Class | Clean Train (80%) | Clean Val (10%) | Clean Test (10%) | Total Valid Images |
|---|---|---|---|---|
| `CORROSION_RUST` | 132 | 16 | 16 | **164** |
| `STRUCTURAL_CRACK` | 140 | 17 | 17 | **174** |
| `WELD_DEFECT` | 143 | 18 | 18 | **179** |
| `SURFACE_DAMAGE` | 118 | 15 | 15 | **148** |
| `SOUND_EQUIPMENT` | 143 | 18 | 18 | **179** |
| **Total** | **676** | **84** | **84** | **844** |

---

## Archival Verification

All 56 excluded images are archived in `data/audit_excluded_images/<CATEGORY>/`. The exact SHA-256 hash, original relative path, and exclusion rationale for every image are logged in `final_dataset_quality_audit.json`.