"""Viper Vision's AI models: which files there are, which tool needs which, and fetching them.

A model file is fetched only when the user asks for it in Viper Vision (never by Demi, never on
its own). Each file comes from a fixed address, carries nothing about the user, and is accepted
only when its size and SHA-256 match the values written here. Two small models ship with Medusa.
"""
from __future__ import annotations

import hashlib
import io
import os
import shutil
import threading
import urllib.request
import zipfile
from pathlib import Path

MIRROR = "https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/medusa-viper-models/"
HF = "https://huggingface.co/T8RIN/imagetoolbox-models/resolve/main/"
BUNDLED = Path(__file__).resolve().parent / "models"

# id: (shown name, file kept on this PC, size in bytes, sha256, file name in the owner's repository, where it first came from)
_M = {
    "u2netp": ("U2NetP", "u2netp.onnx", 4574861, "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8",
               "", HF + "onnx/bgremove/u2netp.onnx"),
    "yunet": ("YuNet (finds faces)", "face_detection_yunet_2023mar.onnx", 232589,
              "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4", "face_detection_yunet_2023mar.onnx",
              "https://huggingface.co/opencv/face_detection_yunet/resolve/main/face_detection_yunet_2023mar.onnx"),
    "gfpgan": ("GFPGAN v1.4", "gfpgan_v1.4.onnx", 340358310, "45e9e0e4ec9cdf15e8649b6cfc6a18d7253df5059c87e002a6a0b76dee782b79",
               "gfpgan_v1.4.onnx", HF + "gfpgan_v1.4.onnx"),
    "codeformer": ("CodeFormer", "codeformer.onnx", 376951650, "21710e7ab61c82683576c428e9c1b6fe1ed419586b7b39e394c3449c294b550f",
                   "codeformer.onnx", "https://github.com/facefusion/facefusion-assets/releases/download/models-3.0.0/codeformer.onnx"),
    "scunet_gan": ("SCUNet Color GAN", "scunet_color-GAN.onnx", 91264256, "79ae6073c91c2d25d1f199137a67c8d0f0807df27219cdd7d890f3cc6d5b43e7",
                   "onnx__enhance__scunet__scunet_color-GAN.onnx", HF + "onnx/enhance/scunet/scunet_color-GAN.onnx"),
    "scunet_psnr": ("SCUNet Color PSNR", "scunet_color-PSNR.onnx", 91264256, "b0f8c12f1575bb49e39a85924152f1c6d4b527a4aae0432c9e5c7397123465e3",
                    "onnx__enhance__scunet__scunet_color-PSNR.onnx", HF + "onnx/enhance/scunet/scunet_color-PSNR.onnx"),
    "nafnet": ("NAFNet deblurring", "deblurring_nafnet_2025may.onnx", 91736251, "07263f416febecce10193dd648e950b22e397cf521eedab1a114ef77b2bc9587",
               "deblurring_nafnet_2025may.onnx", HF + "deblurring_nafnet_2025may.onnx"),
    "fatality": ("Fatality DeBlur", "1x-Fatality-DeBlur.onnx", 33456842, "ea7b0d0d873151265ed096a55f9911240a7ef0b66db419c6f6912f2cf0c94888",
                 "upscalers__1x-Fatality-DeBlur.onnx", HF + "upscalers/1x-Fatality-DeBlur.onnx"),
    "fbcnn": ("FBCNN Color", "fbcnn_color_fp16.onnx", 143910675, "1a678ff4f721b557fd8a7e560b99cb94ba92f201545c7181c703e7808b93e922",
              "onnx__enhance__fbcnn__fbcnn_color_fp16.onnx", HF + "onnx/enhance/fbcnn/fbcnn_color_fp16.onnx"),
    "sbdv": ("SBDV DeJPEG", "1x_SBDV-DeJPEG-Lite_130000_G.ort", 11070576, "3039271c69e3f5b3ca9af3673bea98749dffa9331930f88d057047b57d6001dc",
             "onnx__enhance__other-models__1x_SBDV-DeJPEG-Lite_130000_G.ort", HF + "onnx/enhance/other-models/1x_SBDV-DeJPEG-Lite_130000_G.ort"),
    "zerodce": ("Zero-DCE++", "zero_dcepp.onnx", 52261, "8a78b1d5dd66dae64a12b87e9908215d70fc9ae941dd55006b2beebdf9c510a3",
                "zero_dcepp.onnx", HF + "zero_dcepp.onnx"),
    "overexposure": ("Overexposure Correction", "1xOverExposureCorrection_compact-fp16.onnx", 2391605,
                     "8fef8e73062d2eff56aacea17caa1162b094a8c8a8010f51084c7e2cf9403ded",
                     "onnx__enhance__other-models__nanomodels__1xOverExposureCorrection_compact-fp16.onnx",
                     HF + "onnx/enhance/other-models/nanomodels/1xOverExposureCorrection_compact-fp16.onnx"),
    "ultrasharp": ("UltraSharp x4 V2 Lite", "x4-UltraSharpV2_Lite_fp16_op17.ort", 16055408,
                   "f65092e0ee88c41bdbb1eb633aa4014479599228c150f796e85d429aea4d43a0",
                   "onnx__enhance__upscale__x4-UltraSharpV2_Lite_fp16_op17.ort", HF + "onnx/enhance/upscale/x4-UltraSharpV2_Lite_fp16_op17.ort"),
    "esrgan4": ("RealESRGAN x4v3", "RealESRGAN-x4v3.ort", 2621440, "8dbd9c316f436c6e1d35a11ed29dbea0ce8f5b5b3ef082c9358ec93603a0398b",
                "onnx__enhance__upscale__RealESRGAN-x4v3.ort", HF + "onnx/enhance/upscale/RealESRGAN-x4v3.ort"),
    "esrgan2": ("RealESRGAN x2 Plus", "RealESRGAN_x2plus.ort", 35456784, "cd6986ac4bd2d10d460c281dcd4f1df638fddb241f4810b53cb0eb98cfb420cd",
                "onnx__enhance__upscale__RealESRGAN_x2plus.ort", HF + "onnx/enhance/upscale/RealESRGAN_x2plus.ort"),
    "birefnet": ("BiRefNet", "birefnet_swin_tiny.ort", 247356800, "46512ae91e17171c09476e3154fa2f2f8b0a557b3c8e9c91c10d11f35bc3f70c",
                 "birefnet_swin_tiny.ort", HF + "birefnet_swin_tiny.ort"),
    "lama": ("LaMa (Blemish remover)", "LaMa_dynamic.onnx", 205294245, "a1a100b4302c9c3e68bac108a6b7d4ba640061c41d8aeed7f28daea067cd71c8",
             "onnx__inpaint__lama__LaMa_dynamic.onnx", HF + "onnx/inpaint/lama/LaMa_dynamic.onnx"),
    "depth": ("Depth Anything V2 (Portrait blur)", "depth_anything_v2_small.onnx", 99060839,
              "afb6a5c28f3b6bf1618c6e43f02073ef9dfdc70e937502d51603e57b0a1df10c", "onnx__model.onnx",
              "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model.onnx"),
    "bisenet": ("BiSeNet (Face retouch)", "bisenet_resnet_18.onnx", 53205356, "2218b6183c26ca5c83303232d682a536c670c13ea9695f716c777d1f244eefe9",
                "bisenet_resnet_18.onnx", "https://github.com/facefusion/facefusion-assets/releases/download/models-3.1.0/bisenet_resnet_18.onnx"),
    "sam_enc": ("SAM 2.1 (Smart select)", "sam2.1_encoder.onnx", 109473919, "4fda6e68561e27808cedffa8689749a622bba5f11ba66f4ca4e3a8a9f6360db5",
                "encoder.onnx", "https://huggingface.co/cstr/sam2.1-hiera-tiny-ONNX/resolve/main/encoder.onnx"),
    "sam_dec": ("SAM 2.1 (Smart select, part 2)", "sam2.1_decoder.onnx", 20655795, "0ae944e08e55814c19afa4d143ef07b1a3dbad2decd77c15ec3ab220b9f57247",
                "decoder.onnx", "https://huggingface.co/cstr/sam2.1-hiera-tiny-ONNX/resolve/main/decoder.onnx"),
    # The text finder arrives as a zip; only its detector is kept (det.onnx, checked on its own).
    "ocr": ("PaddleOCR (reads text)", "paddleocr_det.onnx", 12265739, "c33e0f2da0fb8d4c8bd3255822e62d4fcd62f8ff67baa0b478d5017678cd8864",
            "paddleocr__paddleocr_v5_en.zip", HF + "paddleocr/paddleocr_v5_en.zip"),
    # Larger models for a PC (the ones above were chosen for a phone). Where one of these is on this PC, it is used.
    "birefnet_full": ("BiRefNet General (full size)", "birefnet_general.onnx", 972666916,
              "58f621f00f5d756097615970a88a791584600dcf7c45b18a0a6267535a1ebd3c",
              "birefnet_general.onnx", "https://github.com/danielgatis/rembg/releases/download/v0.0.0/BiRefNet-general-epoch_244.onnx"),
    "sam_enc_l": ("SAM 2.1 Large (Smart select)", "sam2.1_large_encoder.onnx", 889896520,
              "104f089a280074567e2896deb252d113f1fdb5b7855a19ea8aff2365b60224b2",
              "sam2.1_large_encoder.onnx", "https://huggingface.co/onnx-community/sam2.1-hiera-large-ONNX (vision_encoder, weights folded into one file)"),
    "sam_dec_l": ("SAM 2.1 Large (Smart select, part 2)", "sam2.1_large_decoder.onnx", 21162352,
              "69359ef24477f4e5ba4de16fdaf7d3c307275ecce9116fdcb66ab2c951f4c41c",
              "sam2.1_large_decoder.onnx", "https://huggingface.co/onnx-community/sam2.1-hiera-large-ONNX (prompt_encoder_mask_decoder, weights folded into one file)"),
    "depth_l": ("Depth Anything V2 Large", "depth_anything_v2_large.onnx", 1337368922,
              "36ab02ffa2094c74e00ec3fd85ca6641811a91ac4f494a5812d193a3764a359b",
              "depth_anything_v2_large.onnx", "https://github.com/fabio-sim/Depth-Anything-ONNX/releases/download/v2.0.0/depth_anything_v2_vitl.onnx"),
    "ocr_server": ("PaddleOCR v5 server (reads text)", "ppocrv5_server_det.onnx", 88116791,
              "10803475a591f7dc623e24670fb5752ec94d39a1f8cf069aac1b6f0ce19cfc85",
              "ppocrv5_server_det.onnx", "https://huggingface.co/PaddlePaddle/PP-OCRv5_server_det_onnx/resolve/main/inference.onnx"),
    "esrgan4plus": ("RealESRGAN x4 Plus", "RealESRGAN_x4plus.onnx", 66864303,
              "35904bc848990977376ba0a15744ea8f387d668fff1ae6f8860f88cc508303bb",
              "RealESRGAN_x4plus.onnx", "https://github.com/xinntao/Real-ESRGAN/releases/download/v0.1.0/RealESRGAN_x4plus.pth (turned into ONNX)"),
    "ultrasharp_full": ("UltraSharp x4 V2", "4x-UltraSharpV2_fp32_op17.onnx", 51800517,
              "6c0201e3403745f39a9aa5273c50ed084cf6c4af5a71a4654c30252cf19bf0a5",
              "4x-UltraSharpV2_fp32_op17.onnx", "https://huggingface.co/Kim2091/UltraSharpV2/resolve/main/4x-UltraSharpV2_fp32_op17.onnx"),
    "retinex": ("Retinexformer", "retinexformer_lol_v2_real.onnx", 6717054,
              "22119f716526a25880f69465b36c55d776b5ebfa800862e09b660bee2ba9fb93",
              "retinexformer_lol_v2_real.onnx", "https://huggingface.co/CaiYuanhao/Retinexformer/resolve/main/LOL_v2_real.pth (turned into ONNX)"),
    "finder": ("Grounding DINO (finds things by name)", "grounding_dino_tiny.onnx", 718761381,
               "267c8b00d269dc2dda0d8592812d3027abd5fb59f1cabf8e3d56f8fdf07f68ec",
               "grounding_dino_tiny.onnx", "https://huggingface.co/onnx-community/grounding-dino-tiny-ONNX/resolve/main/onnx/model.onnx"),
}
_OCR_DET = (4748769, "d7fe3ea74652890722c0f4d02458b7261d9f5ae6c92904d05707c9eb155c7924")
SHIPPED = ("u2netp", "yunet", "ocr")       # these come inside Medusa itself
# A model on the left is swapped for the larger one on the right wherever that one is on this PC. The two
# halves of Smart select only change together.
BETTER = {"birefnet": "birefnet_full", "depth": "depth_l", "ocr": "ocr_server", "sam_enc": "sam_enc_l", "sam_dec": "sam_dec_l"}

