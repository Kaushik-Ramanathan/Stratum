import os
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

def inspect_img(rel_path):
    p = os.path.join(BASE_DIR, "data", "processed", rel_path.replace("/", os.sep))
    im = Image.open(p).convert("RGB")
    arr = np.array(im)
    r_m, g_m, b_m = np.mean(arr[:, :, 0]), np.mean(arr[:, :, 1]), np.mean(arr[:, :, 2])
    r_std, g_std, b_std = np.std(arr[:, :, 0]), np.std(arr[:, :, 1]), np.std(arr[:, :, 2])
    gray = np.dot(arr[..., :3], [0.2989, 0.5870, 0.1140])
    dy = np.abs(gray[1:, :] - gray[:-1, :])
    dx = np.abs(gray[:, 1:] - gray[:, :-1])
    edge = np.mean(dy) + np.mean(dx)
    
    # 4 quadrant brightness
    q1 = np.mean(gray[:112, :112])
    q2 = np.mean(gray[:112, 112:])
    q3 = np.mean(gray[112:, :112])
    q4 = np.mean(gray[112:, 112:])
    
    return {
        "rel_path": rel_path,
        "mean_rgb": [round(float(r_m), 1), round(float(g_m), 1), round(float(b_m), 1)],
        "std_rgb": [round(float(r_std), 1), round(float(g_std), 1), round(float(b_std), 1)],
        "edge": round(float(edge), 1),
        "quadrants": [round(float(q), 1) for q in (q1, q2, q3, q4)]
    }

paths_to_check = [
    "test/CORROSION_RUST/CORROSION_RUST_0002.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0009.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0112.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0006.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0028.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0033.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0072.jpg",
    "test/SURFACE_DAMAGE/SURFACE_DAMAGE_0002.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0012.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0118.jpg",
    "train/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0029.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0043.jpg",
    "test/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0074.jpg",
    "val/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0003.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0006.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0016.jpg",
    "val/SURFACE_DAMAGE/SURFACE_DAMAGE_0007.jpg",
    "test/STRUCTURAL_CRACK/STRUCTURAL_CRACK_0015.jpg",
    "train/SURFACE_DAMAGE/SURFACE_DAMAGE_0076.jpg",
]

for p in paths_to_check:
    info = inspect_img(p)
    print(json.dumps(info))
