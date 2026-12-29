"""Prepare an unlabelled Android replay and score its outputs, including abstentions."""
import argparse
import json
from zipfile import ZipFile

import numpy as np

from inspection_features import ASSETS, IMAGES, LABELS, ROOT, sha
from train_inspection import FILTER, MANIFEST, MODEL, OUTPUT, dataset
from train_inspection_verifier import FILE


NAMES = LABELS + ["OTHER", "REVIEW"]


def results(truth, predicted):
    table = np.zeros((6, 7), dtype=int)
    np.add.at(table, (truth, predicted), 1)
    correct = int(np.trace(table[:5, :5]))
    total = int(table[:5].sum())
    tagged = int(table[:5, :5].sum())
    return dict(
        inspections=total, correct_tags=correct, tagged=tagged,
        accuracy_all=round(correct / total, 6),
        accuracy_tagged=round(correct / tagged, 6) if tagged else None,
        defects_called_sound=int(table[:4, 4].sum()),
        sound_called_defect=int(table[4, :4].sum()),
        inspections_for_review=int(table[:5, 6].sum()),
        inspections_rejected=int(table[:5, 5].sum()),
        unrelated_rejected=int(table[5, 5]), unrelated_total=int(table[5].sum()),
        confusion_rows_actual=table.tolist(),
    )


def run(make_zip, predictions):
    rows, labels = dataset(challenge=True)
    held = [r for r in rows if r["split"] != "train"]
    truth = labels[[r["split"] != "train" for r in rows]]
    count = sum(r["split"] == "test" for r in held)
    OUTPUT.mkdir(exist_ok=True, parents=True)
    if make_zip:
        with ZipFile(OUTPUT / "inspection-holdout.zip", "w") as archive:
            for i, row in enumerate(held):
                archive.write(IMAGES / (row["id"] + ".png"), f"{i}.png")
    if predictions:
        lines = (OUTPUT / "checked-android.txt").read_text().splitlines()
        if len(lines) != len(held):
            raise ValueError(f"Expected {len(held)} results, received {len(lines)}")
        mobile = np.array([NAMES.index(line) for line in lines])
        report = dict(
            labels=NAMES, manifest_sha256=sha(MANIFEST),
            challenge_sha256=sha(ROOT / "data/inspection_challenge.csv"),
            classifier_sha256=sha(ASSETS / MODEL), filter_sha256=sha(ASSETS / FILTER),
            verifier_sha256=sha(ASSETS / FILE),
            android=results(truth[:count], mobile[:count]),
            challenge=results(truth[count:], mobile[count:]),
        )
        (OUTPUT / "review.json").write_text(json.dumps(report, indent=2) + "\n")
        print(report["android"], report["challenge"], sep="\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--zip", action="store_true", help="Prepare the combined Android replay")
    parser.add_argument("--android", action="store_true", help="Score checked-android.txt from that replay")
    args = parser.parse_args()
    if not (args.zip or args.android):
        parser.error("Specify --zip or --android")
    run(args.zip, args.android)
