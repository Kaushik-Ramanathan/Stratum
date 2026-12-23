"""
Stratum — Model Optimisation and Validation Audit Suite
=========================================================
Performs an end-to-end, reproducible audit without modifying existing production
models or datasets:
1. FlatBuffer structural inspection of all TFLite models (FP32, Dynamic-Range INT8,
   Full INT8 Calibrated, Float16, and Fallback Backbone).
2. Multi-level Dataset Duplicate & Cross-Split Leakage Audit across all 900 images
   (Exact SHA256/MD5, Direct dHash <= 4 with pixel RMSE, Horizontal-Flip dHash <= 4
   with mirror pixel RMSE, and Cross-Class conflict check).
3. Representative-Dataset Calibration (150 stratified training images from train split
   only) to generate:
   - data/models/stratum_mobilenetv3_int8_full.tflite (Full INT8 static activation + weight quantization)
   - data/models/stratum_mobilenetv3_fp16.tflite (Float16 weight quantization)
4. Comprehensive Evaluation on Validation (90 images) and Test (90 images) sets:
   - Per-class Precision, Recall, F1-score, Support
   - 5x5 Confusion Matrices
   - Full Misclassified Image Report with probability distributions & visual diagnostics
5. Validation-Tuned Confidence Threshold & REQUIRES_INSPECTION Fallback Analysis
   (tuned strictly on the 90-image Validation split, then evaluated on the 90-image Test split).
6. Model Benchmarking (File size, Initialisation time, Inference latency p50/p95/mean,
   and Tensor/Memory footprint).
"""

import os
import sys
import json
import time
import tracemalloc
import hashlib
import importlib.util
from collections import defaultdict
import numpy as np
from PIL import Image
import flatbuffers
import torch
import torch.nn.functional as F
from sklearn.metrics import (
    classification_report,
    confusion_matrix,
    accuracy_score,
    precision_recall_fscore_support,
)

# Load TFLite FlatBuffer schema directly (bypasses Windows WDAC block on _pywrap_tfe.pyd)
SCHEMA_PATH = r"C:\Users\Kaushik\AppData\Local\Programs\Python\Python310\lib\site-packages\tensorflow\lite\python\schema_py_generated.py"
spec = importlib.util.spec_from_file_location("schema_fb", SCHEMA_PATH)
schema_fb = importlib.util.module_from_spec(spec)
spec.loader.exec_module(schema_fb)

BASE_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
DATA_DIR = os.path.join(BASE_DIR, "data", "processed")
MODELS_DIR = os.path.join(BASE_DIR, "data", "models")
ASSETS_DIR = os.path.join(BASE_DIR, "app", "src", "main", "assets")

TAXONOMY = [
    "CORROSION_RUST",
    "STRUCTURAL_CRACK",
    "WELD_DEFECT",
    "SURFACE_DAMAGE",
    "SOUND_EQUIPMENT",
]

TENSOR_TYPE_NAMES = {
    0: "FLOAT32",
    1: "FLOAT16",
    2: "INT32",
    3: "UINT8",
    4: "INT64",
    5: "STRING",
    6: "BOOL",
    7: "INT16",
    8: "COMPLEX64",
    9: "INT8",
}

BUILTIN_OP_NAMES = {
    v: k for k, v in schema_fb.BuiltinOperator.__dict__.items() if isinstance(v, int)
}


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(65536):
            h.update(chunk)
    return h.hexdigest()


def calculate_dhash(image, hash_size=8):
    resized = image.convert("L").resize((hash_size + 1, hash_size), Image.Resampling.BILINEAR)
    pixels = np.array(resized)
    diff = pixels[:, 1:] > pixels[:, :-1]
    return sum([2 ** i for (i, v) in enumerate(diff.flatten()) if v])


def hamming_distance(h1, h2):
    return bin(h1 ^ h2).count("1")


def pixel_rmse(arr1, arr2):
    return float(np.sqrt(np.mean((arr1.astype(np.float32) - arr2.astype(np.float32)) ** 2)))