# What each tool needs. "choices" tools run one model the user picks; the rest need all of "needs".
TOOLS = {
    "bg": {"label": "Auto background remover", "choices": ["u2netp", "birefnet"]},
    "faces": {"label": "Restore faces", "choices": ["gfpgan", "codeformer"], "needs": ["yunet"]},
    "denoise": {"label": "Denoise", "choices": ["scunet_gan", "scunet_psnr"]},
    "deblur": {"label": "Deblur", "choices": ["nafnet", "fatality"]},
    "jpeg": {"label": "JPEG cleanup", "choices": ["fbcnn", "sbdv"]},
    "lowlight": {"label": "Low light", "choices": ["retinex", "zerodce"]},
    "exposure": {"label": "Fix exposure", "choices": ["overexposure"]},
    "upscale": {"label": "AI upscale", "choices": ["ultrasharp_full", "esrgan4plus", "ultrasharp", "esrgan4", "esrgan2"]},
    "redeye": {"label": "Red eye", "needs": ["yunet"]},
    "cutout": {"label": "Manual background remover", "needs": ["sam_enc", "sam_dec"], "extra": ["birefnet"]},
    "blemish": {"label": "Blemish remover", "needs": ["lama"], "extra": ["sam_enc", "sam_dec"]},
    "portrait": {"label": "Portrait blur", "needs": ["depth"], "extra": ["birefnet"]},
    "selective": {"label": "Selective adjust", "needs": ["sam_enc", "sam_dec"]},
    "removetext": {"label": "Remove text", "needs": ["ocr", "lama"]},
    "relight": {"label": "Relight", "needs": ["depth"], "extra": ["yunet", "bisenet"]},
    "face": {"label": "Face retouch", "needs": ["yunet", "bisenet"]},
}
CHOICE_LABELS = {
    "u2netp": "U2NetP (instant)", "birefnet": "BiRefNet (best edges)", "gfpgan": "GFPGAN 1.4 (natural)",
    "codeformer": "CodeFormer (heavy repair)", "scunet_gan": "SCUNet Real (natural)", "scunet_psnr": "SCUNet Smooth (cleanest)",
    "nafnet": "NAFNet (motion blur)", "fatality": "Fatality (soft focus)", "fbcnn": "FBCNN (best)", "sbdv": "DeJPEG Lite (fast)",
    "zerodce": "Zero-DCE++ (instant)", "retinex": "Retinexformer (best, less noise)", "overexposure": "Overexposure Correction",
    "ultrasharp_full": "UltraSharp V2 4× (sharpest, slow)", "esrgan4plus": "Real-ESRGAN Plus 4× (detailed)",
    "ultrasharp": "UltraSharp V2 Lite 4× (quick)", "esrgan4": "Real-ESRGAN 4× (quickest)", "esrgan2": "Real-ESRGAN 2× (natural)",
}

