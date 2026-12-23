"""
Pure-NumPy + FlatBuffers TFLite Model Inspector & Inference Runner.
Requires only numpy, flatbuffers, and the generated TFLite FlatBuffer schema
(no TensorFlow / PyTorch native DLLs required).
"""

import hashlib
import importlib.util
import os
import site
import time
import numpy as np


def _load_tflite_schema():
    """Locate and load tensorflow/lite/python/schema_py_generated.py without importing TensorFlow DLLs."""
    candidate_roots = []
    for fn in (site.getusersitepackages, site.getsitepackages):
        try:
            res = fn()
            if isinstance(res, str):
                candidate_roots.append(res)
            else:
                candidate_roots.extend(res)
        except Exception:
            pass

    for root in candidate_roots:
        schema_path = os.path.join(root, "tensorflow", "lite", "python", "schema_py_generated.py")
        if os.path.isfile(schema_path):
            spec = importlib.util.spec_from_file_location("tflite_schema_fb", schema_path)
            mod = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(mod)
            return mod

    raise FileNotFoundError(
        "Could not locate tensorflow/lite/python/schema_py_generated.py in Python site-packages."
    )


schema_fb = _load_tflite_schema()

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


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(65536):
            h.update(chunk)
    return h.hexdigest()


class PureNumpyTFLiteRunner:
    """Exact FlatBuffer TFLite interpreter using vectorized NumPy kernels."""

    def __init__(self, model_path: str):
        t0 = time.perf_counter()
        self.model_path = model_path
        with open(model_path, "rb") as f:
            self.buf = bytearray(f.read())
        self.model = schema_fb.Model.GetRootAsModel(self.buf, 0)
        self.sub = self.model.Subgraphs(0)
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
        return scales, zps, q.QuantizedDimension()

    def _load_constants(self):
        self.constants = {}
        self.shapes = {}
        self.types = {}
        self.qparams = {}
        self.constant_bytes = 0

        for i in range(self.sub.TensorsLength()):
            t = self.sub.Tensors(i)
            shape = tuple(int(t.Shape(k)) for k in range(t.ShapeLength()))
            self.shapes[i] = shape
            self.types[i] = t.Type()
            self.qparams[i] = self._get_qparams(t)
            b = self.model.Buffers(t.Buffer())
            ttype = t.Type()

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
                        scales, zps, _ = self.qparams[i]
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
                        arr = (
                            arr_i8.astype(np.float32) - zps.reshape(reshape_dims).astype(np.float32)
                        ) * scales.reshape(reshape_dims)
                else:
                    raise ValueError(f"Unsupported constant tensor type: {ttype}")
                self.constants[i] = arr

    def metadata(self) -> dict:
        in_idx = self.sub.Inputs(0)
        out_idx = self.sub.Outputs(0)
        ops = []
        for op_idx in range(self.sub.OperatorsLength()):
            op = self.sub.Operators(op_idx)
            opcode = self.model.OperatorCodes(op.OpcodeIndex())
            bcode = max(opcode.BuiltinCode(), opcode.DeprecatedBuiltinCode())
            ops.append(BUILTIN_OP_NAMES.get(bcode, f"OP_{bcode}"))
        return {
            "path": self.model_path,
            "size_bytes": os.path.getsize(self.model_path),
            "sha256": sha256_file(self.model_path),
            "num_tensors": self.sub.TensorsLength(),
            "num_operators": self.sub.OperatorsLength(),
            "input_shape": list(self.shapes[in_idx]),
            "input_dtype": TENSOR_TYPE_NAMES.get(self.types[in_idx], str(self.types[in_idx])),
            "output_shape": list(self.shapes[out_idx]),
            "output_dtype": TENSOR_TYPE_NAMES.get(self.types[out_idx], str(self.types[out_idx])),
            "unique_ops": sorted(set(ops)),
        }

    @staticmethod
    def _apply_activation(x: np.ndarray, act_code: int) -> np.ndarray:
        if act_code == 0:
            return x
        if act_code == 1:
            return np.maximum(x, 0.0)
        if act_code == 3:
            return np.clip(x, 0.0, 6.0)
        if act_code == 2:
            return np.clip(x, -1.0, 1.0)
        raise ValueError(f"Unsupported fused activation: {act_code}")

    @staticmethod
    def _pad_same(x: np.ndarray, kh: int, kw: int, sh: int, sw: int, dh: int, dw: int) -> np.ndarray:
        _, ih, iw, _ = x.shape
        oh = (ih + sh - 1) // sh
        ow = (iw + sw - 1) // sw
        eff_kh = (kh - 1) * dh + 1
        eff_kw = (kw - 1) * dw + 1
        pad_h = max(0, (oh - 1) * sh + eff_kh - ih)
        pad_w = max(0, (ow - 1) * sw + eff_kw - iw)
        if pad_h == 0 and pad_w == 0:
            return x
        pt = pad_h // 2
        pb = pad_h - pt
        pl = pad_w // 2
        pr = pad_w - pl
        return np.pad(x, ((0, 0), (pt, pb), (pl, pr), (0, 0)), mode="constant")

    @classmethod
    def _conv2d_nhwc(cls, x: np.ndarray, w: np.ndarray, b, sh: int, sw: int, dh: int, dw: int, pad_code: int) -> np.ndarray:
        # w shape: (out_c, kh, kw, in_c)
        out_c, kh, kw, in_c = w.shape
        if pad_code == 0:
            x = cls._pad_same(x, kh, kw, sh, sw, dh, dw)

        batch, ih, iw, _ = x.shape
        if kh == 1 and kw == 1 and sh == 1 and sw == 1:
            y = np.matmul(x.reshape(-1, in_c), w.reshape(out_c, in_c).T).reshape(batch, ih, iw, out_c)
        else:
            eff_kh = (kh - 1) * dh + 1
            eff_kw = (kw - 1) * dw + 1
            oh = (ih - eff_kh) // sh + 1
            ow = (iw - eff_kw) // sw + 1
            cols = np.empty((batch, oh, ow, kh, kw, in_c), dtype=np.float32)
            for i in range(kh):
                hi = i * dh
                for j in range(kw):
                    wj = j * dw
                    cols[:, :, :, i, j, :] = x[:, hi:hi + oh * sh:sh, wj:wj + ow * sw:sw, :]
            y = np.matmul(
                cols.reshape(batch * oh * ow, kh * kw * in_c),
                w.reshape(out_c, kh * kw * in_c).T,
            ).reshape(batch, oh, ow, out_c)

        if b is not None:
            y = y + b.reshape(1, 1, 1, -1)
        return y

    @classmethod
    def _depthwise_conv2d_nhwc(cls, x: np.ndarray, w: np.ndarray, b, sh: int, sw: int, dh: int, dw: int, pad_code: int) -> np.ndarray:
        # w shape: (1, kh, kw, c)
        _, kh, kw, c = w.shape
        if pad_code == 0:
            x = cls._pad_same(x, kh, kw, sh, sw, dh, dw)
        batch, ih, iw, _ = x.shape
        eff_kh = (kh - 1) * dh + 1
        eff_kw = (kw - 1) * dw + 1
        oh = (ih - eff_kh) // sh + 1
        ow = (iw - eff_kw) // sw + 1

        y = np.zeros((batch, oh, ow, c), dtype=np.float32)
        w0 = w[0]
        for i in range(kh):
            hi = i * dh
            for j in range(kw):
                wj = j * dw
                y += x[:, hi:hi + oh * sh:sh, wj:wj + ow * sw:sw, :] * w0[i, j, :].reshape(1, 1, 1, c)
        if b is not None:
            y += b.reshape(1, 1, 1, c)
        return y

    def invoke(self, input_array: np.ndarray) -> np.ndarray:
        tensors = dict(self.constants)
        in_idx = self.sub.Inputs(0)
        tensors[in_idx] = input_array.astype(np.float32, copy=False)

        for op_idx in range(self.sub.OperatorsLength()):
            op = self.sub.Operators(op_idx)
            opcode = self.model.OperatorCodes(op.OpcodeIndex())
            bcode = max(opcode.BuiltinCode(), opcode.DeprecatedBuiltinCode())
            op_name = BUILTIN_OP_NAMES[bcode]

            ins = [op.Inputs(k) for k in range(op.InputsLength())]
            out_idx = op.Outputs(0)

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
                y = np.array(tensors[ins[0]].shape, dtype=np.int32)

            elif op_name == "STRIDED_SLICE":
                x = tensors[ins[0]]
                b_idx = int(tensors[ins[1]][0])
                e_idx = int(tensors[ins[2]][0])
                s_idx = int(tensors[ins[3]][0])
                opt = schema_fb.StridedSliceOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                if opt.ShrinkAxisMask() & 1:
                    y = np.array(x[b_idx], dtype=x.dtype)
                else:
                    y = x[b_idx:e_idx:s_idx]

            elif op_name == "PACK":
                opt = schema_fb.PackOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                y = np.stack([tensors[idx] for idx in ins], axis=opt.Axis())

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

            elif op_name == "CONV_2D":
                opt = schema_fb.Conv2DOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                b = tensors[ins[2]] if len(ins) > 2 and ins[2] != -1 else None
                y = self._conv2d_nhwc(
                    tensors[ins[0]],
                    tensors[ins[1]],
                    b,
                    opt.StrideH(),
                    opt.StrideW(),
                    opt.DilationHFactor() or 1,
                    opt.DilationWFactor() or 1,
                    opt.Padding(),
                )
                y = self._apply_activation(y, opt.FusedActivationFunction())

            elif op_name == "DEPTHWISE_CONV_2D":
                opt = schema_fb.DepthwiseConv2DOptions()
                opt.Init(op.BuiltinOptions().Bytes, op.BuiltinOptions().Pos)
                b = tensors[ins[2]] if len(ins) > 2 and ins[2] != -1 else None
                y = self._depthwise_conv2d_nhwc(
                    tensors[ins[0]],
                    tensors[ins[1]],
                    b,
                    opt.StrideH(),
                    opt.StrideW(),
                    opt.DilationHFactor() or 1,
                    opt.DilationWFactor() or 1,
                    opt.Padding(),
                )
                y = self._apply_activation(y, opt.FusedActivationFunction())

            elif op_name == "DEQUANTIZE":
                y = tensors[ins[0]].astype(np.float32)

            else:
                raise ValueError(f"Unhandled TFLite operator: {op_name}")

            tensors[out_idx] = y

        return tensors[self.sub.Outputs(0)]
