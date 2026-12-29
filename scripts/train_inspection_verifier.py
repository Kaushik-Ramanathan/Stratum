"""Fit a small second opinion on the existing spatial feature map. No test images."""
import json
import struct
from concurrent.futures import ProcessPoolExecutor

import numpy as np
from PIL import Image

from inspection_features import BACKBONE, IMAGES, sha
from tflite_numpy_runner import PureNumpyTFLiteRunner
from train_inspection import FOLDS, MANIFEST, OTHER, OUTPUT, SEED, dataset, unit


FILE = "inspection_verifier.bin"


def initialize():
    global backbone
    backbone = PureNumpyTFLiteRunner(str(BACKBONE))


def summarize(key):
    with Image.open(IMAGES / (key + ".png")) as photo:
        x = np.asarray(photo, np.float32)
    h = backbone.invoke(x[None])[0].reshape(49, 960)
    return np.stack([h.mean(0), h.std(0), h.max(0)])


def descriptors(keys):
    with ProcessPoolExecutor(5, initializer=initialize) as pool:
        maps = np.stack(list(pool.map(summarize, keys, chunksize=8)))
    return np.concatenate([unit(block) for block in maps.transpose(1, 0, 2)], axis=1)


def fit(x, labels):
    # Centered multi-output ridge regression, unit L2 penalty, unpenalized bias.
    targets = np.eye(OTHER + 1)[labels]
    center = x.mean(0)
    a = x - center
    weights = a.T @ np.linalg.solve(a @ a.T + np.eye(len(a)), targets - targets.mean(0))
    return weights, targets.mean(0) - center @ weights


def train():
    rows, labels = dataset()
    training = [row for row in rows if row["split"] == "train"]
    y = labels[[row["split"] == "train" for row in rows]]
    groups = [row["group"] for row in training]
    order = np.random.default_rng(SEED).permutation(sorted(set(groups)))
    mapping = {g: i % FOLDS for i, g in enumerate(order)}
    folds = np.array([mapping[g] for g in groups])
    x = descriptors([r["id"] for r in training])
    scores = np.empty((len(x), OTHER + 1))
    for i in range(FOLDS):
        val = folds == i
        w, b = fit(x[~val], y[~val])
        scores[val] = x[val] @ w + b
    # First cutoff on a 0.05 grid that rejects at most 1% of training inspections
    # out of fold. The sixth score is a filter signal, never an inspection tag.
    cutoff = next(i / 20 for i in range(1, 21)
                  if np.mean(scores[y != OTHER, OTHER] >= i / 20) <= .01)
    rejected = scores[:, OTHER] >= cutoff
    w, b = fit(x, y)
    OUTPUT.mkdir(exist_ok=True, parents=True)
    path = OUTPUT / FILE
    with path.open("wb") as output:
        output.write(struct.pack("<4sf", b"SIV1", cutoff))
        output.write(np.vstack([w, b]).T.astype("<f4").tobytes())
    metrics = dict(manifest_sha256=sha(MANIFEST), backbone_sha256=sha(BACKBONE),
                   verifier_sha256=sha(path), train_count=len(y), folds=FOLDS, cutoff=cutoff,
                   validation_other_rejected=int(rejected[y == OTHER].sum()),
                   validation_inspections_rejected=int(rejected[y != OTHER].sum()))
    (OUTPUT / "verifier.json").write_text(json.dumps(metrics, indent=2) + "\n")
    print(metrics)


if __name__ == "__main__":
    train()