_dir_lock = threading.Lock()
_ok: dict[str, tuple] = {}      # id -> (size, mtime) of a file already checked in this run


def folder() -> Path:
    from . import state
    d = state.data_dir() / "viper_models"
    with _dir_lock:
        d.mkdir(parents=True, exist_ok=True)
    return d


def name(mid: str) -> str:
    return _M[mid][0]


def size(mid: str) -> int:
    return _M[mid][2]


def path(mid: str) -> Path:
    if mid in SHIPPED:
        shipped = BUNDLED / _M[mid][1]
        if shipped.is_file():
            return shipped
    return folder() / _M[mid][1]


def have(mid: str) -> bool:
    """Present with the right size. (The SHA-256 was checked when the file arrived.)"""
    if mid not in _M:
        return False
    p = path(mid)
    try:
        st = p.stat()
    except OSError:
        return False
    want = _OCR_DET[0] if mid == "ocr" else _M[mid][2]
    return st.st_size == want


def real(mid: str) -> str:
    """The model actually used for this id: the larger one where it is on this PC."""
    b = BETTER.get(mid)
    if not b:
        return mid
    if mid in ("sam_enc", "sam_dec"):
        return b if have("sam_enc_l") and have("sam_dec_l") else mid
    return b if have(b) else mid


def usable(mid: str) -> bool:
    return have(mid) or real(mid) != mid


