import os
import sys
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)
bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

six_mislabels = [
    "test/CORROSION_RUST/CORROSION_RUST_0002.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0006.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0012.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg",
]

rel_to_idx = {r["rel_path"].replace("\\", "/"): i for i, r in enumerate(records)}
six_indices = [rel_to_idx[p] for p in six_mislabels]

print("=== Scanning for matches with the 6 known out-of-domain images ===")
found_ood = set(six_indices)
for target_p, target_idx in zip(six_mislabels, six_indices):
    sims = bb_norm @ bb_norm[target_idx]
    top_matches = [(i, float(sims[i])) for i in np.argsort(sims)[::-1] if sims[i] > 0.65 and i != target_idx]
    print(f"\nMatches for {target_p} (found {len(top_matches)}):")
    for idx, sim in top_matches[:10]:
        found_ood.add(idx)
        print(f"   sim={sim:.4f}: {records[idx]['rel_path']} (label: {records[idx]['cls']})")

print(f"\nTotal potential out-of-domain candidates found via similarity: {len(found_ood)}")
