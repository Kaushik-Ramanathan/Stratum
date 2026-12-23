import os
import sys
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DATA_DIR = os.path.join(BASE_DIR, "data", "processed")

with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)

bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

# Let's inspect all clusters using cosine similarity to the known OOD prototypes
prototypes = {
    "car": "test/CORROSION_RUST/CORROSION_RUST_0002.jpg",
    "tile": "test/CORROSION_RUST/CORROSION_RUST_0006.jpg",
    "pcb": "test/CORROSION_RUST/CORROSION_RUST_0012.jpg",
    "factory_hall_1": "test/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "factory_hall_2": "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg",
    "foam": "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg",
}

rel_to_idx = {r["rel_path"].replace("\\", "/"): i for i, r in enumerate(records)}
proto_indices = {k: rel_to_idx[v] for k, v in prototypes.items()}

print("=== Checking similarity to each prototype ===")
candidates_by_proto = {k: [] for k in prototypes}

for proto_name, p_idx in proto_indices.items():
    sims = bb_norm @ bb_norm[p_idx]
    # Find all images with cosine similarity > 0.60
    for i in range(len(records)):
        if sims[i] > 0.60:
            candidates_by_proto[proto_name].append((records[i]["rel_path"], float(sims[i]), records[i]["cls"], i))
    candidates_by_proto[proto_name].sort(key=lambda x: x[1], reverse=True)

for proto_name, matches in candidates_by_proto.items():
    print(f"\nPrototype {proto_name} ({prototypes[proto_name]}) has {len(matches)} matches > 0.60:")
    for rel_p, s, cls, idx in matches:
        print(f"   sim={s:.4f} | {rel_p} [{cls}]")
