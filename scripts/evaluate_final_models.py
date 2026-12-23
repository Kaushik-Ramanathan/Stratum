"""
Independent Reproducible Evaluation & Integrity Verification for Stratum TFLite Models.
Evaluates v1, v2, and v3_clean quantized TFLite models on the exact same clean validation
and test datasets (data/processed_v3_clean/{val,test}) and verifies asset integrity + zero-leakage.
"""

import json
import os
import sys
import time
import numpy as np
from PIL import Image
from sklearn.metrics import accuracy_score, confusion_matrix, precision_recall_fscore_support

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
BASE_DIR = os.path.abspath(os.path.join(SCRIPT_DIR, ".."))
if SCRIPT_DIR not in sys.path:
    sys.path.insert(0, SCRIPT_DIR)

from tflite_numpy_runner import PureNumpyTFLiteRunner, sha256_file  # noqa: E402

ASSETS_DIR = os.path.join(BASE_DIR, "app", "src", "main", "assets")
MODELS_DIR = os.path.join(BASE_DIR, "data", "models")
CLEAN_DATA_DIR = os.path.join(BASE_DIR, "data", "processed_v3_clean")

with open(os.path.join(ASSETS_DIR, "labels.txt"), "r", encoding="utf-8") as f:
    TAXONOMY = [line.strip() for line in f if line.strip()]


def load_split(split_dir: str):
    images = []
    labels = []
    paths = []
    for cls_idx, cls_name in enumerate(TAXONOMY):
        cls_dir = os.path.join(split_dir, cls_name)
        if not os.path.isdir(cls_dir):
            continue
        for fname in sorted(os.listdir(cls_dir)):
            if not fname.lower().endswith((".jpg", ".jpeg", ".png")):
                continue
            fpath = os.path.join(cls_dir, fname)
            img = Image.open(fpath).convert("RGB").resize((224, 224), Image.Resampling.BILINEAR)
            images.append(np.asarray(img, dtype=np.float32))
            labels.append(cls_idx)
            paths.append(os.path.relpath(fpath, CLEAN_DATA_DIR))
    return np.stack(images, axis=0), np.array(labels, dtype=np.int32), paths


def evaluate_model(model_path: str, X: np.ndarray, y_true: np.ndarray, paths: list, batch_size: int = 16):
    runner = PureNumpyTFLiteRunner(model_path)
    meta = runner.metadata()

    probs_list = []
    for start in range(0, len(X), batch_size):
        batch = X[start:start + batch_size]
        probs_list.append(runner.invoke(batch))
    probs = np.concatenate(probs_list, axis=0)
    y_pred = np.argmax(probs, axis=1)

    acc = float(accuracy_score(y_true, y_pred))
    p_w, r_w, f1_w, _ = precision_recall_fscore_support(y_true, y_pred, average="weighted", zero_division=0)
    p_m, r_m, f1_m, _ = precision_recall_fscore_support(y_true, y_pred, average="macro", zero_division=0)
    p_c, r_c, f1_c, sup_c = precision_recall_fscore_support(
        y_true, y_pred, labels=list(range(len(TAXONOMY))), average=None, zero_division=0
    )
    cm = confusion_matrix(y_true, y_pred, labels=list(range(len(TAXONOMY)))).tolist()

    per_class = {}
    for idx, name in enumerate(TAXONOMY):
        per_class[name] = {
            "precision": round(float(p_c[idx]), 6),
            "recall": round(float(r_c[idx]), 6),
            "f1": round(float(f1_c[idx]), 6),
            "support": int(sup_c[idx]),
        }

    misclassified = []
    high_conf_errors = 0
    for i in range(len(y_true)):
        if y_pred[i] != y_true[i]:
            conf = float(probs[i, y_pred[i]])
            if conf >= 0.65:
                high_conf_errors += 1
            misclassified.append({
                "image": paths[i],
                "true": TAXONOMY[int(y_true[i])],
                "pred": TAXONOMY[int(y_pred[i])],
                "confidence": round(conf, 4),
                "true_prob": round(float(probs[i, y_true[i]]), 4),
            })

    # Also measure single-image pure-NumPy host latency (for reference only; not on-device TFLite latency)
    sample = X[0:1]
    _ = runner.invoke(sample)  # warmup
    lat = []
    for _ in range(5):
        t0 = time.perf_counter()
        _ = runner.invoke(sample)
        lat.append((time.perf_counter() - t0) * 1000.0)

    return {
        "metadata": meta,
        "samples": int(len(y_true)),
        "correct": int(np.sum(y_pred == y_true)),
        "accuracy": round(acc, 6),
        "weighted_f1": round(float(f1_w), 6),
        "macro_f1": round(float(f1_m), 6),
        "high_conf_errors_ge_065": high_conf_errors,
        "per_class": per_class,
        "confusion_matrix": cm,
        "misclassified": misclassified,
        "numpy_host_latency_ms": round(float(np.mean(lat)), 2),
    }


