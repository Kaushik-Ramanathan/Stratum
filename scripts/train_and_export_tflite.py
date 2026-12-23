"""
Stratum Industrial Defect Classifier Training & TFLite Optimization Pipeline
- Loads expanded normalized industrial dataset (Train 80%, Val 10%, Test 10% - 900 images)
- Anti-Overfitting Safeguards:
    1. Multi-axis data augmentation (Flips, Rotation, Contrast, Brightness, Zoom)
    2. L2 Weight Regularization (1e-4) & Multi-Stage Dropout (0.4 / 0.3)
    3. Label Smoothing Cross-Entropy (0.1) to prevent overconfidence
    4. ReduceLROnPlateau dynamic decay & EarlyStopping with best-weight restoration
- Converts model to both FP32 and Quantized INT8 TFLite formats
- Benchmarks latency, model size, and quantization degradation
- Deploys production model and labels to app/src/main/assets
"""

import os
import sys
import time
import json
import numpy as np

os.environ['TF_CPP_MIN_LOG_LEVEL'] = '2'

import tensorflow as tf
from sklearn.metrics import classification_report, confusion_matrix, accuracy_score, precision_recall_fscore_support

np.random.seed(42)
tf.random.set_seed(42)

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DATA_DIR = os.path.join(BASE_DIR, "data", "processed")
ASSETS_DIR = os.path.join(BASE_DIR, "app", "src", "main", "assets")
MODELS_DIR = os.path.join(BASE_DIR, "data", "models")

IMAGE_SIZE = (224, 224)
BATCH_SIZE = 16

TAXONOMY = [
    "CORROSION_RUST",
    "STRUCTURAL_CRACK",
    "WELD_DEFECT",
    "SURFACE_DAMAGE",
    "SOUND_EQUIPMENT"
]

def load_datasets():
    print("\n[1/6] Loading stratified datasets (One-Hot Encoded)...", flush=True)
    train_dir = os.path.join(DATA_DIR, "train")
    val_dir = os.path.join(DATA_DIR, "val")
    test_dir = os.path.join(DATA_DIR, "test")

    train_ds = tf.keras.utils.image_dataset_from_directory(
        train_dir,
        class_names=TAXONOMY,
        label_mode="categorical",
        image_size=IMAGE_SIZE,
        batch_size=BATCH_SIZE,
        shuffle=True,
        seed=42
    )

    val_ds = tf.keras.utils.image_dataset_from_directory(
        val_dir,
        class_names=TAXONOMY,
        label_mode="categorical",
        image_size=IMAGE_SIZE,
        batch_size=BATCH_SIZE,
        shuffle=False
    )

    test_ds = tf.keras.utils.image_dataset_from_directory(
        test_dir,
        class_names=TAXONOMY,
        label_mode="categorical",
        image_size=IMAGE_SIZE,
        batch_size=BATCH_SIZE,
        shuffle=False
    )

    # Anti-overfitting Data Augmentation Pipeline applied to training split
    augmentation = tf.keras.Sequential([
        tf.keras.layers.RandomFlip("horizontal_and_vertical"),
        tf.keras.layers.RandomRotation(0.08),
        tf.keras.layers.RandomContrast(0.15),
        tf.keras.layers.RandomBrightness(0.15),
        tf.keras.layers.RandomZoom(0.10)
    ], name="data_augmentation")

    train_ds = train_ds.map(lambda x, y: (augmentation(x, training=True), y), num_parallel_calls=tf.data.AUTOTUNE)
    train_ds = train_ds.prefetch(buffer_size=tf.data.AUTOTUNE)
    val_ds = val_ds.prefetch(buffer_size=tf.data.AUTOTUNE)
    test_ds = test_ds.prefetch(buffer_size=tf.data.AUTOTUNE)

    return train_ds, val_ds, test_ds

def build_regularized_model():
    print("\n[2/6] Building Regularized MobileNetV3-Large Transfer Model...", flush=True)
    
    inputs = tf.keras.Input(shape=(224, 224, 3), name="input_image")
    
    # Preprocessing for MobileNetV3
    x = tf.keras.applications.mobilenet_v3.preprocess_input(inputs)
    
    # 2. Pretrained MobileNetV3 Backbone
    base_model = tf.keras.applications.MobileNetV3Large(
        input_shape=(224, 224, 3),
        include_top=False,
        weights="imagenet"
    )
    base_model.trainable = False  # Start frozen
    
    x = base_model(x, training=False)
    x = tf.keras.layers.GlobalAveragePooling2D(keepdims=True)(x)
    
    # 3. Regularized Fully-Convolutional Projection Head
    x = tf.keras.layers.Dropout(0.4)(x)
    x = tf.keras.layers.Conv2D(
        128, (1, 1),
        activation="relu",
        kernel_regularizer=tf.keras.regularizers.l2(1e-4),
        name="conv_projection"
    )(x)
    x = tf.keras.layers.Dropout(0.3)(x)
    x = tf.keras.layers.Conv2D(
        len(TAXONOMY), (1, 1),
        kernel_regularizer=tf.keras.regularizers.l2(1e-4),
        name="conv_classifier"
    )(x)
    x = tf.keras.layers.Flatten()(x)
    outputs = tf.keras.layers.Softmax(name="defect_probabilities")(x)
    
    model = tf.keras.Model(inputs=inputs, outputs=outputs, name="stratum_defect_net")
    
    # Loss with Label Smoothing to prevent overconfident boundary memorization
    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=1e-3),
        loss=tf.keras.losses.CategoricalCrossentropy(label_smoothing=0.1),
        metrics=["accuracy"]
    )
    
    return model, base_model

