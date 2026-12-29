"""Feature extraction shared by training and host-side inspection checks."""
import hashlib
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
from PIL import Image

from tflite_numpy_runner import PureNumpyTFLiteRunner


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
BACKBONE = ASSETS / "backbone.tflite"
LABELS = (ASSETS / "labels.txt").read_text().splitlines()
CACHE = ROOT / "data/.cache/inspection"
IMAGES = CACHE / "candidates"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def init_worker(model):
    global runner
    runner = PureNumpyTFLiteRunner(str(model))


def extract(job):
    key, view = job
    with Image.open(IMAGES / (key + ".png")) as image:
        if view == "mirror":
            image = image.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
        elif view == "crop":
            image = image.crop((12, 12, 212, 212)).resize((224, 224), Image.Resampling.BILINEAR)
        pixels = np.asarray(image, dtype=np.float32)
    output = runner.invoke(pixels[None])[0]
    return output.mean((0, 1)) if output.ndim == 3 else output


def infer(keys, model=BACKBONE, view="original", workers=5):
    """Compute frozen embeddings or exported classifier predictions. Cache by content."""
    if view not in ("original", "mirror", "crop"):
        raise ValueError(f"Unknown training transform {view}")
    digest = hashlib.sha256((sha(model) + view).encode())
    for key in keys:
        digest.update(sha(IMAGES / (key + ".png")).encode())
    path = CACHE / (digest.hexdigest() + ".npy")
    if path.exists():
        return np.load(path, allow_pickle=False)
    print(f"{model.name}: {len(keys)} {view} images", flush=True)
    with ProcessPoolExecutor(workers, initializer=init_worker, initargs=(model,)) as pool:
        rows = list(pool.map(extract, ((key, view) for key in keys), chunksize=8))
    values = np.stack(rows)
    if not np.isfinite(values).all():
        raise ValueError("Non-finite output")
    np.save(path, values)
    return values