def check_dataset_leakage():
    """Verify 0 exact-byte duplicates across train/val/test in data/processed_v3_clean."""
    hashes_by_split = {}
    counts = {}
    for split in ("train", "val", "test"):
        split_dir = os.path.join(CLEAN_DATA_DIR, split)
        hashes = set()
        n = 0
        for cls in TAXONOMY:
            cdir = os.path.join(split_dir, cls)
            if not os.path.isdir(cdir):
                continue
            for fn in os.listdir(cdir):
                if fn.lower().endswith((".jpg", ".jpeg", ".png")):
                    n += 1
                    hashes.add(sha256_file(os.path.join(cdir, fn)))
        hashes_by_split[split] = hashes
        counts[split] = n

    return {
        "counts": counts,
        "train_val_exact_overlap": len(hashes_by_split["train"] & hashes_by_split["val"]),
        "train_test_exact_overlap": len(hashes_by_split["train"] & hashes_by_split["test"]),
        "val_test_exact_overlap": len(hashes_by_split["val"] & hashes_by_split["test"]),
    }


def main():
    print("=" * 72)
    print("STRATUM INDEPENDENT TFLITE MODEL EVALUATION (PURE NUMPY RUNNER)")
    print("=" * 72)
    print("Labels (assets/labels.txt):", TAXONOMY)

    leakage = check_dataset_leakage()
    print("Clean dataset audit:", json.dumps(leakage))

    X_val, y_val, p_val = load_split(os.path.join(CLEAN_DATA_DIR, "val"))
    X_test, y_test, p_test = load_split(os.path.join(CLEAN_DATA_DIR, "test"))
    print(f"Loaded clean val={len(X_val)}, clean test={len(X_test)}")

    candidates = {
        "v1_quantized": os.path.join(MODELS_DIR, "stratum_mobilenetv3_quantized.tflite"),
        "v2_quantized": os.path.join(MODELS_DIR, "stratum_mobilenetv3_v2_quantized.tflite"),
        "v3_clean_quantized": os.path.join(MODELS_DIR, "stratum_mobilenetv3_v3_clean_quantized.tflite"),
        "deployed_asset": os.path.join(ASSETS_DIR, "stratum_defect_detector.tflite"),
    }

    report = {"labels": TAXONOMY, "dataset_audit": leakage, "models": {}}

    for name, path in candidates.items():
        if not os.path.isfile(path):
            print(f"MISSING: {path}")
            continue
        print(f"\nEvaluating {name} ({os.path.basename(path)})...")
        val_res = evaluate_model(path, X_val, y_val, p_val)
        test_res = evaluate_model(path, X_test, y_test, p_test)
        report["models"][name] = {
            "metadata": test_res["metadata"],
            "val": {k: v for k, v in val_res.items() if k != "metadata"},
            "test": {k: v for k, v in test_res.items() if k != "metadata"},
        }
        print(
            f"  SHA256={test_res['metadata']['sha256'][:16]}... "
            f"Size={test_res['metadata']['size_bytes'] / (1024*1024):.2f} MB "
            f"In={test_res['metadata']['input_shape']} {test_res['metadata']['input_dtype']} "
            f"Out={test_res['metadata']['output_shape']} {test_res['metadata']['output_dtype']}"
        )
        print(
            f"  VAL:  acc={val_res['accuracy']*100:.2f}% ({val_res['correct']}/{val_res['samples']}), "
            f"wF1={val_res['weighted_f1']*100:.2f}%, high_conf_errs={val_res['high_conf_errors_ge_065']}"
        )
        print(
            f"  TEST: acc={test_res['accuracy']*100:.2f}% ({test_res['correct']}/{test_res['samples']}), "
            f"wF1={test_res['weighted_f1']*100:.2f}%, high_conf_errs={test_res['high_conf_errors_ge_065']}"
        )
        if test_res["misclassified"]:
            print("  TEST misclassified:", test_res["misclassified"])

    # Verify backbone.tflite structure too
    backbone_path = os.path.join(ASSETS_DIR, "backbone.tflite")
    if os.path.isfile(backbone_path):
        bb_meta = PureNumpyTFLiteRunner(backbone_path).metadata()
        report["backbone_metadata"] = bb_meta
        print(
            f"\nBackbone asset: {os.path.basename(backbone_path)} "
            f"In={bb_meta['input_shape']} {bb_meta['input_dtype']} "
            f"Out={bb_meta['output_shape']} {bb_meta['output_dtype']} "
            f"Size={bb_meta['size_bytes'] / (1024*1024):.2f} MB"
        )

    out_path = os.path.join(BASE_DIR, "data", "final_release_model_comparison.json")
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2)
    print(f"\nSaved verified evaluation report to: {out_path}")


if __name__ == "__main__":
    main()
