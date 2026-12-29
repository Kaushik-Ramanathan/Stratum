# ML and platform verification

## Model evaluation

Stratum v4 runs offline with a frozen ImageNet MobileNetV3-Large backbone, a newly trained classifier and a separately fitted inspection filter. The classifier reads a 224 × 224 RGB image and emits five probabilities in the order defined by [labels.txt](../app/src/main/assets/labels.txt).

The [locked manifest](../data/inspection_v4.csv) contains 1,941 images. Each row records the source path, SHA-256, crop coordinates where applicable, group, tag and partition. Each source hash and decoded 224 × 224 image is unique. Repeated part IDs and identified related views stay together. Visual screening and similarity checks reduced duplicate views, but site identities are unavailable for some sources.

| Label | Training | Held out | What the samples show |
| --- | ---: | ---: | --- |
| `CORROSION_RUST` | 236 | 59 | Rust on exposed surfaces |
| `STRUCTURAL_CRACK` | 258 | 65 | Visible concrete cracks |
| `WELD_DEFECT` | 145 | 36 | Bad weld or defect annotations |
| `SURFACE_DAMAGE` | 206 | 51 | Pits, folds, scratches or spots on machined metal |
| `SOUND_EQUIPMENT` | 324 | 81 | Good welds, accepted metal parts with no marked damage, or crack-negative concrete |
| Filter negatives | 384 | 96 | Everyday scenes and objects |
| **Total** | **1,553** | **388** | **80/20, rounded to whole images** |

We kept known related captures in one partition, including multiple views of the same machined part. We excluded video sequences from weld sampling, skipped mixed good/bad weld annotations and used the largest matching box for the weld crop. Surface damage crops use annotated regions of rejected parts. The original, mirrored and center-cropped views of a training image share one fold. The test set receives only the fixed source preprocessing in the manifest.

Four grouped folds within the training partition supplied confidence calibration and the filter cutoff. The final classifier used all 1,169 training inspections, class weighting, dropout and 32 epochs of AdamW. A 128-unit ReLU layer and five logits follow global average pooling. The export folds feature centering into the bias and scales the logits before softmax. See the [training record](../data/inspection_v4_training.json) and [confusion matrices](../data/inspection_v4_evaluation.json).

### Current Android review policy

The app checks the feature map a second time without running another neural network. It normalizes the channel-wise means, standard deviations and maxima, then uses a [ridge regression verifier](../scripts/train_inspection_verifier.py) fitted to the same 1,553 training images. The [training record](../data/inspection_verifier_training.json) contains the model digest and grouped validation counts. The sixth regression score measures support for rejecting the frame. It is not a sixth equipment tag.

- The original filter still applies. A verifier rejection score of 0.40 or above also returns **Random object detected**. The cutoff came from grouped training folds.
- A sound assessment requires agreement and at least 0.75 classifier confidence. Below 0.95 it also requires a sound support score of at least 0.80. Regression scores are not probabilities.
- When the models disagree about the presence of a defect, or confidence falls below the minimum, the app shows **Check manually**. The inspector can retake a close-up or mark a defect. This outcome has no severity or automatic hazard alert. A runtime failure goes to the existing analysis error screen.
- The original configurable review threshold still applies to suggested defect tags.

The review rules reflect errors observed during development. The 388-image replay now serves as a regression test. The [additional challenge set](../data/inspection_challenge.csv) contains 161 separate images, including video frames with repeated equipment and multiple welds. Full frames can be ambiguous and the frames are correlated. No challenge image trained either model. The challenge and original replay informed the review policy, so neither establishes independent field accuracy.

### Android replay with the verifier

The [current results](../data/inspection_review_evaluation.json) include two confusion matrices from the Android 14 emulator using the CPU interpreter. Columns list the five equipment tags, unsupported frames (`OTHER`) and inconclusive inspections (`REVIEW`). A defect suggestion that carries the app's usual low-confidence warning still counts as a tag. Each row is a source label.

