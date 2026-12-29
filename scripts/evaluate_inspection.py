"""Compare the exported models on the locked test manifest, including rejections."""
import argparse
import json
import struct
from zipfile import ZipFile

import numpy as np

from inspection_features import ASSETS, IMAGES, LABELS, ROOT, infer, sha
from train_inspection import FILTER, MANIFEST, MODEL, OTHER, OUTPUT, dataset


def decisions(probabilities, features, domain):
    """Mirror the Android RGB pipeline at the default confidence and review thresholds."""
    raw = domain.read_bytes()
    magic, cutoff = struct.unpack_from("<4sf", raw)
    if magic != b"SID1":
        raise ValueError("Unsupported filter format")
    axes = np.frombuffer(raw, "<f4", offset=8).reshape(32, 960)
    energy = ((features @ axes.T) ** 2).sum(1)
    total = (features ** 2).sum(1)
    passed = (total > 0) & (energy >= cutoff * total)
    order = np.argsort(-probabilities, axis=1, kind="stable")
    predicted, second = order[:, 0].copy(), order[:, 1]
    confidence = probabilities.max(1)
    runner_up = probabilities[np.arange(len(order)), second]
    review = (predicted == 4) & (confidence < .65) & (runner_up >= .25)
    predicted[review] = second[review]
    predicted[confidence < .35] = 4
    predicted[~passed] = OTHER
    return predicted


def metrics(truth, predicted):
    size = OTHER + 1
    table = np.bincount(size * truth + predicted, minlength=size ** 2).reshape(size, size)
    support = table.sum(1)
    correct = table.diagonal()
    f1 = 2 * correct / np.maximum(support + table.sum(0), 1)
    known = int(support[:OTHER].sum())
    return {
        "correct_tags": int(correct[:OTHER].sum()),
        "inspection_accuracy": round(float(correct[:OTHER].sum() / known), 6),
        "macro_f1": round(float(f1[:OTHER].mean()), 6),
        "defects_called_sound": int(table[:4, 4].sum()),
        "sound_called_defect": int(table[4, :4].sum()),
        "inspections_rejected": int(table[:OTHER, OTHER].sum()),
        "other_rejected": int(correct[OTHER]),
        "confusion_rows_actual": table.tolist(),
    }


def evaluate(android=False, make_zip=False, candidate=False):
    rows, labels = dataset()
    held = np.array([r["split"] == "test" for r in rows])
    truth = labels[held]
    ids = [r["id"] for r in rows if r["split"] == "test"]
    OUTPUT.mkdir(exist_ok=True, parents=True)
    if make_zip:
        with ZipFile(OUTPUT / "inspection-holdout.zip", "w") as archive:
            for i, key in enumerate(ids):
                archive.write(IMAGES / (key + ".png"), f"{i}.png")
    features = infer(ids)
    names = LABELS + ["OTHER"]
    report = {"labels": names, "manifest_sha256": sha(MANIFEST),
              "train": np.bincount(labels[~held]).tolist(), "test": np.bincount(truth).tolist()}
    old = ROOT / "data/models"
    pairs = [
        ("v2", old / "stratum_mobilenetv3_v2_quantized.tflite", old / "inspection_domain_v2.bin"),
        ("v4", ASSETS / MODEL, ASSETS / FILTER),
    ]
    if candidate:
        pairs.append(("candidate", OUTPUT / MODEL, OUTPUT / FILTER))
    for version, model, domain in pairs:
        probabilities = infer(ids, model)
        if probabilities.shape != (len(ids), OTHER) or not np.allclose(probabilities.sum(1), 1):
            raise ValueError("Classifier output incompatible with Android")
        predicted = decisions(probabilities, features, domain)
        known = truth != OTHER
        entry = report[version] = {
            "model_sha256": sha(model), "filter_sha256": sha(domain),
            "raw": metrics(truth[known], probabilities[known].argmax(1)),
            "host_pipeline": metrics(truth, predicted),
        }
        if android and version != "candidate":
            lines = (OUTPUT / f"{version}-android.txt").read_text().splitlines()
            if len(lines) != len(ids):
                raise ValueError("Incomplete Android replay")
            mobile = np.array([names.index(line) for line in lines])
            entry["android_pipeline"] = metrics(truth, mobile)
            entry["host_android_disagreements"] = int((mobile != predicted).sum())
        print(version, {k: v["correct_tags"] for k, v in entry.items() if isinstance(v, dict)})
    (OUTPUT / "evaluation.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--android", action="store_true", help="Include local instrumentation results")
    parser.add_argument("--zip", action="store_true", help="Write a local, unlabelled emulator fixture")
    parser.add_argument("--candidate", action="store_true", help="Also score the freshly trained assets")
    args = parser.parse_args()
    evaluate(args.android, args.zip, args.candidate)
