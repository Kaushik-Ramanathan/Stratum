"""Append a trained head to the frozen MobileNet graph using TFLite built-ins."""
import flatbuffers
import numpy as np

from inspection_features import BACKBONE, LABELS
from tflite_numpy_runner import schema_fb as fb


def export_model(path, hidden, bias, output, offset):
    model = fb.ModelT.InitFromObj(fb.Model.GetRootAsModel(BACKBONE.read_bytes(), 0))
    graph = model.subgraphs[0]
    features = int(graph.outputs[0])
    if list(graph.tensors[features].shape) != [1, 7, 7, 960] or output.shape[1] != len(LABELS):
        raise ValueError("Backbone or label shape changed")

    def tensor(name, shape, values=None, integer=False):
        t = fb.TensorT()
        t.name = name.encode()
        t.type = fb.TensorType.INT32 if integer else fb.TensorType.FLOAT32
        t.shape = shape
        t.hasRank = True
        if values is not None:
            buf = fb.BufferT()
            array = np.ascontiguousarray(values, dtype="<i4" if integer else "<f4")
            buf.data = array.reshape(shape).ravel().view(np.uint8)
            t.buffer = len(model.buffers)
            model.buffers.append(buf)
        graph.tensors.append(t)
        return len(graph.tensors) - 1

    def apply(code, inputs, result, options):
        op = fb.OperatorT()
        # Float heads use version 1, independently of the quantized trunk.
        for i, spec in enumerate(model.operatorCodes):
            if spec.builtinCode == code and spec.version == 1:
                op.opcodeIndex = i
                break
        else:
            spec = fb.OperatorCodeT()
            spec.builtinCode = spec.deprecatedBuiltinCode = code
            spec.version = 1
            op.opcodeIndex = len(model.operatorCodes)
            model.operatorCodes.append(spec)
        op.inputs, op.outputs = inputs, [result]
        op.builtinOptionsType = getattr(fb.BuiltinOptions, type(options).__name__[:-1])
        op.builtinOptions = options
        graph.operators.append(op)
        return result

    def dense(x, weights, bias, name, activation):
        channels, units = weights.shape
        w = tensor(name + "_weights", [units, 1, 1, channels], weights.T)
        b = tensor(name + "_bias", [units], bias)
        opts = fb.Conv2DOptionsT()
        opts.strideH = opts.strideW = opts.dilationHFactor = opts.dilationWFactor = 1
        opts.padding = fb.Padding.VALID
        opts.fusedActivationFunction = activation
        return apply(fb.BuiltinOperator.CONV_2D, [x, w, b], tensor(name, [1, 1, 1, units]), opts)

    axes = tensor("spatial_axes", [2], [1, 2], integer=True)
    pool = fb.ReducerOptionsT()
    pool.keepDims = True
    pooled = apply(fb.BuiltinOperator.MEAN, [features, axes], tensor("embedding", [1, 1, 1, 960]), pool)
    h = dense(pooled, hidden, bias, "hidden", fb.ActivationFunctionType.RELU)
    logits = dense(h, output, offset, "logits", fb.ActivationFunctionType.NONE)
    shape = [1, len(LABELS)]
    flat = apply(fb.BuiltinOperator.RESHAPE, [logits, tensor("shape", [2], shape, integer=True)],
                 tensor("scores", shape), fb.ReshapeOptionsT())
    softmax = fb.SoftmaxOptionsT()
    softmax.beta = 1.0
    prediction = apply(fb.BuiltinOperator.SOFTMAX, [flat], tensor("probabilities", shape), softmax)
    graph.outputs = [prediction]
    for signature in model.signatureDefs or []:
        signature.outputs[0].tensorIndex = prediction
        signature.outputs[0].name = b"probabilities"
    builder = flatbuffers.Builder(0)
    builder.Finish(model.Pack(builder), file_identifier=b"TFL3")
    path.write_bytes(bytes(builder.Output()))