def missing(ids) -> list[str]:
    return [m for m in ids if not usable(m)]


def first_choice(tool: str) -> str:
    """The best choice of a tool that is on this PC (the list runs best first); the first one when none is."""
    c = (TOOLS.get(tool) or {}).get("choices") or []
    if tool == "bg":
        return c[0] if c else ""                      # the instant one stays the default here
    return next((m for m in c if have(m)), c[0] if c else "")


def tool_models(tool: str, choice: str = "") -> list[str]:
    t = TOOLS.get(tool) or {}
    out = list(t.get("needs") or [])
    if t.get("choices"):
        out.append(choice if choice in t["choices"] else first_choice(tool))
    return out


def overview() -> dict:
    models = [{"id": m, "name": v[0], "size": v[2], "have": have(m), "shipped": m in SHIPPED and (BUNDLED / v[1]).is_file()}
              for m, v in _M.items()]
    tools = {}
    for k, t in TOOLS.items():
        tools[k] = {"label": t["label"], "needs": list(t.get("needs") or []), "extra": list(t.get("extra") or []),
                    "choices": [{"id": c, "label": CHOICE_LABELS[c], "size": _M[c][2], "have": have(c)} for c in t.get("choices") or []],
                    "ready": not missing(t.get("needs") or [])}
    return {"models": models, "tools": tools, "total": sum(v[2] for v in _M.values()),
            "here": sum(v[2] for m, v in _M.items() if have(m))}