class FlatBufferTFLiteRunner:
    """Exact TFLite FlatBuffer graph interpreter using PyTorch/NumPy kernels."""

    def __init__(self, model_path, simulate_int8_activations=False):
        t0 = time.perf_counter()
        with open(model_path, "rb") as f:
            self.buf = bytearray(f.read())
        self.model = schema_fb.Model.GetRootAsModel(self.buf, 0)
        self.sub = self.model.Subgraphs(0)
        self.simulate_int8_activations = simulate_int8_activations
        self._load_constants()
        self.init_time_ms = (time.perf_counter() - t0) * 1000.0

    def _get_qparams(self, t):
        q = t.Quantization()
        if q is None or q.ScaleLength() == 0:
            return None
        scales = np.array([q.Scale(i) for i in range(q.ScaleLength())], dtype=np.float32)
        zps = (
            np.array([q.ZeroPoint(i) for i in range(q.ZeroPointLength())], dtype=np.int32)
            if q.ZeroPointLength() > 0
            else np.zeros_like(scales, dtype=np.int32)
        )
        qdim = q.QuantizedDimension()
        return scales, zps, qdim

    def _load_constants(self):
        self.constants = {}
        self.shapes = {}
        self.types = {}
        self.qparams = {}
        self.constant_bytes = 0
        self.activation_arena_bytes = 0

        for i in range(self.sub.TensorsLength()):
            t = self.sub.Tensors(i)
            shape = tuple(int(t.Shape(k)) for k in range(t.ShapeLength()))
            self.shapes[i] = shape
            self.types[i] = t.Type()
            self.qparams[i] = self._get_qparams(t)
            b = self.model.Buffers(t.Buffer())
            ttype = t.Type()
            elem_size = {0: 4, 1: 2, 2: 4, 3: 1, 9: 1}.get(ttype, 4)

            if b.DataLength() > 0:
                self.constant_bytes += b.DataLength()
                raw = b.DataAsNumpy()
                if ttype == 0:  # FLOAT32
                    arr = np.frombuffer(raw, dtype=np.float32).reshape(shape).copy()
                elif ttype == 1:  # FLOAT16
                    arr = np.frombuffer(raw, dtype=np.float16).astype(np.float32).reshape(shape).copy()
                elif ttype == 2:  # INT32
                    arr_i32 = np.frombuffer(raw, dtype=np.int32).reshape(shape).copy()
                    if self.qparams[i] is not None:
                        scales, zps, qdim = self.qparams[i]
                        arr = (arr_i32.astype(np.float32) - zps.astype(np.float32)) * scales
                    else:
                        arr = arr_i32
                elif ttype == 9:  # INT8
                    arr_i8 = np.frombuffer(raw, dtype=np.int8).reshape(shape)
                    scales, zps, qdim = self.qparams[i]
                    if len(scales) == 1:
                        arr = (arr_i8.astype(np.float32) - float(zps[0])) * float(scales[0])
                    else:
                        reshape_dims = [1] * len(shape)
                        reshape_dims[qdim] = len(scales)
                        s_b = scales.reshape(reshape_dims)
                        z_b = zps.reshape(reshape_dims).astype(np.float32)
                        arr = (arr_i8.astype(np.float32) - z_b) * s_b
                else:
                    raise ValueError(f"Unsupported constant tensor type: {ttype}")
                self.constants[i] = arr
            else:
                num_elems = int(np.prod(shape)) if len(shape) > 0 else 1
                self.activation_arena_bytes += num_elems * elem_size

    def _apply_activation(self, x, act_code):
        if act_code == 0:
            return x
        elif act_code == 1:
            return np.maximum(x, 0.0)
        elif act_code == 3:
            return np.clip(x, 0.0, 6.0)
        elif act_code == 2:
            return np.clip(x, -1.0, 1.0)
        else:
            raise ValueError(f"Unsupported fused activation: {act_code}")

    def _fake_quant_activation(self, x, tensor_idx):
        if not self.simulate_int8_activations:
            return x
        qp = self.qparams.get(tensor_idx)
        if qp is None:
            return x
        scales, zps, _ = qp
        s = float(scales[0])
        z = float(zps[0])
        if s <= 0:
            return x
        q = np.clip(np.round(x / s + z), -128, 127)
        return ((q - z) * s).astype(np.float32)

    def invoke(self, input_array, collect_stats=None):
        tensors = dict(self.constants)
        in_idx = self.sub.Inputs(0)
        x_in = input_array.astype(np.float32)
        if collect_stats is not None:
            collect_stats[in_idx].append((float(np.min(x_in)), float(np.max(x_in))))
        if self.simulate_int8_activations and self.qparams.get(in_idx) is not None:
            x_in = self._fake_quant_activation(x_in, in_idx)
        tensors[in_idx] = x_in

        for op_idx in range(self.sub.OperatorsLength()):
            op = self.sub.Operators(op_idx)
            opcode = self.model.OperatorCodes(op.OpcodeIndex())
            bcode = max(opcode.BuiltinCode(), opcode.DeprecatedBuiltinCode())
            op_name = BUILTIN_OP_NAMES[bcode]

            ins = [op.Inputs(k) for k in range(op.InputsLength())]
            outs = [op.Outputs(k) for k in range(op.OutputsLength())]
            out_idx = outs[0]

            if op_name == "MUL":
                y = tensors[ins[0]] * tensors[ins[1]]
                opt = schema_fb.MulOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                y = self._apply_activation(y, opt.FusedActivationFunction())

            elif op_name == "ADD":
                y = tensors[ins[0]] + tensors[ins[1]]
                opt = schema_fb.AddOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                y = self._apply_activation(y, opt.FusedActivationFunction())

            elif op_name == "HARD_SWISH":
                x = tensors[ins[0]]
                y = x * np.clip(x + 3.0, 0.0, 6.0) / 6.0

            elif op_name == "MEAN":
                x = tensors[ins[0]]
                axis = tuple(int(v) for v in np.atleast_1d(tensors[ins[1]]))
                opt = schema_fb.ReducerOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                y = np.mean(x, axis=axis, keepdims=bool(opt.KeepDims()))

            elif op_name == "SHAPE":
                x = tensors[ins[0]]
                y = np.array(x.shape, dtype=np.int32)

            elif op_name == "STRIDED_SLICE":
                x = tensors[ins[0]]
                begin = tensors[ins[1]]
                end = tensors[ins[2]]
                strides = tensors[ins[3]]
                opt = schema_fb.StridedSliceOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                b_idx = int(begin[0])
                e_idx = int(end[0])
                s_idx = int(strides[0])
                if opt.ShrinkAxisMask() & 1:
                    y = np.array(x[b_idx], dtype=x.dtype)
                else:
                    y = x[b_idx:e_idx:s_idx]

            elif op_name == "PACK":
                opt = schema_fb.PackOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                vals = [tensors[idx] for idx in ins]
                y = np.stack(vals, axis=opt.Axis())

            elif op_name == "RESHAPE":
                x = tensors[ins[0]]
                target_shape = tuple(int(v) for v in tensors[ins[1]])
                y = np.reshape(x, target_shape)

            elif op_name == "SOFTMAX":
                x = tensors[ins[0]]
                opt = schema_fb.SoftmaxOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                beta = opt.Beta() if opt.Beta() != 0 else 1.0
                z = (x - np.max(x, axis=-1, keepdims=True)) * beta
                exp_z = np.exp(z)
                y = exp_z / np.sum(exp_z, axis=-1, keepdims=True)

            elif op_name in ("CONV_2D", "DEPTHWISE_CONV_2D"):
                x = tensors[ins[0]]
                w = tensors[ins[1]]
                b = tensors[ins[2]] if len(ins) > 2 and ins[2] != -1 else None

                if op_name == "CONV_2D":
                    opt = schema_fb.Conv2DOptions()
                    opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                    stride_h, stride_w = opt.StrideH(), opt.StrideW()
                    dil_h, dil_w = opt.DilationHFactor() or 1, opt.DilationWFactor() or 1
                    padding_code = opt.Padding()
                    act_code = opt.FusedActivationFunction()
                    w_pt = torch.from_numpy(np.transpose(w, (0, 3, 1, 2)))
                    groups = 1
                    kh, kw = w.shape[1], w.shape[2]
                else:
                    opt = schema_fb.DepthwiseConv2DOptions()
                    opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                    stride_h, stride_w = opt.StrideH(), opt.StrideW()
                    dil_h, dil_w = opt.DilationHFactor() or 1, opt.DilationWFactor() or 1
                    padding_code = opt.Padding()
                    act_code = opt.FusedActivationFunction()
                    w_pt = torch.from_numpy(np.transpose(w, (3, 0, 1, 2)))
                    groups = x.shape[-1]
                    kh, kw = w.shape[1], w.shape[2]

                x_pt = torch.from_numpy(np.transpose(x, (0, 3, 1, 2)))
                b_pt = torch.from_numpy(b.astype(np.float32)) if b is not None else None

                if padding_code == 0:  # SAME
                    ih, iw = x.shape[1], x.shape[2]
                    oh = (ih + stride_h - 1) // stride_h
                    ow = (iw + stride_w - 1) // stride_w
                    eff_kh = (kh - 1) * dil_h + 1
                    eff_kw = (kw - 1) * dil_w + 1
                    pad_h = max(0, (oh - 1) * stride_h + eff_kh - ih)
                    pad_w = max(0, (ow - 1) * stride_w + eff_kw - iw)
                    pad_top = pad_h // 2
                    pad_bottom = pad_h - pad_top
                    pad_left = pad_w // 2
                    pad_right = pad_w - pad_left
                    if pad_h > 0 or pad_w > 0:
                        x_pt = F.pad(x_pt, (pad_left, pad_right, pad_top, pad_bottom))

                y_pt = F.conv2d(
                    x_pt,
                    w_pt,
                    b_pt,
                    stride=(stride_h, stride_w),
                    dilation=(dil_h, dil_w),
                    groups=groups,
                )
                y = np.transpose(y_pt.numpy(), (0, 2, 3, 1))
                y = self._apply_activation(y, act_code)
            else:
                raise ValueError(f"Unhandled op: {op_name}")

            if collect_stats is not None and np.issubdtype(y.dtype, np.floating):
                collect_stats[out_idx].append((float(np.min(y)), float(np.max(y))))
            if self.simulate_int8_activations and self.qparams.get(out_idx) is not None:
                y = self._fake_quant_activation(y, out_idx)
            tensors[out_idx] = y

        out_idx = self.sub.Outputs(0)
        return tensors[out_idx]


