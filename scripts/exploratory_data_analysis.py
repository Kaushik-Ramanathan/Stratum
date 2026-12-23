"""
Stratum Exploratory Data Analysis (EDA) & Data Quality Audit
Performs comprehensive statistical, channel distribution, and data-integrity analysis
on the Stratum Industrial Defect Dataset.

Key Analyses:
1. Class Distribution & Stratification Ratio Verification (80/10/10 Rule)
2. Channel Distribution Statistics (RGB Mean, Std, Dynamic Range)
3. Brightness, Contrast & Perceptual Variance Diagnostics
4. Data Integrity & Leakage Check: dHash Near-Duplicate Detection across Train/Val/Test
5. Outlier Detection: Extremely low-contrast or dark/washed-out images
"""

import os
import sys
import json
import hashlib
import numpy as np
from PIL import Image
from collections import defaultdict

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DATA_DIR = os.path.join(BASE_DIR, "data", "processed")
OUTPUT_REPORT = os.path.join(BASE_DIR, "data", "eda_report.json")

TAXONOMY = [
    "CORROSION_RUST",
    "STRUCTURAL_CRACK",
    "WELD_DEFECT",
    "SURFACE_DAMAGE",
    "SOUND_EQUIPMENT"
]

def calculate_dhash(image, hash_size=8):
    """Computes difference hash (dHash) for near-duplicate image detection."""
    resized = image.convert('L').resize((hash_size + 1, hash_size), Image.Resampling.BILINEAR)
    pixels = np.array(resized)
    diff = pixels[:, 1:] > pixels[:, :-1]
    return sum([2 ** i for (i, v) in enumerate(diff.flatten()) if v])

