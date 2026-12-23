import os
import sys
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)

bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

TAXONOMY = ["CORROSION_RUST", "STRUCTURAL_CRACK", "WELD_DEFECT", "SURFACE_DAMAGE", "SOUND_EQUIPMENT"]

# 1. Greenish / PCB images
greenish = [r for r in records if r["g"] > r["r"] * 1.15 and r["g"] > r["b"] * 1.15]
print(f"=== Greenish / PCB candidates (count={len(greenish)}) ===")
for r in greenish:
    print(f"  {r['rel_path']} ({r['cls']}) -> R:{r['r']:.1f} G:{r['g']:.1f} B:{r['b']:.1f}")

# 2. Let's check similarity of all images to each of the 6 known mislabels
six_mislabels = [
    "test/CORROSION_RUST/CORROSION_RUST_0002.jpg",  # car
    "test/CORROSION_RUST/CORROSION_RUST_0006.jpg",  # tile
    "test/CORROSION_RUST/CORROSION_RUST_0012.jpg",  # PCB
    "test/CORROSION_RUST/CORROSION_RUST_0016.jpg",  # factory hall
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg",  # factory aisle
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg",  # cellular foam
]

rel_to_idx = {r["rel_path"].replace("\\", "/"): i for i, r in enumerate(records)}
six_indices = {p: rel_to_idx[p] for p in six_mislabels}

print("\n=== High similarity to known OOD images (threshold > 0.65) ===")
similar_ood = {}
for p, s_idx in six_indices.items():
    sims = bb_norm @ bb_norm[s_idx]
    matches = [(records[i]["rel_path"], float(sims[i]), records[i]["cls"]) for i in range(len(records)) if sims[i] > 0.65 and i != s_idx]
    matches.sort(key=lambda x: x[1], reverse=True)
    similar_ood[p] = matches
    print(f"\nTarget: {p} ({len(matches)} matches)")
    for rel_p, s, cls in matches:
        print(f"    sim={s:.4f} | {rel_p} [{cls}]")

# 3. Model prediction disagreements with extreme confidence (>0.85 confident on wrong class)
print("\n=== Model predictions strongly contradicting ground truth label (conf > 0.85) ===")
strong_disagreements = []
for r in records:
    if r["pred_cls"] != r["cls"] and r["pred_conf"] > 0.85:
        strong_disagreements.append(r)
        print(f"  {r['rel_path']} [Label: {r['cls']} -> Pred: {r['pred_cls']} ({r['pred_conf']:.2f})]")
print(f"Total strong disagreements: {len(strong_disagreements)}")