| Outcome | Original 388 | Additional 161 |
| --- | ---: | ---: |
| Correct tag across all inspections | 247/292 (84.59%) | 62/111 (55.86%) |
| Correct tag among inspections with a tag | 247/258 (95.74%) | 62/83 (74.70%) |
| Inconclusive inspections | 31 | 15 |
| Genuine inspections rejected by the filter | 3 | 13 |
| Defect images labeled sound | 0/211 | 0/54 |
| Sound images labeled defective | 7/81 | 17/57 |
| Unrelated images rejected | 95/96 | 50/50 |

The previous two false clearances were routed to manual review. The verifier also deferred some correct predictions. Across all 292 inspections, 25 fewer received a correct automatic tag than before the verifier. The [challenge manifest](../data/inspection_challenge.csv) contains 60 welding video frames, 50 concrete patches, one metal surface and 50 unrelated photos. It contains no rust examples. Its larger fraction of wide views, repeated parts and small defects makes direct comparison with the original set inappropriate. Further validation needs independently labeled field photos from different sites and devices.

### Earlier Android 14 replay before the additional checks

Both versions ran on the same 388 held-out images in manifest order. The test used unlabelled PNGs at 224 × 224 and the app's CPU inference path. The raw host score improved from 129/292 to 275/292. With the default Android decision rules the score increased from 119/292 (40.75%) to 272/292 (93.15%).

| Expected tag | Correct with v2 | Correct with v4 |
| --- | ---: | ---: |
| Corrosion or rust | 51/59 | 56/59 |
| Structural crack | 0/65 | 65/65 |
| Weld defect | 28/36 | 34/36 |
| Surface damage | 3/51 | 49/51 |
| Sound equipment | 37/81 | 68/81 |
| Unrelated photo rejected | 87/96 | 93/96 |

V4 assigned `SOUND_EQUIPMENT` to two of 211 defects, one weld and one damaged metal surface. It flagged 12 of 81 sound samples as defective. The filter rejected one rust image and one sound sample. It accepted three unrelated photos. These errors are included in the counts above. The v4 host simulation differed from Android on one of 388 examples.

A separate Android regression check returned `OTHER` for a 224 × 224 crop of the previous virtual-room preview. This single check is outside the benchmark.

### Interpreting results

The raw classifier score is top-1 accuracy on the 292 held-out inspections using the NumPy TFLite graph runner. The Android score uses the actual inference path at the default 0.65 review threshold. Incorrect tags and rejected inspections both count as misses. Unrelated-image rejection uses a separate denominator of 96. Matrix rows show actual labels and columns show predictions, with `OTHER` last. The emulators use CPU inference. Host and device results can differ near decision boundaries.

The earlier [84-image comparison](../final_model_evaluation_report.md) is historical. Matching SHA-256 hashes found that 65 of its test images also occurred in the original training split. A further review found mislabeled examples, including bridge overviews assigned to cracks. The v4 holdout excludes identified matches to original training images. Previous model training and acquisition records are incomplete, so overlap with all historical or pretrained data cannot be ruled out.

These are source-specific benchmarks. A crop centered on a known defect can be easier to classify than a camera photo. Concrete cracks do not cover all structural materials. A crack-negative image says nothing about hidden damage. Field performance on independently labeled, uncropped photos from other sites remains unverified. Inspectors should review results before making equipment decisions.

## Rejecting unrelated photos

The filter uses the pooled 960-channel backbone vector. Contrastive PCA fits 32 axes using inspection and unrelated training photos, with uniform colors as additional rejection constraints. The first percentile of out-of-fold inspection scores sets the threshold. The `SID1` file contains only the threshold and axes. The filter can still accept unrelated surfaces or reject genuine inspections.

An unsupported photo triggers **Random object detected**. The app records no equipment assessment from that prediction. The inspector can retake the photo or mark a finding manually.

## Reproducing the comparison

Use Python 3.10, NumPy, Pillow, FlatBuffers, requests and the TensorFlow Python package for its generated schema. The recorded run used NumPy 2.2.6, Pillow 12.2.0, FlatBuffers 25.12.19 and TensorFlow 2.21.0. Model fitting uses NumPy and the existing local graph runner.