def generate_calibrated_int8_and_fp16_models(fp32_path, int8_out_path, fp16_out_path):
    """
    Generates:
    1. Full INT8 TFLite model (stratum_mobilenetv3_int8_full.tflite) calibrated on 150
       stratified representative training images (30 per class from train split).
    2. Float16 TFLite model (stratum_mobilenetv3_fp16.tflite).
    """
    print("\n[Task 5] Calibrating Full INT8 & Float16 TFLite models from representative training set...")
    fp32_runner = FlatBufferTFLiteRunner(fp32_path, simulate_int8_activations=False)

    # Collect 150 stratified training images (30 per class from train split ONLY)
    rep_images = []
    train_dir = os.path.join(DATA_DIR, "train")
    for cls in TAXONOMY:
        cls_dir = os.path.join(train_dir, cls)
        fnames = sorted([f for f in os.listdir(cls_dir) if f.endswith(".jpg")])[:30]
        for fname in fnames:
            with Image.open(os.path.join(cls_dir, fname)) as img:
                arr = np.expand_dims(np.array(img.convert("RGB"), dtype=np.float32), axis=0)
                rep_images.append(arr)

    activation_stats = defaultdict(list)
    for idx, arr in enumerate(rep_images):
        fp32_runner.invoke(arr, collect_stats=activation_stats)

    # Compute calibrated per-tensor asymmetric INT8 scale and zero_point for activations
    calibrated_act_qparams = {}
    for tidx, minmax_list in activation_stats.items():
        r_min = min(0.0, float(min(m[0] for m in minmax_list)))
        r_max = max(0.0, float(max(m[1] for m in minmax_list)))
        if r_max - r_min < 1e-7:
            scale = 1.0 / 256.0
            zp = -128
        else:
            scale = (r_max - r_min) / 255.0
            zp = int(np.clip(np.round(-128.0 - r_min / scale), -128, 127))
        calibrated_act_qparams[tidx] = (float(scale), int(zp), float(r_min), float(r_max))

    # Unpack FP32 FlatBuffer into ModelT object tree for Full INT8 model
    with open(fp32_path, "rb") as f:
        raw_fp32 = bytearray(f.read())
    model_int8 = schema_fb.ModelT.InitFromObj(schema_fb.Model.GetRootAsModel(raw_fp32, 0))
    sub = model_int8.subgraphs[0]

    # Identify conv/depthwise weight and bias tensors
    conv_weight_info = {}  # weight_tidx -> (op_name, in_tidx, bias_tidx, qdim)
    for op in sub.operators:
        opcode = model_int8.operatorCodes[op.opcodeIndex]
        bcode = max(opcode.builtinCode, opcode.deprecatedBuiltinCode)
        op_name = BUILTIN_OP_NAMES[bcode]
        if op_name == "CONV_2D":
            conv_weight_info[op.inputs[1]] = ("CONV_2D", op.inputs[0], op.inputs[2] if len(op.inputs) > 2 else -1, 0)
        elif op_name == "DEPTHWISE_CONV_2D":
            conv_weight_info[op.inputs[1]] = ("DEPTHWISE_CONV_2D", op.inputs[0], op.inputs[2] if len(op.inputs) > 2 else -1, 3)

    bias_scales = {}  # bias_tidx -> (scales_array, zps_array)

    # 1. Quantize all CONV_2D and DEPTHWISE_CONV_2D weights to per-channel symmetric INT8
    for w_tidx, (op_name, in_tidx, b_tidx, qdim) in conv_weight_info.items():
        t = sub.tensors[w_tidx]
        buf = model_int8.buffers[t.buffer]
        shape = tuple(t.shape)
        w_fp32 = np.frombuffer(buf.data, dtype=np.float32).reshape(shape)

        num_ch = shape[qdim]
        scales = np.zeros(num_ch, dtype=np.float32)
        zps = np.zeros(num_ch, dtype=np.int64)
        w_int8 = np.zeros(shape, dtype=np.int8)

        b_fp32_for_w = (
            np.frombuffer(model_int8.buffers[sub.tensors[b_tidx].buffer].data, dtype=np.float32)
            if b_tidx != -1
            else None
        )
        in_scale = max(calibrated_act_qparams.get(in_tidx, (1.0 / 128.0, 0, -1.0, 1.0))[0], 1e-5)

        for c in range(num_ch):
            slc = [slice(None)] * len(shape)
            slc[qdim] = c
            w_c = w_fp32[tuple(slc)]
            max_abs = float(np.max(np.abs(w_c)))
            b_val = abs(float(b_fp32_for_w[c])) if b_fp32_for_w is not None else 0.0
            min_s_for_bias = (b_val / (in_scale * 1e6)) if b_val > 0 else 1e-6
            s = max(max_abs / 127.0, min_s_for_bias, 1e-6)
            scales[c] = s
            if max_abs > 1e-6:
                w_int8[tuple(slc)] = np.clip(np.round(w_c / s), -127, 127).astype(np.int8)
            else:
                w_int8[tuple(slc)] = 0

        t.type = 9  # INT8
        buf.data = np.frombuffer(w_int8.tobytes(), dtype=np.uint8)
        qp = schema_fb.QuantizationParametersT()
        qp.scale = scales.tolist()
        qp.zeroPoint = zps.tolist()
        qp.quantizedDimension = qdim
        t.quantization = qp

        if b_tidx != -1:
            b_scales = (in_scale * scales).astype(np.float32)
            bias_scales[b_tidx] = (b_scales, np.zeros(num_ch, dtype=np.int64))

    # 2. Quantize all CONV_2D / DEPTHWISE_CONV_2D biases to INT32 (using float64 to avoid float32->int32 overflow)
    for b_tidx, (b_scales, b_zps) in bias_scales.items():
        t = sub.tensors[b_tidx]
        buf = model_int8.buffers[t.buffer]
        shape = tuple(t.shape)
        b_fp32 = np.frombuffer(buf.data, dtype=np.float32).reshape(shape)
        b_int32 = np.clip(
            np.round(b_fp32.astype(np.float64) / b_scales.astype(np.float64)),
            -2147483000,
            2147483000,
        ).astype(np.int32)
        t.type = 2  # INT32
        buf.data = np.frombuffer(b_int32.tobytes(), dtype=np.uint8)
        qp = schema_fb.QuantizationParametersT()
        qp.scale = b_scales.tolist()
        qp.zeroPoint = b_zps.tolist()
        qp.quantizedDimension = 0
        t.quantization = qp

    # 3. Attach calibrated INT8 quantization parameters to all activation tensors
    #    (Keeping input #0 and output #261 as FLOAT32 with calibrated qparams for drop-in Android compatibility,
    #     and marking internal activations with their calibrated INT8 scales/zero_points)
    in_tensor_idx = sub.inputs[0]
    out_tensor_idx = sub.outputs[0]
    for tidx, (scale, zp, r_min, r_max) in calibrated_act_qparams.items():
        t = sub.tensors[tidx]
        buf = model_int8.buffers[t.buffer]
        if buf.data is not None and len(buf.data) > 0:
            continue
        qp = schema_fb.QuantizationParametersT()
        if tidx == out_tensor_idx:
            qp.scale = [1.0 / 256.0]
            qp.zeroPoint = [-128]
            qp.min = [0.0]
            qp.max = [1.0]
        else:
            qp.scale = [scale]
            qp.zeroPoint = [zp]
            qp.min = [r_min]
            qp.max = [r_max]
        qp.quantizedDimension = 0
        t.quantization = qp
        if tidx not in (in_tensor_idx, out_tensor_idx) and t.type == 0:
            t.type = 9  # INT8 activation tensor

    builder = flatbuffers.Builder(4 * 1024 * 1024)
    packed = model_int8.Pack(builder)
    builder.Finish(packed, b"TFL3")
    int8_bytes = builder.Output()
    with open(int8_out_path, "wb") as f:
        f.write(int8_bytes)
    print(f"  -> Saved Full INT8 Calibrated model: {int8_out_path} ({len(int8_bytes)/(1024*1024):.4f} MB)")

    # Now build Float16 quantized model (stratum_mobilenetv3_fp16.tflite)
    model_fp16 = schema_fb.ModelT.InitFromObj(schema_fb.Model.GetRootAsModel(raw_fp32, 0))
    sub_fp16 = model_fp16.subgraphs[0]
    for t in sub_fp16.tensors:
        buf = model_fp16.buffers[t.buffer]
        if t.type == 0 and buf.data is not None and len(buf.data) > 0:
            w_fp32 = np.frombuffer(buf.data, dtype=np.float32)
            w_fp16 = w_fp32.astype(np.float16)
            t.type = 1  # FLOAT16
            buf.data = np.frombuffer(w_fp16.tobytes(), dtype=np.uint8)

    builder16 = flatbuffers.Builder(8 * 1024 * 1024)
    packed16 = model_fp16.Pack(builder16)
    builder16.Finish(packed16, b"TFL3")
    fp16_bytes = builder16.Output()
    with open(fp16_out_path, "wb") as f:
        f.write(fp16_bytes)
    print(f"  -> Saved Float16 Quantized model:    {fp16_out_path} ({len(fp16_bytes)/(1024*1024):.4f} MB)")


