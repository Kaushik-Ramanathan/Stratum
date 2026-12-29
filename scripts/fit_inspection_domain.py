"""Historical v2 filter experiment. For the current model use train_inspection.py."""
from pathlib import Path
import struct

import numpy as np
from PIL import Image


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
DATA = ROOT / "data/processed_v3_clean"
EXCLUDED = ROOT / "data/audit_excluded_images"
RANK = 32


def normalized(rows):
    rows = np.asarray(rows, dtype=np.float64)
    return rows / np.maximum(np.linalg.norm(rows, axis=1, keepdims=True), 1e-12)


def features():
    import tensorflow as tf

    model = tf.lite.Interpreter(model_path=str(ASSETS / "backbone.tflite"), num_threads=3)
    model.allocate_tensors()
    input_id = model.get_input_details()[0]["index"]
    output_id = model.get_output_details()[0]["index"]

    def extract(paths):
        rows = []
        for path in sorted(paths):
            with Image.open(path) as image:
                rgb = image.convert("RGB").resize((224, 224), Image.Resampling.BILINEAR)
                model.set_tensor(input_id, np.asarray(rgb, dtype=np.float32)[None])
            model.invoke()
            rows.append(model.get_tensor(output_id)[0].mean(axis=(0, 1)))
        return normalized(rows)

    known = extract((DATA / "train").glob("*/*.jpg"))
    other = extract(p for p in EXCLUDED.glob("OUT_OF_DOMAIN*/**/*")
                    if p.suffix.lower() in {".jpg", ".jpeg", ".png"})
    validation = extract((DATA / "val").glob("*/*.jpg"))
    return known, other, validation


def fit(known, other, validation):
    if (known.shape, other.shape, validation.shape) != ((676, 960), (37, 960), (84, 960)):
        raise ValueError("Expected the complete audited training, exclusion and validation splits")
    # Contrastive PCA on unit vectors. Suppress directions common in the small
    # set of excluded scenes. The test split is never used for fitting.
    contrast = known.T @ known - 1.5 * (other.T @ other)
    _, vectors = np.linalg.eigh(contrast)
    axes = vectors[:, -RANK:].T.astype("<f4")
    energy = np.sum((validation @ axes.T) ** 2, axis=1)
    threshold = np.percentile(energy, 5)
    folder = ROOT / "build/inspection-v2"
    folder.mkdir(exist_ok=True, parents=True)
    with (folder / "inspection_domain.bin").open("wb") as output:
        output.write(struct.pack("<4sf", b"SID1", threshold))
        output.write(axes.tobytes())
    print(f"Exported {RANK} axes, minimum projected energy {threshold:.6f}")


if __name__ == "__main__":
    fit(*features())
