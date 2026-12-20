"""Builds icon.ico from the Basilisk 7 artwork in assets/.

Every size Windows asks for is drawn on its own, so nothing gets stretched: 16-32 px (title bar,
taskbar, small lists) use a tighter crop so the eye fills the tile; 40-256 px (desktop, Explorer,
Alt+Tab) use the full art. Each entry is stored as PNG, which Windows 10 and 11 read at every size.
"""
import io
import struct

from PIL import Image, ImageFilter

SMALL = (16, 20, 24, 30, 32)
LARGE = (36, 40, 48, 60, 64, 72, 80, 96, 128, 256)


def frame(src, size):
    im = src.resize((size, size), Image.LANCZOS)
    if size <= 32:  # small sizes go soft when shrunk this far; bring the edges back
        im = im.filter(ImageFilter.UnsharpMask(radius=0.6, percent=60, threshold=1))
    return im


def write_ico(path, frames):
    blobs = []
    for im in frames:
        b = io.BytesIO()
        im.save(b, 'PNG', optimize=True)
        blobs.append(b.getvalue())
    head = struct.pack('<HHH', 0, 1, len(frames))
    offset = 6 + 16 * len(frames)
    entries = b''
    for im, data in zip(frames, blobs):
        w = im.width if im.width < 256 else 0
        entries += struct.pack('<BBBBHHII', w, w, 0, 0, 1, 32, len(data), offset)
        offset += len(data)
    with open(path, 'wb') as f:
        f.write(head + entries + b''.join(blobs))


if __name__ == '__main__':
    small = Image.open('assets/icon-small-512.png').convert('RGBA')
    big = Image.open('assets/icon-512.png').convert('RGBA')
    frames = [frame(small, s) for s in SMALL] + [frame(big, s) for s in LARGE]
    write_ico('icon.ico', frames)
    big.save('icon.png')
