"""
Exports only Spleeter's U-Nets (magnitude spectrogram in, one spectrogram per stem out)
from Deezer's official checkpoints, for Re:Bit's own STFT / masking / inverse STFT
(core-audio `separation/`).

Why not the whole graph (convert_spleeter_tflite.py): Spleeter computes its STFT inside
the model with complex tensors, which needs TFLite Flex ops. Flex can't run on NNAPI or
the GPU delegate and doesn't map to ONNX cleanly. The U-Net alone is Conv2D,
Conv2DTranspose, BatchNorm, LeakyReLU/ELU/ReLU, Concat, Sigmoid and Mul: plain ops
everywhere.

Model contract (both formats):
  input  "mix":   float32 [1, 512, 1024, 2]   |STFT| of the mix, 512 frames x first 1024 bins x L/R
  output one per stem, same shape, in Spleeter's instrument order:
         2stems: vocals, accompaniment
         4stems: vocals, drums, bass, other

Usage:
  curl -LO https://github.com/deezer/spleeter/releases/download/v1.4.0/4stems.tar.gz  (and 2stems)
  python tools/export_spleeter_unet.py --checkpoint <dir with model.meta> --stems 4 --out <dir>
Writes spleeter_<n>stems_unet.onnx and spleeter_<n>stems_unet.tflite, both with fp16
weights (half the size; inputs and outputs stay float32), then checks both against
TensorFlow on random input.
"""
import argparse
import os

os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "3")

import numpy as np
import tensorflow as tf

STEMS = {2: ["vocals", "accompaniment"], 4: ["vocals", "drums", "bass", "other"]}
U_NET_INPUT = "strided_slice_3:0"   # |STFT|[..., :1024, :] fed to every U-Net


def frozen_unet(checkpoint, stems):
    tf.compat.v1.disable_eager_execution()
    graph = tf.Graph()
    with graph.as_default():
        mix = tf.compat.v1.placeholder(tf.float32, [1, 512, 1024, 2], name="mix")
        saver = tf.compat.v1.train.import_meta_graph(
            os.path.join(checkpoint, "model.meta"),
            input_map={U_NET_INPUT: mix, "keras_learning_phase:0": tf.constant(False)},
            import_scope="spleeter",
        )
        outs = []
        for name in STEMS[stems]:
            t = graph.get_tensor_by_name(f"spleeter/{name}_spectrogram/mul:0")
            outs.append(tf.identity(t, name=name))
        with tf.compat.v1.Session(graph=graph) as sess:
            saver.restore(sess, os.path.join(checkpoint, "model"))
            gd = tf.compat.v1.graph_util.convert_variables_to_constants(
                sess, graph.as_graph_def(), STEMS[stems])
            gd = tf.compat.v1.graph_util.extract_sub_graph(gd, STEMS[stems])
            probe = np.abs(np.random.default_rng(1).normal(size=(1, 512, 1024, 2))).astype(np.float32) * 3
            reference = sess.run(outs, {mix: probe})
    return gd, probe, reference


def export_onnx(gd, stems, path):
    import tf2onnx
    model, _ = tf2onnx.convert.from_graph_def(
        gd, input_names=["mix:0"], output_names=[f"{s}:0" for s in STEMS[stems]], opset=17)
    for o in model.graph.output:
        o.name = o.name.removesuffix(":0")
    for n in model.graph.node:
        n.output[:] = [x.removesuffix(":0") if x.removesuffix(":0") in STEMS[stems] else x for x in n.output]
    model.graph.input[0].name = "mix"
    for n in model.graph.node:
        n.input[:] = ["mix" if x == "mix:0" else x for x in n.input]
    import onnx
    from onnxconverter_common import float16
    model = float16.convert_float_to_float16(model, keep_io_types=True)
    onnx.checker.check_model(model)
    onnx.save(model, path)


def export_tflite(gd, stems, path):
    tf.compat.v1.reset_default_graph()
    with tf.Graph().as_default() as g:
        tf.import_graph_def(gd, name="")
        with tf.compat.v1.Session(graph=g) as sess:
            conv = tf.compat.v1.lite.TFLiteConverter.from_session(
                sess, [g.get_tensor_by_name("mix:0")],
                [g.get_tensor_by_name(f"{s}:0") for s in STEMS[stems]])
            conv.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]  # no Flex: NNAPI / GPU capable
            conv.optimizations = [tf.lite.Optimize.DEFAULT]
            conv.target_spec.supported_types = [tf.float16]
            data = conv.convert()
    with open(path, "wb") as f:
        f.write(data)


def check(stems, onnx_path, tflite_path, probe, reference):
    import onnxruntime as ort
    got = ort.InferenceSession(onnx_path).run(STEMS[stems], {"mix": probe})
    for name, a, b in zip(STEMS[stems], got, reference):
        rel = np.max(np.abs(a - b)) / (np.max(np.abs(b)) + 1e-9)
        print(f"  onnx   {name:14s} max rel diff {rel:.2e}")
    interp = tf.lite.Interpreter(model_path=tflite_path)
    interp.allocate_tensors()
    interp.set_tensor(interp.get_input_details()[0]["index"], probe)
    interp.invoke()
    outs = {d["name"]: interp.get_tensor(d["index"]) for d in interp.get_output_details()}
    for name, b in zip(STEMS[stems], reference):
        a = next(v for k, v in outs.items() if name in k)
        rel = np.max(np.abs(a - b)) / (np.max(np.abs(b)) + 1e-9)
        print(f"  tflite {name:14s} max rel diff {rel:.2e}")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--checkpoint", required=True)
    p.add_argument("--stems", type=int, choices=[2, 4], required=True)
    p.add_argument("--out", required=True)
    a = p.parse_args()
    os.makedirs(a.out, exist_ok=True)
    gd, probe, reference = frozen_unet(a.checkpoint, a.stems)
    onnx_path = os.path.join(a.out, f"spleeter_{a.stems}stems_unet.onnx")
    tflite_path = os.path.join(a.out, f"spleeter_{a.stems}stems_unet.tflite")
    export_onnx(gd, a.stems, onnx_path)
    export_tflite(gd, a.stems, tflite_path)
    for path in (onnx_path, tflite_path):
        print(f"wrote {path} ({os.path.getsize(path) / 1e6:.1f} MB)")
    check(a.stems, onnx_path, tflite_path, probe, reference)


if __name__ == "__main__":
    main()
