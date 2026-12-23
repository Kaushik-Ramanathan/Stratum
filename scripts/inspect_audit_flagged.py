import os
import sys
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

with open(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "dataset_records.json")) as f:
    records = json.load(f)

bb_norm = np.load(os.path.join(os.environ.get("STRATUM_RESEARCH_CACHE", os.path.join(BASE_DIR, "data", ".cache")), "imagenet_backbone_feats.npz"))["bb_norm"]

# Let's inspect each candidate and classify it systematically
all_flagged = {}

def add_flag(rel_path, reason, category):
    rel_path = rel_path.replace("\\", "/")
    if rel_path not in all_flagged:
        all_flagged[rel_path] = {"reason": reason, "category": category}

# 1. The 11 Mirror duplicates
mirror_pairs = [
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0001.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0134.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0013.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0101.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0015.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0122.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0019.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0094.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0026.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0119.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0034.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0121.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0041.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0070.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0086.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0114.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0104.jpg", "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0115.jpg"),
    ("train/SURFACE_DAMAGE/SURFACE_DAMAGE_0118.jpg", "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0010.jpg"),
    ("val/SURFACE_DAMAGE/SURFACE_DAMAGE_0007.jpg", "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0017.jpg"),
]
for orig, copy in mirror_pairs:
    add_flag(copy, f"Exact horizontal-flip duplicate of original {orig}", "DUPLICATE_HORIZONTAL_FLIP")

# 2. Six Ingestion Mislabels from Test Set
add_flag("test/CORROSION_RUST/CORROSION_RUST_0002.jpg", "Automotive car in assembly bay. Unrelated out-of-domain vehicle.", "OUT_OF_DOMAIN_AUTOMOTIVE")
add_flag("test/CORROSION_RUST/CORROSION_RUST_0006.jpg", "Ceramic tile floor grid (MVTec AD tile). Unrelated out-of-domain ceramic floor.", "OUT_OF_DOMAIN_TILE")
add_flag("test/CORROSION_RUST/CORROSION_RUST_0012.jpg", "Green printed circuit board (PCB) with soldered traces. Unrelated electronics out-of-domain.", "OUT_OF_DOMAIN_PCB")
add_flag("test/CORROSION_RUST/CORROSION_RUST_0016.jpg", "Wide-angle factory hall interior / empty aisle. Distant room scene with no localized metal defect.", "OUT_OF_DOMAIN_FACTORY_ROOM")
add_flag("test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg", "Distant warehouse room interior / storage aisle. Distant scene with no localized crack/defect.", "OUT_OF_DOMAIN_FACTORY_ROOM")
add_flag("test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg", "Microscopic cellular porous foam mesh (MVTec AD foam). Unrelated synthetic porous material.", "OUT_OF_DOMAIN_FOAM")

# 3. Other out-of-domain images in train / val / test
# Green PCBs
pcb_paths = [
    "train/CORROSION_RUST/CORROSION_RUST_0118.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0029.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0016.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0043.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0048.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0095.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0006.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0008.jpg",
]
for p in pcb_paths:
    add_flag(p, "Green printed circuit board (PCB). Electronics domain, not heavy industrial rig/metal defect.", "OUT_OF_DOMAIN_PCB")

# Ceramic Tiles
tile_paths = [
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0028.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0033.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0072.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
]
for p in tile_paths:
    add_flag(p, "Ceramic floor tile / grid pattern (MVTec AD tile). Unrelated out-of-domain ceramic surface.", "OUT_OF_DOMAIN_TILE")

# Automotive vehicles
auto_paths = [
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0009.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0112.jpg",
]
for p in auto_paths:
    add_flag(p, "Automobile passenger vehicle / car assembly. Unrelated out-of-domain automotive vehicle.", "OUT_OF_DOMAIN_AUTOMOTIVE")

# Factory halls / room scenes without localized defect
hall_paths = [
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0074.jpg",
    "val/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0003.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0007.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0069.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0123.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0044.jpg",
]
for p in hall_paths:
    add_flag(p, "Distant wide-angle factory room / warehouse aisle. No localized defect on industrial machinery or metal.", "OUT_OF_DOMAIN_FACTORY_ROOM")

# Cellular foam / porous sponge
foam_paths = [
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0076.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0049.jpg",
]
for p in foam_paths:
    add_flag(p, "Microscopic cellular foam / porous sponge mesh. Unrelated synthetic porous material.", "OUT_OF_DOMAIN_FOAM")

# Severe Mislabels / Ambiguous
mislabel_paths = [
    ("train/CORROSION_RUST/CORROSION_RUST_0021.jpg", "Clean gray sound steel plate with 0.0% rust. Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("train/CORROSION_RUST/CORROSION_RUST_0072.jpg", "Clean aluminum surface with shallow scratch and 0.0% rust. Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("train/CORROSION_RUST/CORROSION_RUST_0095.jpg", "Clean metal plate with minor mechanical gouge and 0.0% rust. Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("train/CORROSION_RUST/CORROSION_RUST_0097.jpg", "Sound uncorroded industrial metal surface with 0.0% rust. Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("val/CORROSION_RUST/CORROSION_RUST_0004.jpg", "Clean bluish coated steel panel with 0.2% rust. Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("train/CORROSION_RUST/CORROSION_RUST_0065.jpg", "Surface dent with no rust (<3.1% chroma). Contradicts CORROSION_RUST label.", "INCORRECT_LABEL"),
    ("test/WELD_DEFECT/WELD_DEFECT_0015.jpg", "Sound clean metal specimen without weld defect. Contradicts WELD_DEFECT label.", "INCORRECT_LABEL"),
    ("val/SOUND_EQUIPMENT/SOUND_EQUIPMENT_0013.jpg", "Contains prominent structural fracture across surface. Contradicts SOUND_EQUIPMENT label.", "INCORRECT_LABEL"),
]
for p, reason, cat in mislabel_paths:
    add_flag(p, reason, cat)

print(f"Total flagged images across dataset: {len(all_flagged)}")
by_cat = {}
for p, info in all_flagged.items():
    cat = info["category"]
    by_cat[cat] = by_cat.get(cat, 0) + 1
for cat, count in sorted(by_cat.items()):
    print(f"  {cat}: {count}")

# Check distribution across classes
by_cls = {}
by_split = {}
for p in all_flagged:
    parts = p.split("/")
    s, c = parts[0], parts[1]
    by_cls[c] = by_cls.get(c, 0) + 1
    by_split[s] = by_split.get(s, 0) + 1

print("\nFlagged by original class:")
for c, count in sorted(by_cls.items()):
    print(f"  {c}: {count} / 180 (surviving: {180 - count})")

print("\nFlagged by original split:")
for s, count in sorted(by_split.items()):
    print(f"  {s}: {count}")

