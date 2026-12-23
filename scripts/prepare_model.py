"""
Stratum Model Preparation Script

Downloads MobileNetV3 from TensorFlow Hub, removes the classification head,
keeps only the feature extractor, and exports as a quantized TFLite model.

Usage:
    pip install tensorflow tensorflow-hub numpy Pillow
    python prepare_model.py

Output:
    ../app/src/main/assets/backbone.tflite
"""

import os
import numpy as np

os.environ['TF_CPP_MIN_LOG_LEVEL'] = '2'

import tensorflow as tf
import tensorflow_hub as hub


def download_and_convert():
    print("=" * 60)
    print("Stratum Model Preparation")
    print("=" * 60)

    # --- Step 1: Load MobileNetV3-Large as feature extractor ---
    print("\n[1/4] Loading MobileNetV3-Large feature extractor...")

    # Use the feature vector model (no classification head)
    # Output: 1280-dim feature vector
    # We need the spatial features (before global avg pool), so we build manually.

    base_model = tf.keras.applications.MobileNetV3Large(
        input_shape=(224, 224, 3),
        include_top=False,        # No classification head
        weights='imagenet',
        pooling=None              # Keep spatial features (7x7x960)
    )
    base_model.trainable = False

    print(f"   Backbone output shape: {base_model.output_shape}")
    print(f"   Parameters: {base_model.count_params():,}")

    # --- Step 2: Create feature extractor model ---
    print("\n[2/4] Creating feature extractor model...")

    # MobileNetV3-Large without top gives (batch, 7, 7, 960)
    # We output this spatial feature map directly
    feature_extractor = tf.keras.Model(
        inputs=base_model.input,
        outputs=base_model.output,
        name="stratum_backbone"
    )

    # Verify with dummy input
    dummy_input = np.random.randn(1, 224, 224, 3).astype(np.float32)
    dummy_output = feature_extractor.predict(dummy_input, verbose=0)
    spatial_h, spatial_w, channels = dummy_output.shape[1:]
    print(f"   Spatial features: {spatial_h}x{spatial_w}x{channels}")
    print(f"   Feature vector dim (after avg pool): {channels}")

    # --- Step 3: Convert to TFLite with INT8 quantization ---
    print("\n[3/4] Converting to TFLite (INT8 quantized)...")

    def representative_dataset():
        """Generate representative data for quantization calibration."""
        for _ in range(100):
            yield [np.random.randn(1, 224, 224, 3).astype(np.float32)]

    converter = tf.lite.TFLiteConverter.from_keras_model(feature_extractor)
    converter.optimizations = [tf.lite.Optimize.DEFAULT]
    converter.representative_dataset = representative_dataset
    # Use float16 quantization for better accuracy (still smaller than float32)
    converter.target_spec.supported_types = [tf.float16]
    
    tflite_model = converter.convert()
    
    model_size_mb = len(tflite_model) / (1024 * 1024)
    print(f"   TFLite model size: {model_size_mb:.1f} MB")

    # --- Step 4: Save ---
    print("\n[4/4] Saving model...")
    
    output_dir = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
    os.makedirs(output_dir, exist_ok=True)
    
    output_path = os.path.join(output_dir, "backbone.tflite")
    with open(output_path, 'wb') as f:
        f.write(tflite_model)
    
    print(f"   Saved to: {os.path.abspath(output_path)}")
    
    # --- Verify ---
    print("\n[Verify] Loading TFLite model and running inference...")
    interpreter = tf.lite.Interpreter(model_path=output_path)
    interpreter.allocate_tensors()
    
    input_details = interpreter.get_input_details()
    output_details = interpreter.get_output_details()
    
    print(f"   Input:  {input_details[0]['shape']} {input_details[0]['dtype']}")
    print(f"   Output: {output_details[0]['shape']} {output_details[0]['dtype']}")
    
    # Test inference
    test_input = np.random.randn(*input_details[0]['shape']).astype(np.float32)
    interpreter.set_tensor(input_details[0]['index'], test_input)
    interpreter.invoke()
    test_output = interpreter.get_tensor(output_details[0]['index'])
    print(f"   Test output shape: {test_output.shape}")
    
    print("\n" + "=" * 60)
    print("Model preparation complete!")
    print(f"  Backbone: {output_path}")
    print(f"  Spatial output: {spatial_h}x{spatial_w}x{channels}")
    print(f"  Model size: {model_size_mb:.1f} MB")
    print(f"  Adapter: Implemented in Kotlin (LoraAdapter.kt)")
    print("=" * 60)


if __name__ == "__main__":
    download_and_convert()
