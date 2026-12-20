"""Fortuna FPS Booster engine: draws in-between frames with GMFSS Fortuna on the graphics card.

Run by the app's booster helper as:  <pack python> fortuna_server.py <weights folder> <width> <height> [cpu]
It then takes orders on its standard input and answers on its standard output, in raw bytes:
    'P' + frame A + frame B      get ready for this pair            -> 'K'
    'T' + 8-byte float           the frame that far from A to B     -> 'K' + frame
    'Q'                          stop
An answer of 'E' + 4-byte length + text means that order failed. Frames are width*height*3 bytes of RGB.
If the graphics card runs out of memory the motion search drops to a smaller size and the frame is redone.
"""
import json
import os
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, 'fortuna'))
sys.path.insert(0, HERE)


def main():
    out, inp = sys.stdout.buffer, sys.stdin.buffer
    sys.stdout = sys.stderr                     # nothing but answers may go down the pipe
    weights, w, h = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
    size = w * h * 3
    try:
        import torch
        import common
        from gmfss import Fortuna
        dev, name = common.device_name(torch, 'cpu' in sys.argv[4:])
        if dev == 'cpu':
            torch.set_num_threads(max(1, (os.cpu_count() or 2) - 1))
        else:
            torch.backends.cudnn.benchmark = True
        model = Fortuna(weights, dev)
    except BaseException as e:  # noqa: BLE001
        import traceback
        traceback.print_exc()
        out.write((json.dumps({'ok': False, 'error': (str(e) or type(e).__name__)[:500]}) + '\n').encode())
        out.flush()
        return 1
    scale = 1.0 if w * h <= 1280 * 720 else 0.5
    out.write((json.dumps({'ok': True, 'device': name, 'scale': scale}) + '\n').encode())
    out.flush()

    def read(n):
        buf = bytearray(n)
        view, got = memoryview(buf), 0
        while got < n:
            k = inp.readinto(view[got:])
            if not k:
                raise EOFError
            got += k
        return buf

    def tensor(raw):
        return torch.frombuffer(raw, dtype=torch.uint8).reshape(h, w, 3).to(model.dev)

    pair = None

    def careful(fn):
        """Runs fn; when the card is out of memory, makes the motion search smaller and tries again."""
        nonlocal scale
        while True:
            try:
                if model.pair is None:
                    model.prepare(tensor(pair[0]), tensor(pair[1]), scale)
                return fn()
            except RuntimeError as e:
                if 'out of memory' not in str(e).lower() or scale <= 0.25:
                    raise
                scale /= 2
                print(f'out of memory: motion search now at {scale}', file=sys.stderr)
                model.pair = None
                torch.cuda.empty_cache()

    while True:
        try:
            op = read(1)
        except EOFError:
            return 0
        try:
            if op == b'Q':
                return 0
            if op == b'P':
                pair = (read(size), read(size))
                model.pair = None
                careful(lambda: None)
                out.write(b'K')
            elif op == b'T':
                t = struct.unpack('<d', read(8))[0]
                frame = careful(lambda: model.between(t).cpu().numpy().tobytes())
                out.write(b'K')
                out.write(frame)
            else:
                return 2
        except EOFError:
            return 0
        except BaseException as e:  # noqa: BLE001
            import traceback
            traceback.print_exc()
            msg = (str(e) or type(e).__name__).encode('utf-8', 'replace')[:500]
            out.write(b'E' + struct.pack('<I', len(msg)) + msg)
        out.flush()


if __name__ == '__main__':
    sys.exit(main())
