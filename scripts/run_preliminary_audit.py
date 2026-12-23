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

TAXONOMY = ["CORROSION_RUST", "STRUCTURAL_CRACK", "WELD_DEFECT", "SURFACE_DAMAGE", "SOUND_EQUIPMENT"]

def calculate_dhash(img_arr, hash_size=8):
    im = Image.fromarray(img_arr.astype(np.uint8)).convert("L").resize((hash_size + 1, hash_size), Image.Resampling.BILINEAR)
    pixels = np.asarray(im, dtype=np.int32)
    diff = pixels[:, 1:] > pixels[:, :-1]
    hash_int = 0
    for bit in diff.flatten():
        hash_int = (hash_int << 1) | int(bit)
    return hash_int

def hamming_distance(h1, h2):
    return bin(h1 ^ h2).count("1")

def pixel_rmse(im1, im2):
    return float(np.sqrt(np.mean((im1.astype(np.float32) - im2.astype(np.float32)) ** 2)))

print(f"Loaded {len(records)} records. Loading image pixel arrays...")
images = []
for r in records:
    im = Image.open(r["path"]).convert("RGB")
    images.append(np.array(im, dtype=np.float32))

print("Checking all pairs for direct & mirror duplicates...")
direct_dups = []
mirror_dups = []
for i in range(len(records)):
    h1 = records[i]["dhash"]
    h1_f = records[i]["dhash_flip"]
    for j in range(i + 1, len(records)):
        h2 = records[j]["dhash"]
        h2_f = records[j]["dhash_flip"]
        # direct
        if hamming_distance(h1, h2) <= 4:
            rmse = pixel_rmse(images[i], images[j])
            if rmse < 15.0:
                direct_dups.append((i, j, hamming_distance(h1, h2), rmse))
        # mirror
        if hamming_distance(h1, h2_f) <= 4:
            rmse_m = pixel_rmse(images[i], np.fliplr(images[j]))
            if rmse_m < 5.0:
                mirror_dups.append((i, j, hamming_distance(h1, h2_f), rmse_m))

print(f"Direct duplicates found: {len(direct_dups)}")
for i, j, hd, rmse in direct_dups:
    print(f"   {records[i]['rel_path']} == {records[j]['rel_path']} (hd={hd}, rmse={rmse:.2f})")

print(f"Mirror duplicates found: {len(mirror_dups)}")
for i, j, hd, rmse in mirror_dups:
    print(f"   {records[i]['rel_path']} == flip({records[j]['rel_path']}) (hd={hd}, rmse={rmse:.2f})")

# Check for green PCBs (high green saturation)
print("\nChecking for green PCBs...")
pcb_candidates = []
for i, r in enumerate(records):
    im = images[i]
    r_mean = np.mean(im[:, :, 0])
    g_mean = np.mean(im[:, :, 1])
    b_mean = np.mean(im[:, :, 2])
    # PCB check: strong green predominance
    if g_mean > 80 and g_mean > r_mean * 1.3 and g_mean > b_mean * 1.3:
        pcb_candidates.append((i, r["rel_path"], r["cls"], r_mean, g_mean, b_mean))

print(f"PCB candidates: {len(pcb_candidates)}")
for idx, rel, cls, rm, gm, bm in pcb_candidates:
    print(f"   {rel} ({cls}) - R:{rm:.1f} G:{gm:.1f} B:{bm:.1f}")

# Check low contrast / ambiguous / uniform images
print("\nChecking low contrast / ambiguous images...")
low_contrast = []
for i, r in enumerate(records):
    im = images[i]
    gray = np.dot(im[..., :3], [0.2989, 0.5870, 0.1140])
    c = float(np.std(gray))
    if c < 15.0:
        low_contrast.append((i, r["rel_path"], r["cls"], c))

print(f"Low contrast (<15 std): {len(low_contrast)}")
for idx, rel, cls, c in low_contrast:
    print(f"   {rel} ({cls}) - contrast:{c:.2f}")

