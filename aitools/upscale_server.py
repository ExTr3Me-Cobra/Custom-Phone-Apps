"""AI upscaler engine: redraws frames at twice the size with a model loaded through spandrel
(2xLiveActionV1 SPAN for live action, 2x AnimeJaNai HD V3 for anime).

Run by the app's booster helper as:
    <pack python> upscale_server.py <model file> <width> <height> <passes> [cpu]
It then takes orders on its standard input and answers on its standard output, in raw bytes:
    'U' + frame      -> 'K' + the frame at 2x (one pass) or 4x (two passes) the size
    'Q'              stop
An answer of 'E' + 4-byte length + text means that order failed. Frames are width*height*3 bytes of RGB.
If the graphics card runs out of memory the picture is redrawn in overlapping tiles instead.
"""
import json
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
OVERLAP = 16


def main():
    out, inp = sys.stdout.buffer, sys.stdin.buffer
    sys.stdout = sys.stderr                     # nothing but answers may go down the pipe
    path, w, h, passes = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
    size = w * h * 3
    try:
        import torch
        import common
        from spandrel import ImageModelDescriptor, ModelLoader
        dev, name = common.device_name(torch, 'cpu' in sys.argv[5:])
        if dev == 'cpu':
            torch.set_num_threads(max(1, (os.cpu_count() or 2) - 1))
        else:
            torch.backends.cudnn.benchmark = True
        model = ModelLoader().load_from_file(path)
        if not isinstance(model, ImageModelDescriptor) or model.scale != 2:
            raise RuntimeError('this is not a 2x picture model')
        model.to(dev).eval()
        half = dev == 'cuda' and bool(model.supports_half)
        if half:
            model.half()
    except BaseException as e:  # noqa: BLE001
        import traceback
        traceback.print_exc()
        out.write((json.dumps({'ok': False, 'error': (str(e) or type(e).__name__)[:500]}) + '\n').encode())
        out.flush()
        return 1
    out.write((json.dumps({'ok': True, 'device': name, 'half': half}) + '\n').encode())
    out.flush()
    state = {'tile': 0}                          # 0 = the whole picture at once

    def run(x):
        with torch.inference_mode():
            return model(x).clamp_(0, 1)

    def tiled(x, tile):
        """The picture in overlapping tiles; the overlap is thrown away so no seams show."""
        _, _, th, tw = x.shape
        y = torch.empty((1, 3, th * 2, tw * 2), dtype=x.dtype, device=x.device)
        for top in range(0, th, tile):
            for left in range(0, tw, tile):
                t0, l0 = max(0, top - OVERLAP), max(0, left - OVERLAP)
                t1, l1 = min(th, top + tile + OVERLAP), min(tw, left + tile + OVERLAP)
                part = run(x[:, :, t0:t1, l0:l1])
                bottom, right = min(th, top + tile), min(tw, left + tile)
                y[:, :, top * 2:bottom * 2, left * 2:right * 2] = \
                    part[:, :, (top - t0) * 2:(bottom - t0) * 2, (left - l0) * 2:(right - l0) * 2]
        return y

    def double(x):
        while True:
            try:
                return run(x) if not state['tile'] else tiled(x, state['tile'])
            except RuntimeError as e:
                if 'out of memory' not in str(e).lower() or state['tile'] == 128:
                    raise
                state['tile'] = 512 if not state['tile'] else state['tile'] // 2
                print(f'out of memory: now working in {state["tile"]}-pixel tiles', file=sys.stderr)
                torch.cuda.empty_cache()

    def read(n):
        buf = bytearray(n)
        view, got = memoryview(buf), 0
        while got < n:
            k = inp.readinto(view[got:])
            if not k:
                raise EOFError
            got += k
        return buf

    while True:
        try:
            op = read(1)
            if op == b'Q':
                return 0
            if op != b'U':
                return 2
            raw = read(size)
        except EOFError:
            return 0
        try:
            x = torch.frombuffer(raw, dtype=torch.uint8).reshape(h, w, 3).to(dev).permute(2, 0, 1)[None]
            x = (x.half() if half else x.float()) / 255.0
            for _ in range(passes):
                x = double(x)
            frame = (x[0].float() * 255.0 + 0.5).clamp_(0, 255).byte().permute(1, 2, 0).contiguous().cpu().numpy().tobytes()
            out.write(b'K')
            out.write(frame)
        except BaseException as e:  # noqa: BLE001
            import traceback
            traceback.print_exc()
            msg = (str(e) or type(e).__name__).encode('utf-8', 'replace')[:500]
            out.write(b'E' + struct.pack('<I', len(msg)) + msg)
        out.flush()


if __name__ == '__main__':
    sys.exit(main())