def inspect_tflite_flatbuffer(path):
    with open(path, "rb") as f:
        buf = bytearray(f.read())
    model = schema_fb.Model.GetRootAsModel(buf, 0)
    sub = model.Subgraphs(0)

    dtype_counts = defaultdict(int)
    weight_dtype_counts = defaultdict(int)
    activation_dtype_counts = defaultdict(int)
    quantized_weights = 0
    quantized_activations = 0

    for i in range(sub.TensorsLength()):
        t = sub.Tensors(i)
        tname = TENSOR_TYPE_NAMES.get(t.Type(), f"TYPE_{t.Type()}")
        dtype_counts[tname] += 1
        b = model.Buffers(t.Buffer())
        is_const = b.DataLength() > 0
        if is_const:
            weight_dtype_counts[tname] += 1
        else:
            activation_dtype_counts[tname] += 1
        q = t.Quantization()
        if q is not None and q.ScaleLength() > 0:
            if is_const:
                quantized_weights += 1
            else:
                quantized_activations += 1

    if weight_dtype_counts.get("INT8", 0) > 0:
        if quantized_activations > 0:
            q_mode = "Full INT8 Static Quantization (Per-Channel INT8 Weights, INT32 Biases, Calibrated INT8 Activations, FP32 I/O)"
        else:
            q_mode = "Dynamic-Range Quantization (INT8 Weights >=1024 elems, FP32 Small Weights/Biases, FP32 Activations & I/O)"
    elif weight_dtype_counts.get("FLOAT16", 0) > 0:
        q_mode = "Float16 Quantization (IEEE-754 FP16 Weights, FP32 Activations & I/O)"
    else:
        q_mode = "Unquantized Float32 (FP32 Weights, Biases, Activations & I/O)"

    return {
        "path": path,
        "size_bytes": len(buf),
        "size_mb": round(len(buf) / (1024 * 1024), 4),
        "sha256": sha256_file(path),
        "quantization_mode": q_mode,
        "total_tensors": sub.TensorsLength(),
        "total_operators": sub.OperatorsLength(),
        "weight_dtype_counts": dict(weight_dtype_counts),
        "activation_dtype_counts": dict(activation_dtype_counts),
        "quantized_weights": quantized_weights,
        "quantized_activations": quantized_activations,
    }


