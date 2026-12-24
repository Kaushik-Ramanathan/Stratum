# ML and platform verification

## Model evaluation

The Android app bundles the deployed v2 model in `app/src/main/assets/stratum_defect_detector.tflite`. The audited dataset contains 676 training, 84 validation and 84 test images. Exact cross-split duplicate checks returned zero overlaps.

The dataset images are maintained locally and excluded from the public source tree. To reproduce the complete benchmark, obtain authorized copies of the audited split under `data/processed_v3_clean/{train,val,test}/<class>/`. The acquisition and audit scripts document the preparation process, and the repository retains recorded results for reference.

Install the evaluation dependencies in a virtual environment. The NumPy runner loads TensorFlow's generated FlatBuffers schema from the installed package without importing its native runtime.

```bash
python -m pip install -r scripts/requirements.txt
python -m pip install tensorflow==2.16.1
python scripts/evaluate_final_models.py
```

Results in [the comparison report](../data/final_release_model_comparison.json) include class-level metrics, confusion matrices and artifact hashes. The deployed model's SHA-256 is:

```text
d7534218546c3368f4cf3bbc1e2ef6ad9a92bc20849be2fa06141e12a9948256
```

| Model | Clean test accuracy | Weighted F1 |
| --- | --- | --- |
| v1 quantized | 96.43% (81/84) | 96.30% |
| v2 quantized (deployed) | 98.81% (83/84) | 98.81% |
| v3 clean quantized | 97.62% (82/84) | 97.58% |

These measurements are from a limited, curated dataset. The v2 model remains deployed; v3 is a research candidate. The benchmark results do not establish performance on independent industrial sites.

## Rejecting unrelated photos

The camera first compares the pooled 960-channel output of `backbone.tflite` with a 32-dimensional inspection subspace. This is a separate check from the five-class classifier measured above. A low match produces “Random object detected” and no defect, clearance, risk score or automatic alert. The inspector can retake the photo or mark a missed defect manually.

`python scripts/fit_inspection_domain.py` regenerates `app/src/main/assets/inspection_domain.bin` from local copies of the 676 training images, 37 audited exclusions in `data/audit_excluded_images/OUT_OF_DOMAIN*` and 84 validation images. The script uses contrastive PCA on unit-length embeddings and sets the cutoff at the fifth percentile of validation projection energy. The asset stores the cutoff and projection axes only.

The filter passed 82 of 84 held-out inspection images on the host. It rejected two surface damage examples. It can also accept unrelated objects that resemble inspection surfaces. This check estimates similarity to the training data and cannot certify the subject of a photo or the condition of equipment.

## Platform verification

With the gateway running in a separate terminal, run:

```bash
python -m pip install -r scripts/requirements.txt
python -m pip install tensorflow==2.16.1
python scripts/test_stratum_platform.py
```

The script requires local test images for its inference check. It checks the gateway, message synchronization, deduplication, priority ordering, retry logic, severity calculations and model inference. Set `STRATUM_GATEWAY_URL` to override the default `http://127.0.0.1:8000`.

## Research utilities

The acquisition, training and audit scripts in `scripts/` capture the model development process. Training additionally requires the optional packages listed in `scripts/requirements.txt`. Some historical inspection scripts rely on intermediate feature caches and records produced during earlier research runs. Set `STRATUM_RESEARCH_CACHE` to the directory containing `dataset_records.json` and `imagenet_backbone_feats.npz` if you have those artifacts (the default is `data/.cache/`). The recorded benchmark and evaluation entry point above are the recommended starting point.

## Data sources

The dataset acquisition pipeline references these upstream repositories. Images were resized to 224 × 224, grouped into Stratum's five classes and audited for duplicate and out-of-domain samples.

- [LibreYOLO/corrosion-bi3q3](https://huggingface.co/datasets/LibreYOLO/corrosion-bi3q3) — CC BY 4.0, as listed by the publisher.
- [avinashhm/The-Welding-Defect-Dataset](https://huggingface.co/datasets/avinashhm/The-Welding-Defect-Dataset) — redistribution terms have not been verified from the publisher's listing.
- [khoaliamle/Corrosion_Rust](https://huggingface.co/datasets/khoaliamle/Corrosion_Rust) — MIT, as listed by the publisher.
- [xanoutas/industrial-defects-detection](https://huggingface.co/datasets/xanoutas/industrial-defects-detection) — sample dataset with synthetic imagery tags; public redistribution terms have not been verified.

License metadata was reviewed on 2026-12-23. Source-level and image-level provenance and redistribution permissions require further verification. The project's MIT source-code license does not grant rights over third-party images. See the [expanded acquisition script](../scripts/acquire_and_prepare_expanded_dataset.py) and [dataset quality audit](../final_dataset_quality_audit.md) for preparation details.
