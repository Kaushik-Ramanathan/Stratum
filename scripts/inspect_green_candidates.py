import os
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

green_candidates = [
    "train/CORROSION_RUST/CORROSION_RUST_0054.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0130.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0143.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0003.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0025.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0038.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0047.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0096.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0140.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0011.jpg",
    "test/SOUND_EQUIPMENT/SOUND_EQUIPMENT_0014.jpg",
]

print("=== Inspecting Greenish Candidates ===")
for rel_p in green_candidates:
    p = os.path.join(BASE_DIR, "data", "processed", rel_p.replace("/", os.sep))
    im = Image.open(p).convert("RGB")
    arr = np.array(im, dtype=np.float32)
    gray = np.dot(arr[..., :3], [0.2989, 0.5870, 0.1140])
    dy = np.abs(gray[1:, :] - gray[:-1, :])
    dx = np.abs(gray[:, 1:] - gray[:, :-1])
    edge = np.mean(dy) + np.mean(dx)
    
    r_m = np.mean(arr[:, :, 0])
    g_m = np.mean(arr[:, :, 1])
    b_m = np.mean(arr[:, :, 2])
    
    # A PCB has lots of fine sharp lines (edge > 45) and high green dominance
    print(f"{rel_p:<50} | R:{r_m:5.1f} G:{g_m:5.1f} B:{b_m:5.1f} | edge:{edge:5.1f}")