def train_model(model, base_model, train_ds, val_ds):
    print("\n[3/6] Training on expanded industrial defect samples...", flush=True)
    
    # Phase 1: Train classification head only (6 epochs)
    print("   --- Phase A: Training classification head (6 epochs, lr=1e-3) ---", flush=True)
    model.fit(
        train_ds,
        validation_data=val_ds,
        epochs=6,
        verbose=1
    )
    
    # Phase 2: Fine-tune top backbone layers with dynamic LR decay and EarlyStopping
    print("\n   --- Phase B: Fine-tuning top backbone layers (up to 12 epochs with EarlyStopping) ---", flush=True)
    base_model.trainable = True
    for layer in base_model.layers[:-30]:
        layer.trainable = False
        
    model.compile(
        optimizer=tf.keras.optimizers.Adam(learning_rate=1e-4),
        loss=tf.keras.losses.CategoricalCrossentropy(label_smoothing=0.1),
        metrics=["accuracy"]
    )
    
    callbacks = [
        tf.keras.callbacks.EarlyStopping(
            monitor="val_loss",
            patience=4,
            restore_best_weights=True,
            verbose=1
        ),
        tf.keras.callbacks.ReduceLROnPlateau(
            monitor="val_loss",
            factor=0.5,
            patience=2,
            min_lr=1e-6,
            verbose=1
        )
    ]
    
    model.fit(
        train_ds,
        validation_data=val_ds,
        epochs=12,
        callbacks=callbacks,
        verbose=1
    )
    
    return model

def evaluate_keras_model(model, test_ds):
    print("\n[4/6] Evaluating on untouched, cleanly isolated test set (90 images)...", flush=True)
    all_preds = []
    all_labels = []
    
    for images, labels in test_ds:
        preds = model.predict(images, verbose=0)
        all_preds.extend(preds)
        all_labels.extend(labels.numpy())
        
    all_preds = np.array(all_preds)
    pred_classes = np.argmax(all_preds, axis=1)
    all_labels = np.array(all_labels)
    true_classes = np.argmax(all_labels, axis=1)
    
    acc = accuracy_score(true_classes, pred_classes)
    prec, rec, f1, _ = precision_recall_fscore_support(true_classes, pred_classes, average="weighted", zero_division=0)
    cm = confusion_matrix(true_classes, pred_classes).tolist()
    report = classification_report(true_classes, pred_classes, target_names=TAXONOMY, output_dict=True, zero_division=0)
    
    print("\n--- TEST SET CLASSIFICATION REPORT (Keras Model) ---", flush=True)
    print(classification_report(true_classes, pred_classes, target_names=TAXONOMY, zero_division=0), flush=True)
    print(f"Confusion Matrix:\n{np.array(cm)}", flush=True)
    
    return {
        "accuracy": float(acc),
        "precision": float(prec),
        "recall": float(rec),
        "f1_score": float(f1),
        "confusion_matrix": cm,
        "classification_report": report
    }