def _sha(p: Path, report=None) -> str:
    h = hashlib.sha256()
    with open(p, "rb") as f:
        while True:
            b = f.read(1 << 20)
            if not b:
                break
            h.update(b)
            if report:
                report()
    return h.hexdigest()


def _finish(mid: str, tmp: Path) -> None:
    """A fetched file that passed its check becomes the model file."""
    if mid == "ocr":
        with zipfile.ZipFile(tmp) as z:
            member = next((n for n in z.namelist() if os.path.basename(n).lower() == "det.onnx"), None) or \
                next((n for n in z.namelist() if "det" in os.path.basename(n).lower() and n.lower().endswith(".onnx")), None)
            if not member or z.getinfo(member).file_size != _OCR_DET[0]:
                raise ValueError("the text finder's file is not the expected one")
            data = z.read(member)
        if hashlib.sha256(data).hexdigest() != _OCR_DET[1]:
            raise ValueError("the text finder's file did not pass its check")
        part = path(mid).with_suffix(".part2")
        part.write_bytes(data)
        os.replace(part, path(mid))
        tmp.unlink(missing_ok=True)
    else:
        os.replace(tmp, folder() / _M[mid][1])


def _fetch(mid: str, report, done_before: int, total: int) -> None:
    label, fname, want_size, want_sha, mirror, origin = _M[mid]
    tmp = folder() / (fname + ".part")
    # Only ever from the owner's own GitHub repository. (The last column of the list above records where
    # each file first came from; nothing is downloaded from there.)
    sources = [MIRROR + mirror] if mirror else []
    last = "no address"
    for url in sources:
        try:
            got = tmp.stat().st_size if tmp.exists() else 0
            if got > want_size:
                tmp.unlink()
                got = 0
            if got < want_size:
                req = urllib.request.Request(url, headers={"User-Agent": "Medusa-AI-Studio", **({"Range": f"bytes={got}-"} if got else {})})
                with urllib.request.urlopen(req, timeout=60) as r:
                    if got and r.status != 206:
                        got = 0                                  # the server started over
                    with open(tmp, "ab" if got else "wb") as f:
                        while True:
                            b = r.read(1 << 18)
                            if not b:
                                break
                            f.write(b)
                            got += len(b)
                            if got > want_size:
                                raise ValueError("more data than expected")
                            report((done_before + got) / max(1, total), f"Downloading {label}: {got // (1 << 20)} of {want_size // (1 << 20) or 1} MB")
            if tmp.stat().st_size != want_size:
                raise ValueError("the download was cut short")
            report(None, f"Checking {label}")
            if _sha(tmp, lambda: report(None, None)) != want_sha:
                tmp.unlink(missing_ok=True)
                raise ValueError("the file did not pass its check")
            _finish(mid, tmp)
            return
        except Exception as e:                                   # try the next address
            if type(e).__name__ == "Cancelled":
                raise
            last = str(e)[:160] or type(e).__name__
            if "check" in last or "expected" in last:
                tmp.unlink(missing_ok=True)
    raise RuntimeError(f"{label} could not be downloaded ({last}). Check the internet connection and try again.")