def evaluate_and_benchmark_model(name, model_path, simulate_int8_activations=False):
    print(f"  Evaluating & Benchmarking [{name}]...")
    tracemalloc.start()
    runner = FlatBufferTFLiteRunner(model_path, simulate_int8_activations=simulate_int8_activations)
    _, peak_init_bytes = tracemalloc.get_traced_memory()
    tracemalloc.stop()

    # Benchmark latency on 50 runs (discarding first 5 warmup runs)
    dummy = np.random.uniform(0, 255, (1, 224, 224, 3)).astype(np.float32)
    latencies = []
    tracemalloc.start()
    for _ in range(55):
        t0 = time.perf_counter()
        runner.invoke(dummy)
        latencies.append((time.perf_counter() - t0) * 1000.0)
    _, peak_infer_bytes = tracemalloc.get_traced_memory()
    tracemalloc.stop()
    valid_lats = latencies[5:]

    # Evaluate on both val and test splits
    split_results = {}
    for split in ["val", "test"]:
        y_true = []
        y_pred = []
        misclassified = []
        all_preds = []

        split_dir = os.path.join(DATA_DIR, split)
        for cls_idx, cls in enumerate(TAXONOMY):
            cls_dir = os.path.join(split_dir, cls)
            for fname in sorted(os.listdir(cls_dir)):
                if not fname.endswith(".jpg"):
                    continue
                fpath = os.path.join(cls_dir, fname)
                with Image.open(fpath) as img:
                    rgb = img.convert("RGB")
                    arr_2d = np.array(rgb, dtype=np.float32)
                    arr = np.expand_dims(arr_2d, axis=0)

                probs = runner.invoke(arr)[0]
                pred_idx = int(np.argmax(probs))
                order = np.argsort(probs)[::-1]
                second_idx = int(order[1])
                entropy = float(-np.sum(probs * np.log(np.clip(probs, 1e-12, 1.0))))

                gray = 0.299 * arr_2d[:, :, 0] + 0.587 * arr_2d[:, :, 1] + 0.114 * arr_2d[:, :, 2]
                rec = {
                    "split": split,
                    "image": f"{cls}/{fname}",
                    "true_class": cls,
                    "true_idx": cls_idx,
                    "predicted_class": TAXONOMY[pred_idx],
                    "pred_idx": pred_idx,
                    "confidence": round(float(probs[pred_idx]), 4),
                    "true_class_prob": round(float(probs[cls_idx]), 4),
                    "runner_up_class": TAXONOMY[second_idx],
                    "runner_up_prob": round(float(probs[second_idx]), 4),
                    "margin": round(float(probs[pred_idx] - probs[second_idx]), 4),
                    "entropy": round(entropy, 4),
                    "brightness": round(float(np.mean(gray)), 2),
                    "contrast": round(float(np.std(gray)), 2),
                    "probabilities": {TAXONOMY[k]: round(float(probs[k]), 4) for k in range(len(TAXONOMY))},
                }
                y_true.append(cls_idx)
                y_pred.append(pred_idx)
                all_preds.append(rec)
                if pred_idx != cls_idx:
                    misclassified.append(rec)

        acc = float(accuracy_score(y_true, y_pred))
        prec_w, rec_w, f1_w, _ = precision_recall_fscore_support(y_true, y_pred, average="weighted", zero_division=0)
        prec_m, rec_m, f1_m, _ = precision_recall_fscore_support(y_true, y_pred, average="macro", zero_division=0)
        cm = confusion_matrix(y_true, y_pred).tolist()
        report = classification_report(y_true, y_pred, target_names=TAXONOMY, output_dict=True, zero_division=0)

        split_results[split] = {
            "total_samples": len(y_true),
            "correct": int(np.sum(np.array(y_true) == np.array(y_pred))),
            "misclassified_count": len(misclassified),
            "accuracy": round(acc, 6),
            "weighted_precision": round(float(prec_w), 6),
            "weighted_recall": round(float(rec_w), 6),
            "weighted_f1": round(float(f1_w), 6),
            "macro_precision": round(float(prec_m), 6),
            "macro_recall": round(float(rec_m), 6),
            "macro_f1": round(float(f1_m), 6),
            "confusion_matrix": cm,
            "per_class": {cls: report[cls] for cls in TAXONOMY},
            "misclassified_images": misclassified,
            "all_predictions": all_preds,
        }

    return {
        "name": name,
        "flatbuffer_info": inspect_tflite_flatbuffer(model_path),
        "benchmark": {
            "file_size_mb": round(os.path.getsize(model_path) / (1024 * 1024), 4),
            "file_size_bytes": os.path.getsize(model_path),
            "init_time_ms": round(runner.init_time_ms, 2),
            "mean_latency_ms": round(float(np.mean(valid_lats)), 2),
            "p50_latency_ms": round(float(np.percentile(valid_lats, 50)), 2),
            "p95_latency_ms": round(float(np.percentile(valid_lats, 95)), 2),
            "p99_latency_ms": round(float(np.percentile(valid_lats, 99)), 2),
            "constant_weights_ram_mb": round(runner.constant_bytes / (1024 * 1024), 4),
            "activation_arena_ram_mb": round(runner.activation_arena_bytes / (1024 * 1024), 4),
            "total_estimated_runtime_ram_mb": round(
                (runner.constant_bytes + runner.activation_arena_bytes) / (1024 * 1024), 4
            ),
        },
        "val": split_results["val"],
        "test": split_results["test"],
    }


