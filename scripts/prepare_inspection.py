"""Materialize the pinned v4 manifest locally. Only --download enables network use."""
import argparse
import hashlib
import io
import re
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import quote
from zipfile import ZipFile

from PIL import Image

from inspection_features import CACHE, IMAGES, sha
from train_inspection import dataset


HF = "https://huggingface.co/datasets/"
WELDS = HF + "rikkarth/welding-defect-object-detection/resolve/8b80d1afe88c0b946500a498cbdb9d7a1eda5533/"
METAL = HF + "rltjr/metal-surface-defect-v1/resolve/4ffb06a9c318b4cbfca4e5d66320a47fa70d68a5/"
CONCRETE = HF + "mohammadnajeeb/concrete_crack_images/resolve/897883867b6cb1059b7a4b44fe2689e6a7944386/data/test.zip"
ARCHIVE_SHA = "3a6bd334b7b1c7bc1d067a8ddff8b807f4f03c798ba70f009cb5c90466509e4d"
SOURCES = {
    "corrosion": HF + "khoaliamle/Corrosion_Rust/resolve/7dcbb4af0971c3bc4c9cbfbba036068e602846ac/",
    "weld": WELDS, "good": WELDS, "damage": METAL, "sound": METAL,
    "other": "https://open-images-dataset.s3.amazonaws.com/validation/",
}


def cached(path, url, digest, download):
    if not path.exists():
        if not download:
            raise FileNotFoundError(f"{path.name} missing. See docs/ML_AND_VERIFICATION.md")
        import requests
        response = requests.get(url, timeout=90)
        response.raise_for_status()
        if hashlib.sha256(response.content).hexdigest() != digest:
            raise ValueError(f"Upstream content changed for {path.name}")
        path.write_bytes(response.content)
    if sha(path) != digest:
        raise ValueError(f"Checksum mismatch for {path.name}")
    return path


def prepare(download, challenge=False):
    rows, _ = dataset(challenge=challenge)
    IMAGES.mkdir(exist_ok=True, parents=True)
    archive = cached(CACHE / "crack.zip", CONCRETE, ARCHIVE_SHA, download)
    with ZipFile(archive) as concrete:
        def materialize(row):
            key = row["id"]
            if not re.fullmatch(r"[a-zA-Z0-9_-]+", key):
                raise ValueError(f"Invalid sample ID {key}")
            kind = key.split("_")[0]
            if kind in {"crack", "intact"}:
                raw = concrete.read(row["path"])
                if hashlib.sha256(raw).hexdigest() != row["sha256"]:
                    raise ValueError(f"Checksum mismatch for {key}")
                source = io.BytesIO(raw)
            else:
                url = SOURCES[kind] + quote(row["path"])
                source = cached(CACHE / (key + ".jpg"), url, row["sha256"], download)
            with Image.open(source) as image:
                if row["crop"]:
                    image = image.crop(tuple(map(int, row["crop"].split())))
                rgb = image.convert("RGB").resize((224, 224), Image.Resampling.BILINEAR)
                rgb.save(IMAGES / (key + ".png"))
                return hashlib.sha256(rgb.tobytes()).digest()

        with ThreadPoolExecutor(max_workers=5) as pool:
            fingerprints = set(pool.map(materialize, rows))
    if len(fingerprints) != len(rows):
        raise ValueError("Duplicate decoded images in the manifest")
    print(f"Verified {len(rows)} source hashes and prepared unique 224x224 images")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--download", action="store_true", help="Fetch missing images from dataset hosts")
    parser.add_argument("--challenge", action="store_true", help="Include additional full-frame evaluation images")
    args = parser.parse_args()
    prepare(args.download, args.challenge)
