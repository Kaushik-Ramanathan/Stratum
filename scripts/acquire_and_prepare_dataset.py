"""
Stratum Automated Dataset Acquisition and Normalization Pipeline
Acquires real industrial defect images from public repositories (see docs/ML_AND_VERIFICATION.md for license status):
- LibreYOLO/corrosion-bi3q3 (Roboflow-100 Benchmark, CC BY 4.0)
- avinashhm/The-Welding-Defect-Dataset (license unverified)
- khoaliamle/Corrosion_Rust (MIT listed by publisher)

Generates a unified, standardized 80/10/10 stratified split for:
1. CORROSION_RUST
2. STRUCTURAL_CRACK
3. WELD_DEFECT
4. SURFACE_DAMAGE
5. SOUND_EQUIPMENT
"""

import os
import sys
import json
import random
import requests
from io import BytesIO
from PIL import Image
from collections import defaultdict

RANDOM_SEED = 42
random.seed(RANDOM_SEED)

TARGET_SIZE = (224, 224)
TARGET_PER_CLASS = 120  # Balanced sample per class (total ~600 images)
SPLIT_RATIOS = {"train": 0.80, "val": 0.10, "test": 0.10}

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DATA_DIR = os.path.join(BASE_DIR, "data", "processed")

TAXONOMY = [
    "CORROSION_RUST",
    "STRUCTURAL_CRACK",
    "WELD_DEFECT",
    "SURFACE_DAMAGE",
    "SOUND_EQUIPMENT"
]

def fetch_hf_file_list(repo_id):
    url = f"https://huggingface.co/api/datasets/{repo_id}"
    try:
        r = requests.get(url, timeout=20)
        r.raise_for_status()
        data = r.json()
        return [s['rfilename'] for s in data.get('siblings', [])]
    except Exception as e:
        print(f"Error fetching file list for {repo_id}: {e}")
        return []

def download_image(url):
    try:
        r = requests.get(url, timeout=25)
        if r.status_code == 200:
            img = Image.open(BytesIO(r.content)).convert("RGB")
            return img
    except Exception:
        pass
    return None