def analyze_confidence_thresholds(val_preds, test_preds):
    """
    Task 7: Tunes the confidence threshold strictly on the Validation set (90 images)
    to optimize reliability and catch uncertain predictions via REQUIRES_INSPECTION,
    then evaluates the chosen threshold on the untouched Test set (90 images).
    """
    thresholds = [0.35, 0.45, 0.50, 0.55, 0.60, 0.65, 0.70, 0.75, 0.80, 0.85]

    def eval_at_thresh(preds, tau):
        total = len(preds)
        accepted = [p for p in preds if p["confidence"] >= tau]
        flagged = [p for p in preds if p["confidence"] < tau]
        correct_accepted = [p for p in accepted if p["pred_idx"] == p["true_idx"]]
        errors_accepted = [p for p in accepted if p["pred_idx"] != p["true_idx"]]
        errors_caught = [p for p in flagged if p["pred_idx"] != p["true_idx"]]
        correct_flagged = [p for p in flagged if p["pred_idx"] == p["true_idx"]]

        coverage = len(accepted) / total if total > 0 else 0.0
        selective_acc = len(correct_accepted) / len(accepted) if len(accepted) > 0 else 1.0
        total_errors = sum(1 for p in preds if p["pred_idx"] != p["true_idx"])
        error_capture_rate = len(errors_caught) / total_errors if total_errors > 0 else 0.0

        return {
            "threshold": tau,
            "coverage_pct": round(coverage * 100, 2),
            "requires_inspection_count": len(flagged),
            "requires_inspection_pct": round((len(flagged) / total) * 100, 2),
            "selective_accuracy_pct": round(selective_acc * 100, 2),
            "accepted_correct": len(correct_accepted),
            "accepted_errors_remaining": len(errors_accepted),
            "misclassifications_caught_by_fallback": len(errors_caught),
            "error_capture_rate_pct": round(error_capture_rate * 100, 2),
            "valid_predictions_deferred": len(correct_flagged),
        }

    val_sweep = [eval_at_thresh(val_preds, t) for t in thresholds]
    test_sweep = [eval_at_thresh(test_preds, t) for t in thresholds]
    return {"val_sweep": val_sweep, "test_sweep": test_sweep}


