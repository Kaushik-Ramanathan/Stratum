import os
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

# Let's inspect these candidates in detail
candidate_paths = [
    # The 6 test ingestion mislabels
    "test/CORROSION_RUST/CORROSION_RUST_0002.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0006.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0012.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg",
    # Car candidates
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0009.jpg",
    # Tile candidates
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0028.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0033.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0086.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0072.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0114.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0013.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0046.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0025.jpg",
    # Factory hall / room candidates
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0074.jpg",
    "val/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0003.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0123.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0044.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0017.jpg",
    "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0007.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0069.jpg",
    # Cellular foam candidate
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0076.jpg",
    # Strong disagreement candidates
    "train/CORROSION_RUST/CORROSION_RUST_0065.jpg",
    "test/WELD_DEFECT/WELD_DEFECT_0015.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0008.jpg",
    # PCB candidates
    "train/CORROSION_RUST/CORROSION_RUST_0054.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0118.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0130.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0143.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0003.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0025.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0029.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0038.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0047.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0096.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0016.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0043.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0048.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0095.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0140.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0006.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0011.jpg",
    "test/SOUND_EQUIPMENT/SOUND_EQUIPMENT_0014.jpg",
]

# Deduplicate list preserving order
seen = set()
cand_unique = []
for p in candidate_paths:
    if p not in seen:
        seen.add(p)
        cand_unique.append(p)

print(f"Total unique candidates to inspect: {len(cand_unique)}")

# Let's inspect each image's properties (size, color, edge density, quadrant means)
for p in cand_unique:
    full_p = os.path.join(BASE_DIR, "data", "processed", p.replace("/", os.sep))
    im = Image.open(full_p).convert("RGB")
    arr = np.array(im, dtype=np.float32)
    # Color
    r_m, g_m, b_m = np.mean(arr[:, :, 0]), np.mean(arr[:, :, 1]), np.mean(arr[:, :, 2])
    # Grayscale
    gray = np.dot(arr[..., :3], [0.2989, 0.5870, 0.1140])
    # Gradients / edges
    dy = np.abs(gray[1:, :] - gray[:-1, :])
    dx = np.abs(gray[:, 1:] - gray[:, :-1])
    edge_density = float(np.mean(dy) + np.mean(dx))
    # Standard deviation of color channels
    std_rgb = float(np.std([r_m, g_m, b_m]))
    print(f"{p:<55} | R:{r_m:5.1f} G:{g_m:5.1f} B:{b_m:5.1f} | edge:{edge_density:5.1f} | std_rgb:{std_rgb:5.1f}")