def run_pipeline():
    print("=" * 70)
    print("Stratum Automated Dataset Acquisition & Preparation Pipeline")
    print("=" * 70)
    
    collected_images = defaultdict(list)  # class_name -> list of PIL.Image
    
    # --- 1. LibreYOLO/corrosion-bi3q3 ---
    print("\n[Source 1/3] Querying LibreYOLO/corrosion-bi3q3 (CC BY 4.0)...")
    corrosion_files = fetch_hf_file_list("LibreYOLO/corrosion-bi3q3")
    
    # Gather image and label pairs
    train_images = [f for f in corrosion_files if f.startswith("train/images/") and f.endswith(".jpg")]
    val_images = [f for f in corrosion_files if f.startswith("valid/images/") and f.endswith(".jpg")]
    all_corrosion_img_paths = train_images + val_images
    random.shuffle(all_corrosion_img_paths)
    
    print(f"  Found {len(all_corrosion_img_paths)} candidate images in corrosion-bi3q3")
    
    # Class mapping in data.yaml: 0: Slippage, 1: corrosion, 2: crack
    for img_rel_path in all_corrosion_img_paths:
        if (len(collected_images["CORROSION_RUST"]) >= TARGET_PER_CLASS // 2 and 
            len(collected_images["STRUCTURAL_CRACK"]) >= TARGET_PER_CLASS and 
            len(collected_images["SURFACE_DAMAGE"]) >= TARGET_PER_CLASS):
            break
            
        label_rel_path = img_rel_path.replace("/images/", "/labels/").replace(".jpg", ".txt")
        label_url = f"https://huggingface.co/datasets/LibreYOLO/corrosion-bi3q3/raw/main/{label_rel_path}"
        try:
            lr = requests.get(label_url, timeout=10)
            if lr.status_code != 200 or not lr.text.strip():
                continue
            
            # Read first class ID
            first_line = lr.text.strip().splitlines()[0]
            class_id = int(first_line.split()[0])
            
            target_class = None
            if class_id == 1 and len(collected_images["CORROSION_RUST"]) < TARGET_PER_CLASS // 2:
                target_class = "CORROSION_RUST"
            elif class_id == 2 and len(collected_images["STRUCTURAL_CRACK"]) < TARGET_PER_CLASS:
                target_class = "STRUCTURAL_CRACK"
            elif class_id == 0 and len(collected_images["SURFACE_DAMAGE"]) < TARGET_PER_CLASS:
                target_class = "SURFACE_DAMAGE"
                
            if target_class:
                img_url = f"https://huggingface.co/datasets/LibreYOLO/corrosion-bi3q3/resolve/main/{img_rel_path}"
                img = download_image(img_url)
                if img:
                    img_resized = img.resize(TARGET_SIZE, Image.Resampling.BILINEAR)
                    collected_images[target_class].append(img_resized)
                    print(f"    [{target_class}] Downloaded: {len(collected_images[target_class])}/{TARGET_PER_CLASS}", end="\r")
        except Exception:
            continue
    print()

    # --- 2. khoaliamle/Corrosion_Rust ---
    print("\n[Source 2/3] Querying khoaliamle/Corrosion_Rust (MIT listed by publisher)...")
    rust_files = fetch_hf_file_list("khoaliamle/Corrosion_Rust")
    rust_imgs = [f for f in rust_files if "Corrosion/rust/" in f and f.endswith(".jpg")]
    norust_imgs = [f for f in rust_files if "Corrosion/no rust/" in f and f.endswith(".jpg")]
    
    random.shuffle(rust_imgs)
    random.shuffle(norust_imgs)
    
    # Complete CORROSION_RUST
    for f in rust_imgs:
        if len(collected_images["CORROSION_RUST"]) >= TARGET_PER_CLASS:
            break
        img_url = f"https://huggingface.co/datasets/khoaliamle/Corrosion_Rust/resolve/main/{requests.utils.quote(f)}"
        img = download_image(img_url)
        if img:
            collected_images["CORROSION_RUST"].append(img.resize(TARGET_SIZE, Image.Resampling.BILINEAR))
            print(f"    [CORROSION_RUST] Total: {len(collected_images['CORROSION_RUST'])}/{TARGET_PER_CLASS}", end="\r")
            
    # Complete SOUND_EQUIPMENT (from no rust)
    for f in norust_imgs:
        if len(collected_images["SOUND_EQUIPMENT"]) >= TARGET_PER_CLASS // 2:
            break
        img_url = f"https://huggingface.co/datasets/khoaliamle/Corrosion_Rust/resolve/main/{requests.utils.quote(f)}"
        img = download_image(img_url)
        if img:
            collected_images["SOUND_EQUIPMENT"].append(img.resize(TARGET_SIZE, Image.Resampling.BILINEAR))
            print(f"    [SOUND_EQUIPMENT] Total: {len(collected_images['SOUND_EQUIPMENT'])}/{TARGET_PER_CLASS}", end="\r")
    print()

    # --- 3. avinashhm/The-Welding-Defect-Dataset ---
    print("\n[Source 3/3] Querying avinashhm/The-Welding-Defect-Dataset (license unverified)...")
    weld_files = fetch_hf_file_list("avinashhm/The-Welding-Defect-Dataset")
    bad_welds = [f for f in weld_files if "Bad-Welding" in f or "SampleV1" in f or "Hot-crack" in f or "Defect" in f]
    good_welds = [f for f in weld_files if "Good-Welding" in f]
    
    random.shuffle(bad_welds)
    random.shuffle(good_welds)
    
    for f in bad_welds:
        if len(collected_images["WELD_DEFECT"]) >= TARGET_PER_CLASS:
            break
        if f.endswith(".jpg") or f.endswith(".png"):
            img_url = f"https://huggingface.co/datasets/avinashhm/The-Welding-Defect-Dataset/resolve/main/{requests.utils.quote(f)}"
            img = download_image(img_url)
            if img:
                collected_images["WELD_DEFECT"].append(img.resize(TARGET_SIZE, Image.Resampling.BILINEAR))
                print(f"    [WELD_DEFECT] Total: {len(collected_images['WELD_DEFECT'])}/{TARGET_PER_CLASS}", end="\r")

    for f in good_welds:
        if len(collected_images["SOUND_EQUIPMENT"]) >= TARGET_PER_CLASS:
            break
        if f.endswith(".jpg") or f.endswith(".png"):
            img_url = f"https://huggingface.co/datasets/avinashhm/The-Welding-Defect-Dataset/resolve/main/{requests.utils.quote(f)}"
            img = download_image(img_url)
            if img:
                collected_images["SOUND_EQUIPMENT"].append(img.resize(TARGET_SIZE, Image.Resampling.BILINEAR))
                print(f"    [SOUND_EQUIPMENT] Total: {len(collected_images['SOUND_EQUIPMENT'])}/{TARGET_PER_CLASS}", end="\r")
    print()

    # --- Partitioning: 80% Train, 10% Val, 10% Test ---
    print("\n[Partitioning] Performing 80/10/10 stratified split across classes...")
    os.makedirs(DATA_DIR, exist_ok=True)
    
    report = {
        "dataset_name": "Stratum Unified Industrial Defect Benchmark",
        "random_seed": RANDOM_SEED,
        "classes": TAXONOMY,
        "splits": {"train": 0, "val": 0, "test": 0},
        "class_distribution": {}
    }
    
    for split in ["train", "val", "test"]:
        for cls in TAXONOMY:
            os.makedirs(os.path.join(DATA_DIR, split, cls), exist_ok=True)
            
    for cls in TAXONOMY:
        imgs = collected_images[cls]
        random.shuffle(imgs)
        n = len(imgs)
        n_train = int(n * SPLIT_RATIOS["train"])
        n_val = int(n * SPLIT_RATIOS["val"])
        n_test = n - n_train - n_val
        
        train_set = imgs[:n_train]
        val_set = imgs[n_train:n_train + n_val]
        test_set = imgs[n_train + n_val:]
        
        for idx, img in enumerate(train_set):
            img.save(os.path.join(DATA_DIR, "train", cls, f"{cls}_{idx:04d}.jpg"), quality=95)
        for idx, img in enumerate(val_set):
            img.save(os.path.join(DATA_DIR, "val", cls, f"{cls}_{idx:04d}.jpg"), quality=95)
        for idx, img in enumerate(test_set):
            img.save(os.path.join(DATA_DIR, "test", cls, f"{cls}_{idx:04d}.jpg"), quality=95)
            
        report["class_distribution"][cls] = {
            "total": n,
            "train": n_train,
            "val": n_val,
            "test": n_test
        }
        report["splits"]["train"] += n_train
        report["splits"]["val"] += n_val
        report["splits"]["test"] += n_test

    report_path = os.path.join(BASE_DIR, "data", "dataset_report.json")
    with open(report_path, "w") as f:
        json.dump(report, f, indent=2)

    print("\n" + "=" * 70)
    print("DATASET PREPARATION COMPLETE")
    print(f"Total Images: {sum(report['splits'].values())}")
    print(f"Total Classes: {len(TAXONOMY)}")
    print(f"Training:   {report['splits']['train']}")
    print(f"Validation: {report['splits']['val']}")
    print(f"Testing:    {report['splits']['test']}")
    print("\nClass Distribution:")
    for cls, dist in report["class_distribution"].items():
        print(f"  {cls:20s}: Total={dist['total']:3d} | Train={dist['train']:3d} | Val={dist['val']:2d} | Test={dist['test']:2d}")
    print(f"\nReport written to: {report_path}")
    print("=" * 70)

if __name__ == "__main__":
    run_pipeline()
