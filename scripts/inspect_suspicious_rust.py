import os
import json
import numpy as np
from PIL import Image

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

suspicious_rust = [
    "train/CORROSION_RUST/CORROSION_RUST_0005.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0021.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0033.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0056.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0065.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0066.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0072.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0090.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0095.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0097.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0107.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0110.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0114.jpg",
    "train/CORROSION_RUST/CORROSION_RUST_0120.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0004.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0007.jpg",
    "val/CORROSION_RUST/CORROSION_RUST_0009.jpg",
]

print("=== Analyzing suspicious CORROSION_RUST images ===")
for rel_p in suspicious_rust:
    p = os.path.join(BASE_DIR, "data", "processed", rel_p.replace("/", os.sep))
    im = Image.open(p).convert("RGB")
    arr = np.array(im, dtype=np.float32)
    
    r_m = np.mean(arr[:, :, 0])
    g_m = np.mean(arr[:, :, 1])
    b_m = np.mean(arr[:, :, 2])
    
    # Rust is characterized by high red / brown chroma: (R - B) / (R + B + 1e-5) > 0.15
    rust_chroma = (r_m - b_m) / (r_m + b_m + 1e-5)
    
    # Percentage of pixels with rust coloration (R > 1.2 * B and R > G and R > 60)
    rust_pixels = np.mean((arr[:, :, 0] > 1.2 * arr[:, :, 2]) & (arr[:, :, 0] > arr[:, :, 1]) & (arr[:, :, 0] > 60)) * 100
    
    # Grayness: low saturation (max(R,G,B) - min(R,G,B))
    saturation = np.mean(np.max(arr, axis=2) - np.min(arr, axis=2))
    
    print(f"{rel_p:<48} | R:{r_m:5.1f} G:{g_m:5.1f} B:{b_m:5.1f} | rust_pix:{rust_pixels:5.1f}% | sat:{saturation:5.1f} | chroma:{rust_chroma:+.3f}")
