import os
import sys
import json
import numpy as np

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)

bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

with open(os.path.join(BASE_DIR, "scripts", "inspect_audit_flagged.py")) as f:
    # let's import all_flagged
    pass

import inspect_audit_flagged
flagged_set = set(inspect_audit_flagged.all_flagged.keys())

classes = ["CORROSION_RUST", "STRUCTURAL_CRACK", "WELD_DEFECT", "SURFACE_DAMAGE", "SOUND_EQUIPMENT"]

print("=== Checking Anomaly / Outlier Scores of Surviving Images ===")
surviving_recs = []
for i, r in enumerate(records):
    rel_p = r["rel_path"].replace("\\", "/")
    if rel_p not in flagged_set:
        surviving_recs.append((i, r))

print(f"Total surviving images: {len(surviving_recs)}")

# For each class, compute centroid of surviving images and find top 5 furthest images
for c in classes:
    c_indices = [idx for idx, r in surviving_recs if r["cls"] == c]
    c_feats = bb_norm[c_indices]
    centroid = np.mean(c_feats, axis=0)
    centroid /= np.linalg.norm(centroid)
    
    sims_to_centroid = c_feats @ centroid
    # sort ascending (lowest similarity = furthest outlier)
    sort_idx = np.argsort(sims_to_centroid)
    print(f"\nClass {c} ({len(c_indices)} images) - Lowest similarity to class centroid:")
    for rank in range(5):
        orig_i = c_indices[sort_idx[rank]]
        r = records[orig_i]
        sim = float(sims_to_centroid[sort_idx[rank]])
        print(f"  {r['rel_path']} -> sim={sim:.4f} | R:{r['r']:.1f} G:{r['g']:.1f} B:{r['b']:.1f} | pred:{r['pred_cls']}({r['pred_conf']:.2f})")
