"""Train v4 from the training partition only. Never writes to Android assets."""
import csv
import itertools
import json
import struct

import numpy as np

from export_inspection import export_model
from inspection_features import BACKBONE, LABELS, ROOT, infer, sha
from tflite_numpy_runner import PureNumpyTFLiteRunner


SEED = 2026
FOLDS = 4
MODEL = "stratum_defect_detector.tflite"
FILTER = "inspection_domain.bin"
OUTPUT = ROOT / "build/inspection-v4"
MANIFEST = ROOT / "data/inspection_v4.csv"
OTHER = len(LABELS)


def dataset(challenge=False):
    with MANIFEST.open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    labels = LABELS + ["OTHER"]
    if len(LABELS) != 5 or {r["tag"] for r in rows} != set(labels):
        raise ValueError("Dataset tags must match the Android label file plus filter negatives")
    for field in ("sha256", "id"):
        if len({r[field] for r in rows}) != len(rows):
            raise ValueError(f"Duplicate {field}")
    train, test = [[r for r in rows if r["split"] == split] for split in ("train", "test")]
    if len(train) + len(test) != len(rows) or len(test) != round(len(rows) / 5):
        raise ValueError("Expected a complete 80/20 split")
    if {r["group"] for r in train} & {r["group"] for r in test}:
        raise ValueError("Related views in both splits")
    if challenge:
        with (ROOT / "data/inspection_challenge.csv").open(encoding="utf-8", newline="") as source:
            extra = list(csv.DictReader(source))
        for field in ("sha256", "id"):
            if len({r[field] for r in rows + extra}) != len(rows) + len(extra):
                raise ValueError(f"Overlapping challenge {field}")
        rows.extend(dict(r, split="challenge") for r in extra)
    return rows, np.array([labels.index(r["tag"]) for r in rows])


def softmax(logits):
    p = np.exp(logits - logits.max(axis=1, keepdims=True))
    return p / p.sum(axis=1, keepdims=True)


def train_head(features, labels):
    """Class-weighted cross entropy on 960 pooled features, with dropout and AdamW."""
    rng = np.random.default_rng(SEED)
    mean = features.mean(0)
    x = features - mean
    hidden = rng.normal(0, .04, (960, 128)).astype("f")
    bias = np.zeros(128, "f")
    output = rng.normal(0, .09, (128, OTHER)).astype("f")
    offset = np.zeros(OTHER, "f")
    target = np.eye(OTHER, dtype="f")[labels]
    weights = (len(labels) / OTHER / np.bincount(labels)[labels]).astype("f")
    params = [hidden, bias, output, offset]
    first = [np.zeros_like(p) for p in params]
    second = [np.zeros_like(p) for p in params]
    step = 0
    for epoch in range(32):
        order = rng.permutation(len(labels))
        rate = .0015 * (.1 + .9 * np.cos(epoch / 32 * np.pi / 2))
        for i in range(0, len(labels), 96):
            step += 1
            j = order[i:i+96]
            a = x[j] * (rng.random((len(j), 960), dtype="f") > .2) * 1.25
            u = np.maximum(0, a @ hidden + bias)
            mask = (rng.random(u.shape, dtype="f") > .35) / np.float32(.65)
            h = u * mask
            p = softmax(h @ output + offset)
            error = (p - target[j]) * weights[j, None] / len(j)
            back = (error @ output.T) * mask * (u > 0)
            gradients = [a.T @ back, back.sum(0), h.T @ error, error.sum(0)]
            for k, param in enumerate(params):
                first[k] = .9 * first[k] + .1 * gradients[k]
                second[k] = .999 * second[k] + .001 * gradients[k] ** 2
                delta = first[k] / (1 - .9**step) / (np.sqrt(second[k] / (1 - .999**step)) + 1e-7)
                param -= rate * (delta + .02 * param)
    # Fold the centering step into the first bias, so Android needs no changes.
    return hidden, bias - mean @ hidden, output, offset


def unit(x):
    return x / np.maximum(np.linalg.norm(x, axis=1, keepdims=True), 1e-8)


def flat_frames():
    """Uniform camera frames are filter constraints, never counted as test photos."""
    colors = [(g, g, g) for g in (0, 64, 128, 192, 255)]
    colors += list(itertools.product([0, 255], repeat=3))[1:-1]
    model = PureNumpyTFLiteRunner(str(BACKBONE))
    x = [model.invoke(np.full((1, 224, 224, 3), c, dtype="f"))[0].mean((0, 1)) for c in colors]
    return unit(np.stack(x))


def fit(views, y, blank):
    x = views.reshape(-1, 960)
    targets = np.tile(y, len(views))
    known = targets != OTHER
    pos, neg = unit(x[known]), unit(x[~known])
    contrast = pos.T @ pos - neg.T @ neg - 4 * (blank.T @ blank)
    _, vectors = np.linalg.eigh(contrast)
    axes = vectors[:, -32:].T.astype("<f4")
    return train_head(x[known], targets[known]), axes


def train():
    rows, labels = dataset()
    subset = np.array([r["split"] == "train" for r in rows])
    ids = [r["id"] for r in rows if r["split"] == "train"]
    y = labels[subset]
    views = np.stack([infer(ids, view=name) for name in ("original", "mirror", "crop")])
    blank = flat_frames()
    # Out-of-fold logits and energies calibrate the two heads without touching the 20%.
    groups = [r["group"] for r in rows if r["split"] == "train"]
    order = np.random.default_rng(SEED).permutation(sorted(set(groups)))
    mapping = {g: i % FOLDS for i, g in enumerate(order)}
    folds = np.array([mapping[g] for g in groups])
    logits = np.zeros((len(y), OTHER))
    energy = np.zeros(len(y))
    for i in range(FOLDS):
        print(f"Training fold {i+1}/{FOLDS}", flush=True)
        val = folds == i
        (w, b, v, c), axes = fit(views[:, ~val], y[~val], blank)
        x = views[0, val]
        logits[val] = np.maximum(0, x @ w + b) @ v + c
        energy[val] = ((unit(x) @ axes.T) ** 2).sum(1)
    valid = y != OTHER
    cutoff = np.percentile(energy[valid], 1)

    def loss(scale):
        probs = softmax(logits[valid] * scale)
        return -np.log(probs[np.arange(len(probs)), y[valid]] + 1e-15).mean()

    scale = min(np.arange(.25, 1.51, .025), key=loss)
    print("Fitting final classifier and filter", flush=True)
    (w, b, v, c), axes = fit(views, y, blank)
    if np.max(((blank @ axes.T) ** 2).sum(1)) >= cutoff:
        raise ValueError("Uniform frame passed the filter")
    OUTPUT.mkdir(exist_ok=True, parents=True)
    export_model(OUTPUT / MODEL, w, b, (v * scale).astype("f"), (c * scale).astype("f"))
    (OUTPUT / FILTER).write_bytes(struct.pack("<4sf", b"SID1", cutoff) + axes.tobytes())
    metrics = dict(train_inspections=int(valid.sum()), train_other=int((~valid).sum()),
                   folds=FOLDS, validation_correct=int((logits.argmax(1) == y).sum()),
                   logit_scale=round(float(scale), 4), cutoff=float(cutoff),
                   manifest_sha256=sha(MANIFEST), backbone_sha256=sha(BACKBONE))
    (OUTPUT / "training.json").write_text(json.dumps(metrics, indent=2) + "\n")
    print(metrics)


if __name__ == "__main__":
    train()