def convert_and_benchmark_tflite(model, test_ds):
    print("\n[5/6] Exporting and Quantizing to TFLite...", flush=True)
    os.makedirs(MODELS_DIR, exist_ok=True)
    os.makedirs(ASSETS_DIR, exist_ok=True)
    
    # 1. FP32 TFLite Conversion
    converter_fp32 = tf.lite.TFLiteConverter.from_keras_model(model)
    tflite_fp32 = converter_fp32.convert()
    fp32_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_fp32.tflite")
    with open(fp32_path, "wb") as f:
        f.write(tflite_fp32)
    fp32_size_mb = len(tflite_fp32) / (1024 * 1024)
    print(f"   Saved FP32 model: {fp32_path} ({fp32_size_mb:.2f} MB)", flush=True)
    
    # 2. Dynamic Range / Weight INT8 Quantization
    converter_quant = tf.lite.TFLiteConverter.from_keras_model(model)
    converter_quant.optimizations = [tf.lite.Optimize.DEFAULT]
    tflite_quant = converter_quant.convert()
    
    quant_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_quantized.tflite")
    with open(quant_path, "wb") as f:
        f.write(tflite_quant)
    quant_size_mb = len(tflite_quant) / (1024 * 1024)
    print(f"   Saved Quantized model: {quant_path} ({quant_size_mb:.2f} MB)", flush=True)
    
    # Deploy production model directly into Android assets
    prod_asset_model = os.path.join(ASSETS_DIR, "stratum_defect_detector.tflite")
    with open(prod_asset_model, "wb") as f:
        f.write(tflite_quant)
    print(f"   Deployed to Android assets: {prod_asset_model}", flush=True)
    
    # Deploy labels
    prod_asset_labels = os.path.join(ASSETS_DIR, "labels.txt")
    with open(prod_asset_labels, "w") as f:
        for cls in TAXONOMY:
            f.write(f"{cls}\n")
    print(f"   Deployed labels to Android assets: {prod_asset_labels}", flush=True)

    # Benchmark Latency & Accuracy
    print("\n[6/6] Benchmarking TFLite latency & quantization trade-offs...", flush=True)
    
    def test_tflite_model(tflite_bytes):
        interpreter = tf.lite.Interpreter(model_content=tflite_bytes)
        interpreter.allocate_tensors()
        input_details = interpreter.get_input_details()
        output_details = interpreter.get_output_details()
        
        # Latency benchmark (50 runs with dummy input)
        dummy = np.random.uniform(0, 255, (1, 224, 224, 3)).astype(np.float32)
        latencies = []
        for _ in range(50):
            t0 = time.perf_counter()
            interpreter.set_tensor(input_details[0]['index'], dummy)
            interpreter.invoke()
            interpreter.get_tensor(output_details[0]['index'])
            latencies.append((time.perf_counter() - t0) * 1000)
            
        avg_lat = np.mean(latencies[5:])  # Warmup discarded
        
        # Test accuracy evaluation on test_ds
        tflite_preds = []
        tflite_true = []
        for images, labels in test_ds:
            for i in range(len(images)):
                img_single = tf.expand_dims(images[i], 0).numpy().astype(np.float32)
                interpreter.set_tensor(input_details[0]['index'], img_single)
                interpreter.invoke()
                out = interpreter.get_tensor(output_details[0]['index'])
                tflite_preds.append(np.argmax(out[0]))
                lbl = labels.numpy()[i]
                if hasattr(lbl, '__len__'):
                    tflite_true.append(np.argmax(lbl))
                else:
                    tflite_true.append(lbl)
                
        tflite_acc = accuracy_score(tflite_true, tflite_preds)
        return avg_lat, tflite_acc
        
    fp32_lat, fp32_acc = test_tflite_model(tflite_fp32)
    quant_lat, quant_acc = test_tflite_model(tflite_quant)
    
    print("\n================ BENCHMARK COMPARISON ================", flush=True)
    print(f"Model format        | File Size | CPU Latency | Test Accuracy", flush=True)
    print(f"--------------------+-----------+-------------+--------------", flush=True)
    print(f"FP32 Baseline       | {fp32_size_mb:6.2f} MB | {fp32_lat:8.2f} ms | {fp32_acc * 100:10.2f}%", flush=True)
    print(f"Quantized (INT8/DR) | {quant_size_mb:6.2f} MB | {quant_lat:8.2f} ms | {quant_acc * 100:10.2f}%", flush=True)
    print(f"Degradation:        | -{(1 - quant_size_mb/fp32_size_mb)*100:.1f}% RAM | {(quant_lat-fp32_lat):+.2f} ms  | {(quant_acc - fp32_acc)*100:+.2f}% Acc", flush=True)
    print("======================================================", flush=True)
    
    return {
        "fp32": {"size_mb": fp32_size_mb, "avg_latency_ms": fp32_lat, "accuracy": fp32_acc},
        "quantized": {"size_mb": quant_size_mb, "avg_latency_ms": quant_lat, "accuracy": quant_acc}
    }

def main():
    train_ds, val_ds, test_ds = load_datasets()
    model, base_model = build_regularized_model()
    model = train_model(model, base_model, train_ds, val_ds)
    eval_metrics = evaluate_keras_model(model, test_ds)
    benchmark_metrics = convert_and_benchmark_tflite(model, test_ds)
    
    full_report = {
        "timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "architecture": "MobileNetV3-Large (Transfer Fine-Tuning + Anti-Overfitting Regularization)",
        "dataset_size": 900,
        "classes": TAXONOMY,
        "anti_overfitting_measures": [
            "Perceptual dHash deduplication across all dataset splits",
            "Multi-axis augmentation (flips, rotation, contrast, brightness, zoom)",
            "L2 weight regularization (1e-4) on projection and classification layers",
            "Multi-stage dropout (0.4 / 0.3)",
            "Label smoothing categorical crossentropy (0.1)",
            "EarlyStopping with restore_best_weights=True monitoring validation loss",
            "ReduceLROnPlateau dynamic decay"
        ],
        "evaluation_metrics": eval_metrics,
        "benchmark_comparison": benchmark_metrics
    }
    
    report_file = os.path.join(BASE_DIR, "data", "training_evaluation_report.json")
    with open(report_file, "w") as f:
        json.dump(full_report, f, indent=2)
    print(f"\nTraining & Evaluation report saved to: {report_file}", flush=True)

if __name__ == "__main__":
    main()