```bash
python -m pip install -r scripts/requirements.txt tensorflow==2.21.0
python scripts/prepare_inspection.py --download --challenge
python scripts/train_inspection.py
python scripts/train_inspection_verifier.py
python scripts/evaluate_inspection.py --candidate
python scripts/evaluate_review.py --zip
```

Use the download flag only when retrieving missing images. With a populated cache, preparation and all later stages run offline. Data lives under the ignored `data/.cache/inspection/` directory. The training script writes candidate assets to `build/inspection-v4/`. The host comparison simulates the earlier two-stage pipeline with the bundled and archived v2 models. The Android replay below tests the current decision rules. The candidate flag adds the new export to the host comparison. Reproduced training weights can differ slightly between numerical libraries. Use the same classifier and filter together.

For an Android replay, install the debug app and debug test package on an isolated emulator, copy the generated ZIP to the app's private cache as `inspection-holdout.zip`, then run the command below. Only numbered PNGs go to the emulator. The ground truth stays on the host.

```bash
adb shell am instrument -w -e holdout true -e class com.stratum.ml.CameraInferenceTest com.stratum.test/androidx.test.runner.AndroidJUnitRunner
```

Save the app-private `cache/inspection-predictions.txt` as `build/inspection-v4/checked-android.txt` on the host. Run `python scripts/evaluate_review.py --android` to score the 549 predictions. The test order is the v4 test partition followed by the challenge manifest. `REVIEW` marks an inconclusive frame. The separate `evaluate_inspection.py --android` command is only for historical 388-image replays made before the verifier was added.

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

### V4 sources

The preparation script pins the Hugging Face revisions and verifies every image against the manifest. The upstream split names in file paths identify archive locations. The manifest defines the new training and test partitions.

- [khoaliamle/Corrosion_Rust](https://huggingface.co/datasets/khoaliamle/Corrosion_Rust) supplies the rust examples.
- [mohammadnajeeb/concrete_crack_images](https://huggingface.co/datasets/mohammadnajeeb/concrete_crack_images) supplies positive and negative concrete patches.
- [rikkarth/welding-defect-object-detection](https://huggingface.co/datasets/rikkarth/welding-defect-object-detection) supplies annotated good and bad welds.
- [rltjr/metal-surface-defect-v1](https://huggingface.co/datasets/rltjr/metal-surface-defect-v1) supplies metal parts and defect polygons.
- [Open Images](https://storage.googleapis.com/openimages/web/download_v7.html) supplies everyday photos from the validation collection. The manifest retains each image ID for lookup in the [attribution index](https://storage.googleapis.com/openimages/2018_04/validation/validation-images-with-rotation.csv).

Source terms remain applicable. No third-party benchmark photos are bundled with the app or public source.

### Historical sources

The original dataset acquisition pipeline references these upstream repositories. Images were resized to 224 × 224, grouped into Stratum's five classes and audited for duplicate and out-of-domain samples.

- [LibreYOLO/corrosion-bi3q3](https://huggingface.co/datasets/LibreYOLO/corrosion-bi3q3) — CC BY 4.0, as listed by the publisher.
- [avinashhm/The-Welding-Defect-Dataset](https://huggingface.co/datasets/avinashhm/The-Welding-Defect-Dataset) — redistribution terms have not been verified from the publisher's listing.
- [khoaliamle/Corrosion_Rust](https://huggingface.co/datasets/khoaliamle/Corrosion_Rust) — MIT, as listed by the publisher.
- [xanoutas/industrial-defects-detection](https://huggingface.co/datasets/xanoutas/industrial-defects-detection) — sample dataset with synthetic imagery tags; public redistribution terms have not been verified.

License metadata was reviewed on 2026-12-23. Source-level and image-level provenance and redistribution permissions require further verification. The project's MIT source-code license does not grant rights over third-party images. See the [expanded acquisition script](../scripts/acquire_and_prepare_expanded_dataset.py) and [dataset quality audit](../final_dataset_quality_audit.md) for preparation details.
