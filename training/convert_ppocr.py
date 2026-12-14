"""Fetches the official PaddleOCR PP-OCRv5 mobile recognizer (ONNX, Apache-2.0) and converts it to
a fixed-shape float32 LiteRT model for the app: input [1, 48, 640, 3] (NHWC, values in -1..1),
output [1, 80, 18385] CTC probabilities. Also writes the character dictionary, and fetches the
PP-OCRv5 mobile text detector (build/ppocr/det.onnx for desktop tests) and converts it to a
fixed-shape LiteRT model for the phone's whole-page OCR: input [1, 960, 960, 3] (NHWC, ImageNet
normalized), output a [960, 960] text probability map.

    pip install onnx onnx2tf onnx_graphsurgeon onnxsim sng4onnx onnxruntime pyyaml tensorflow-cpu
    python training/convert_ppocr.py            # PP-OCRv5 mobile
    python training/convert_ppocr.py v6-tiny    # PP-OCRv6 tiny (shipped since Dec 13): models/ppocr6/tiny/*.onnx
"""
import os
import subprocess
import sys
import urllib.request

import numpy as np

REPO = "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx/resolve/main"
DET = "https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx"
WORK = os.path.join("build", "ppocr")
DET_SIZE = 960
OUT = os.path.join("models", "ppocr")


def main():
    os.makedirs(WORK, exist_ok=True)
    os.makedirs(OUT, exist_ok=True)
    if len(sys.argv) > 1 and sys.argv[1].startswith("v6-"):
        global WORK   # its own work folder: build/ppocr keeps the v5 files the desktop tests use (LR_PPOCR5)
        WORK = os.path.join("build", "ppocr-" + sys.argv[1])
        os.makedirs(WORK, exist_ok=True)
        return convert(os.path.join("models", "ppocr6", sys.argv[1][3:]), sys.argv[1][3:])
    for name in ("inference.onnx", "inference.yml"):
        p = os.path.join(WORK, name)
        if not os.path.exists(p):
            urllib.request.urlretrieve(f"{REPO}/{name}", p)
    det = os.path.join(WORK, "det.onnx")
    if not os.path.exists(det):
        urllib.request.urlretrieve(DET, det)
    import yaml
    chars = yaml.safe_load(open(os.path.join(WORK, "inference.yml")))["PostProcess"]["character_dict"]
    with open(os.path.join(OUT, "dict.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(chars) + "\n")

    convert(WORK, None)


def convert(src, v6):
    """Converts src/rec.onnx (v6) or src/inference.onnx (v5) and src/det.onnx to LiteRT in models/ppocr."""
    import shutil
    rec = os.path.join(src, "rec.onnx" if v6 else "inference.onnx")
    det = os.path.join(src, "det.onnx")
    if v6:
        shutil.copyfile(os.path.join("models", "ppocr6", f"{v6}_dict.txt"), os.path.join(OUT, "dict.txt"))
    fixed = os.path.join(WORK, "rec_fixed.onnx")
    subprocess.check_call([sys.executable, "-m", "onnxruntime.tools.make_dynamic_shape_fixed", "--input_name", "x",
                           "--input_shape", "1,3,48,640", rec, fixed])
    import onnx
    import onnxsim
    model, ok = onnxsim.simplify(onnx.load(fixed))
    assert ok
    static = os.path.join(WORK, "rec_static.onnx")
    onnx.save(model, static)
    subprocess.check_call(["onnx2tf", "-i", static, "-o", os.path.join(WORK, "tfl"), "-n"])
    tfl = os.path.join(WORK, "tfl", "rec_static_float32.tflite")

    # Check the conversion against ONNX Runtime.
    import onnxruntime as ort
    import tensorflow as tf
    x = np.random.default_rng(0).uniform(-1, 1, (1, 3, 48, 640)).astype(np.float32)
    want = ort.InferenceSession(rec).run(None, {"x": x})[0]
    it = tf.lite.Interpreter(model_path=tfl)
    it.allocate_tensors()
    it.set_tensor(it.get_input_details()[0]["index"], x.transpose(0, 2, 3, 1))
    it.invoke()
    got = it.get_tensor(it.get_output_details()[0]["index"])
    err = float(np.abs(want - got).max())
    assert err < 1e-3, err
    os.replace(tfl, os.path.join(OUT, "rec.tflite"))
    print(f"models/ppocr/rec.tflite written; max difference vs ONNX {err:.2e}")

    # The text detector, fixed at 960 x 960 (the phone letterboxes each image into it).
    dfixed = os.path.join(WORK, "det_fixed.onnx")
    subprocess.check_call([sys.executable, "-m", "onnxruntime.tools.make_dynamic_shape_fixed", "--input_name", "x",
                           "--input_shape", f"1,3,{DET_SIZE},{DET_SIZE}", det, dfixed])
    model, ok = onnxsim.simplify(onnx.load(dfixed))
    assert ok
    dstatic = os.path.join(WORK, "det_static.onnx")
    onnx.save(model, dstatic)
    subprocess.check_call(["onnx2tf", "-i", dstatic, "-o", os.path.join(WORK, "tfd"), "-n"])
    dtfl = os.path.join(WORK, "tfd", "det_static_float32.tflite")
    x = np.random.default_rng(1).normal(0, 1, (1, 3, DET_SIZE, DET_SIZE)).astype(np.float32)
    want = ort.InferenceSession(det).run(None, {"x": x})[0].reshape(DET_SIZE, DET_SIZE)
    it = tf.lite.Interpreter(model_path=dtfl)
    it.allocate_tensors()
    it.set_tensor(it.get_input_details()[0]["index"], x.transpose(0, 2, 3, 1))
    it.invoke()
    got = it.get_tensor(it.get_output_details()[0]["index"]).reshape(DET_SIZE, DET_SIZE)
    err = float(np.abs(want - got).max())
    # A probability map: float round-off on noise input reaches ~5e-3 at single pixels (v6 tiny), mean ~1e-4.
    assert err < 1e-2 and float(np.abs(want - got).mean()) < 1e-3, err
    os.replace(dtfl, os.path.join(OUT, "det.tflite"))
    print(f"models/ppocr/det.tflite written; max difference vs ONNX {err:.2e}")


if __name__ == "__main__":
    main()