def download(ids, report) -> dict:
    todo = [m for m in dict.fromkeys(ids) if m in _M and not have(m)]
    total = sum(_M[m][2] for m in todo)
    done = 0
    for m in todo:
        _fetch(m, report, done, total)
        done += _M[m][2]
    return {"downloaded": todo}


def delete(ids) -> None:
    for m in ids:
        if m in _M and not (m in SHIPPED and (BUNDLED / _M[m][1]).is_file()):
            for p in (folder() / _M[m][1], folder() / (_M[m][1] + ".part")):
                try:
                    p.unlink()
                except OSError:
                    pass


def find_on_pc() -> list[str]:
    """Model files the user already has in Downloads, Desktop or Documents (by exact name), checked
    by size and SHA-256 and then copied into Medusa's own folder. Nothing else is opened."""
    home = Path.home()
    spots = [home / "Downloads", home / "Desktop", home / "Documents"]
    found = []
    for mid, (label, fname, want_size, want_sha, mirror, origin) in _M.items():
        if have(mid):
            continue
        names = {fname, mirror, os.path.basename(origin)} - {""}
        for spot in spots:
            hit = None
            for n in names:
                p = spot / n
                try:
                    if p.is_file() and p.stat().st_size == want_size:
                        hit = p
                        break
                except OSError:
                    continue
            if not hit:
                continue
            try:
                if _sha(hit) != want_sha:
                    continue
                tmp = folder() / (fname + ".part")
                shutil.copyfile(hit, tmp)
                _finish(mid, tmp)
                found.append(label)
                break
            except Exception:
                continue
    return found