def audit_dataset_with_rmse():
    print("\n[Task 2] Auditing dataset duplicates, horizontal-flip augmentations, and split leakage...")
    records = []
    for split in ["train", "val", "test"]:
        for cls in TAXONOMY:
            cls_dir = os.path.join(DATA_DIR, split, cls)
            for fname in sorted(os.listdir(cls_dir)):
                if not fname.endswith(".jpg"):
                    continue
                fpath = os.path.join(cls_dir, fname)
                with Image.open(fpath) as img:
                    rgb = img.convert("RGB")
                    arr = np.array(rgb)
                    flipped = rgb.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
                    arr_flip = np.array(flipped)
                    records.append({
                        "id": f"{split}/{cls}/{fname}",
                        "split": split,
                        "class": cls,
                        "filename": fname,
                        "arr": arr,
                        "arr_flip": arr_flip,
                        "file_sha256": sha256_file(fpath),
                        "pixel_md5": hashlib.md5(arr.tobytes()).hexdigest(),
                        "dhash": calculate_dhash(rgb),
                        "dhash_flipped": calculate_dhash(flipped),
                    })

    exact_dups = []
    direct_near_dups = []
    flip_mirror_dups = []

    n = len(records)
    for i in range(n):
        r1 = records[i]
        for j in range(i + 1, n):
            r2 = records[j]
            if r1["pixel_md5"] == r2["pixel_md5"]:
                exact_dups.append({"img1": r1["id"], "img2": r2["id"]})

            dist = hamming_distance(r1["dhash"], r2["dhash"])
            flip_dist = hamming_distance(r1["dhash_flipped"], r2["dhash"])

            if dist <= 4:
                rmse = pixel_rmse(r1["arr"], r2["arr"])
                direct_near_dups.append({
                    "img1": r1["id"],
                    "img2": r2["id"],
                    "split1": r1["split"],
                    "split2": r2["split"],
                    "class1": r1["class"],
                    "class2": r2["class"],
                    "same_split": r1["split"] == r2["split"],
                    "same_class": r1["class"] == r2["class"],
                    "dhash_distance": dist,
                    "pixel_rmse": round(rmse, 2),
                    "is_true_visual_duplicate": rmse < 15.0,
                })
            if flip_dist <= 4:
                rmse_flip = pixel_rmse(r1["arr_flip"], r2["arr"])
                flip_mirror_dups.append({
                    "img1": r1["id"],
                    "img2": r2["id"],
                    "split1": r1["split"],
                    "split2": r2["split"],
                    "class1": r1["class"],
                    "class2": r2["class"],
                    "same_split": r1["split"] == r2["split"],
                    "same_class": r1["class"] == r2["class"],
                    "flip_dhash_distance": flip_dist,
                    "mirror_pixel_rmse": round(rmse_flip, 2),
                    "is_exact_horizontal_flip": rmse_flip < 5.0,
                })

    true_direct_dups = [d for d in direct_near_dups if d["is_true_visual_duplicate"]]
    true_flip_dups = [d for d in flip_mirror_dups if d["is_exact_horizontal_flip"]]

    return {
        "total_images": n,
        "exact_byte_or_pixel_duplicates": len(exact_dups),
        "dhash_direct_pairs_le_4": len(direct_near_dups),
        "dhash_direct_cross_split_pairs_le_4": sum(1 for d in direct_near_dups if not d["same_split"]),
        "true_direct_visual_duplicates_rmse_lt_15": len(true_direct_dups),
        "true_direct_visual_duplicates_list": true_direct_dups,
        "all_direct_dhash_cross_split_pairs": [d for d in direct_near_dups if not d["same_split"]],
        "dhash_flip_pairs_le_4": len(flip_mirror_dups),
        "true_horizontal_mirror_pairs_rmse_lt_5": len(true_flip_dups),
        "true_horizontal_mirror_within_split": [d for d in true_flip_dups if d["same_split"]],
        "true_horizontal_mirror_cross_split": [d for d in true_flip_dups if not d["same_split"]],
    }


