import os
import sys
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)

bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

# Let's inspect each of the 5 classes in detail
classes = ["CORROSION_RUST", "STRUCTURAL_CRACK", "WELD_DEFECT", "SURFACE_DAMAGE", "SOUND_EQUIPMENT"]

for c in classes:
    c_recs = [r for r in records if r["cls"] == c]
    print(f"\n==================== {c} ({len(c_recs)} total) ====================")
    
    # Check predictions from original model
    wrong_pred = [r for r in c_recs if r["pred_cls"] != c]
    print(f"Original model misclassified: {len(wrong_pred)} / {len(c_recs)}")
    for r in wrong_pred:
        print(f"  {r['rel_path']}: pred={r['pred_cls']} (conf={r['pred_conf']:.2f})")