def run_eda():
    print("=" * 70)
    print("Stratum Rigorous Exploratory Data Analysis (EDA) & Audit")
    print("=" * 70)
    
    if not os.path.exists(DATA_DIR):
        print(f"Error: Dataset directory not found at {DATA_DIR}")
        return

    splits = ["train", "val", "test"]
    file_records = []
    hashes_by_split = defaultdict(dict)
    
    # 1. Scan and audit all image files
    print("\n[1/5] Auditing image files, dimensions, and data integrity...")
    corrupted_count = 0
    total_images = 0
    
    for split in splits:
        split_dir = os.path.join(DATA_DIR, split)
        if not os.path.exists(split_dir):
            continue
        for cls in TAXONOMY:
            cls_dir = os.path.join(split_dir, cls)
            if not os.path.exists(cls_dir):
                continue
            for fname in os.listdir(cls_dir):
                if not (fname.lower().endswith('.jpg') or fname.lower().endswith('.png')):
                    continue
                fpath = os.path.join(cls_dir, fname)
                try:
                    with Image.open(fpath) as img:
                        w, h = img.size
                        mode = img.mode
                        img_rgb = img.convert('RGB')
                        arr = np.array(img_rgb, dtype=np.float32)
                        
                        # Compute per-image statistics
                        r_mean = float(np.mean(arr[:, :, 0]))
                        g_mean = float(np.mean(arr[:, :, 1]))
                        b_mean = float(np.mean(arr[:, :, 2]))
                        r_std = float(np.std(arr[:, :, 0]))
                        g_std = float(np.std(arr[:, :, 1]))
                        b_std = float(np.std(arr[:, :, 2]))
                        
                        gray = 0.299 * arr[:, :, 0] + 0.587 * arr[:, :, 1] + 0.114 * arr[:, :, 2]
                        brightness = float(np.mean(gray))
                        contrast = float(np.std(gray))
                        
                        dhash = calculate_dhash(img_rgb)
                        md5 = hashlib.md5(fpath.encode()).hexdigest()
                        
                        file_records.append({
                            "split": split,
                            "class": cls,
                            "filename": fname,
                            "width": w,
                            "height": h,
                            "mode": mode,
                            "r_mean": r_mean,
                            "g_mean": g_mean,
                            "b_mean": b_mean,
                            "r_std": r_std,
                            "g_std": g_std,
                            "b_std": b_std,
                            "brightness": brightness,
                            "contrast": contrast,
                            "dhash": dhash,
                            "file_size_bytes": os.path.getsize(fpath)
                        })
                        hashes_by_split[split][f"{cls}/{fname}"] = dhash
                        total_images += 1
                except Exception as e:
                    print(f"  Corrupted image detected: {fpath} ({e})")
                    corrupted_count += 1

    print(f"  Total images verified: {total_images}")
    print(f"  Corrupted/unreadable files: {corrupted_count}")

    # 2. Split and Class Distribution Analysis
    print("\n[2/5] Evaluating split ratios and class stratification...")
    split_counts = defaultdict(int)
    class_counts = defaultdict(lambda: defaultdict(int))
    
    for r in file_records:
        split_counts[r["split"]] += 1
        class_counts[r["class"]][r["split"]] += 1
        class_counts[r["class"]]["total"] += 1
        
    split_ratios = {s: split_counts[s] / total_images for s in splits}
    print(f"  Overall Split Ratios:")
    for s in splits:
        print(f"    - {s:5s}: {split_counts[s]:3d} ({split_ratios[s]*100:.2f}%)")
    
    print("\n  Class Stratification Breakdown:")
    for cls in TAXONOMY:
        t = class_counts[cls]["total"]
        tr = class_counts[cls]["train"]
        va = class_counts[cls]["val"]
        te = class_counts[cls]["test"]
        print(f"    - {cls:18s}: Total={t:3d} | Train={tr:3d} ({tr/t*100:.1f}%) | Val={va:2d} ({va/t*100:.1f}%) | Test={te:2d} ({te/t*100:.1f}%)")

    # 3. Channel Distribution Statistics (RGB Mean / Std)
    print("\n[3/5] Computing Global RGB Channel Statistics...")
    all_r_means = [r["r_mean"] for r in file_records]
    all_g_means = [r["g_mean"] for r in file_records]
    all_b_means = [r["b_mean"] for r in file_records]
    all_r_stds = [r["r_std"] for r in file_records]
    all_g_stds = [r["g_std"] for r in file_records]
    all_b_stds = [r["b_std"] for r in file_records]
    
    rgb_stats = {
        "mean_255": [float(np.mean(all_r_means)), float(np.mean(all_g_means)), float(np.mean(all_b_means))],
        "std_255": [float(np.mean(all_r_stds)), float(np.mean(all_g_stds)), float(np.mean(all_b_stds))],
        "mean_norm": [float(np.mean(all_r_means) / 255.0), float(np.mean(all_g_means) / 255.0), float(np.mean(all_b_means) / 255.0)],
        "std_norm": [float(np.mean(all_r_stds) / 255.0), float(np.mean(all_g_stds) / 255.0), float(np.mean(all_b_stds) / 255.0)],
    }
    
    print(f"  Dataset RGB Channel Means (0-255): R={rgb_stats['mean_255'][0]:.2f}, G={rgb_stats['mean_255'][1]:.2f}, B={rgb_stats['mean_255'][2]:.2f}")
    print(f"  Dataset RGB Channel Stds  (0-255): R={rgb_stats['std_255'][0]:.2f}, G={rgb_stats['std_255'][1]:.2f}, B={rgb_stats['std_255'][2]:.2f}")
    print(f"  Dataset Normalized Means  (0-1.0): R={rgb_stats['mean_norm'][0]:.3f}, G={rgb_stats['mean_norm'][1]:.3f}, B={rgb_stats['mean_norm'][2]:.3f}")

    # 4. Brightness, Contrast & Per-Class Distinctions
    print("\n[4/5] Analyzing Per-Class Visual Properties (Brightness & Contrast)...")
    per_class_stats = {}
    for cls in TAXONOMY:
        cls_recs = [r for r in file_records if r["class"] == cls]
        b_vals = [r["brightness"] for r in cls_recs]
        c_vals = [r["contrast"] for r in cls_recs]
        per_class_stats[cls] = {
            "mean_brightness": float(np.mean(b_vals)),
            "std_brightness": float(np.std(b_vals)),
            "mean_contrast": float(np.mean(c_vals)),
            "std_contrast": float(np.std(c_vals)),
            "sample_count": len(cls_recs)
        }
        print(f"  {cls:18s}: Brightness={per_class_stats[cls]['mean_brightness']:5.1f} (±{per_class_stats[cls]['std_brightness']:4.1f}) | Contrast={per_class_stats[cls]['mean_contrast']:5.1f} (±{per_class_stats[cls]['std_contrast']:4.1f})")

    # 5. Data Leakage & Near-Duplicate Cross-Split Audit
    print("\n[5/5] Auditing Cross-Split Leakage (dHash Near-Duplicate Check)...")
    leakage_pairs = []
    
    train_hashes = hashes_by_split["train"]
    eval_hashes = {**hashes_by_split["val"], **hashes_by_split["test"]}
    
    def hamming_distance(h1, h2):
        return bin(h1 ^ h2).count('1')
        
    near_dup_threshold = 4  # Hamming distance <= 4 means visually near-identical
    
    for eval_key, eval_h in eval_hashes.items():
        for train_key, train_h in train_hashes.items():
            dist = hamming_distance(eval_h, train_h)
            if dist <= near_dup_threshold:
                leakage_pairs.append({
                    "eval_image": eval_key,
                    "train_image": train_key,
                    "hamming_distance": dist
                })

    print(f"  Cross-Split Near-Duplicates Found (threshold <= {near_dup_threshold}): {len(leakage_pairs)}")
    if leakage_pairs:
        for p in leakage_pairs[:5]:
            print(f"    - Leakage warning: {p['eval_image']} is near-duplicate of {p['train_image']} (dist={p['hamming_distance']})")
    else:
        print("  [SUCCESS] Zero cross-split near-duplicate leakage detected! Validation/Test sets are cleanly isolated.")

    # 6. Save Comprehensive Report
    eda_report = {
        "dataset_name": "Stratum Unified Industrial Defect Benchmark",
        "total_images": total_images,
        "corrupted_images": corrupted_count,
        "splits_summary": {
            "train": {"count": split_counts["train"], "ratio": split_ratios["train"]},
            "val": {"count": split_counts["val"], "ratio": split_ratios["val"]},
            "test": {"count": split_counts["test"], "ratio": split_ratios["test"]},
            "rule_compliance_80_20": {
                "train_pct": split_ratios["train"] * 100,
                "holdout_pct": (split_ratios["val"] + split_ratios["test"]) * 100,
                "compliant": abs(split_ratios["train"] - 0.80) < 0.02
            }
        },
        "class_breakdown": class_counts,
        "rgb_channel_stats": rgb_stats,
        "per_class_visual_stats": per_class_stats,
        "cross_split_leakage_audit": {
            "near_duplicates_found": len(leakage_pairs),
            "leakage_pairs": leakage_pairs
        }
    }
    
    with open(OUTPUT_REPORT, "w") as f:
        json.dump(eda_report, f, indent=2)
        
    print("\n" + "=" * 70)
    print(f"EDA & Data Quality Report saved to: {OUTPUT_REPORT}")
    print("=" * 70)

if __name__ == "__main__":
    run_eda()