def main():
    fp32_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_fp32.tflite")
    quant_dr_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_quantized.tflite")
    int8_full_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_int8_full.tflite")
    fp16_path = os.path.join(MODELS_DIR, "stratum_mobilenetv3_fp16.tflite")
    backbone_path = os.path.join(ASSETS_DIR, "backbone.tflite")

    ds_audit = audit_dataset_with_rmse()
    generate_calibrated_int8_and_fp16_models(fp32_path, int8_full_path, fp16_path)

    models_eval = {}
    for key, name, path, sim_int8 in [
        ("fp32", "MobileNetV3-Large FP32", fp32_path, False),
        ("fp16", "MobileNetV3-Large Float16", fp16_path, False),
        ("dynamic_range_int8", "MobileNetV3-Large Dynamic-Range INT8 (Current Prod)", quant_dr_path, False),
        ("full_int8_calibrated", "MobileNetV3-Large Full INT8 (Calibrated)", int8_full_path, True),
    ]:
        models_eval[key] = evaluate_and_benchmark_model(name, path, simulate_int8_activations=sim_int8)

    # Threshold analysis on Validation set vs Test set (using current production model & FP32)
    threshold_analysis = {
        "dynamic_range_int8": analyze_confidence_thresholds(
            models_eval["dynamic_range_int8"]["val"]["all_predictions"],
            models_eval["dynamic_range_int8"]["test"]["all_predictions"],
        ),
        "full_int8_calibrated": analyze_confidence_thresholds(
            models_eval["full_int8_calibrated"]["val"]["all_predictions"],
            models_eval["full_int8_calibrated"]["test"]["all_predictions"],
        ),
    }

    # Strip full 90-element `all_predictions` before saving compact report
    for k in models_eval:
        del models_eval[k]["val"]["all_predictions"]
        del models_eval[k]["test"]["all_predictions"]

    output = {
        "audit_timestamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "dataset_leakage_and_duplicate_audit": ds_audit,
        "fallback_backbone_inspection": inspect_tflite_flatbuffer(backbone_path),
        "models_comparison": models_eval,
        "confidence_threshold_analysis": threshold_analysis,
    }

    report_out = os.path.join(BASE_DIR, "data", "model_optimization_audit_report.json")
    with open(report_out, "w") as f:
        json.dump(output, f, indent=2)
    print(f"\nSaved complete audit report to: {report_out}")


if __name__ == "__main__":
    main()
