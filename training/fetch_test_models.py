"""Downloads the text reader the desktop tests use (PaddleOCR PP-OCRv5 mobile, Apache-2.0) into
build/ppocr: rec.onnx, det.onnx, and det_static.onnx (the detector fixed at 960 x 960 like the
phone's). Needs only:  pip install onnxruntime onnx
"""
import hashlib, os, subprocess, sys, urllib.request

HF = "https://huggingface.co/PaddlePaddle"
FILES = {
    "rec.onnx": (f"{HF}/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx", "da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092"),
    "det.onnx": (f"{HF}/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx", "a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d"),
}
OUT = os.environ.get("PPOCR_OUT") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "build", "ppocr")


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def main():
    os.makedirs(OUT, exist_ok=True)
    for name, (url, want) in FILES.items():
        path = os.path.join(OUT, name)
        if not (os.path.exists(path) and sha(path) == want):
            print(f"downloading {name} ...")
            urllib.request.urlretrieve(url, path)
        got = sha(path)
        if got != want:
            sys.exit(f"{name}: downloaded file differs from the one the tests were made with ({got})")
        print(f"{name} ok")
    static = os.path.join(OUT, "det_static.onnx")
    subprocess.check_call([sys.executable, "-m", "onnxruntime.tools.make_dynamic_shape_fixed", "--input_name", "x",
                           "--input_shape", "1,3,960,960", os.path.join(OUT, "det.onnx"), static])
    print("det_static.onnx ok\nText reader ready for the desktop tests.")


if __name__ == "__main__":
    main()
