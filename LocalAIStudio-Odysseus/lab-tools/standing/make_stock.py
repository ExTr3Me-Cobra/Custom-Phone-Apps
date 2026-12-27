"""Makes Demi Lab's stock pictures (lab/stock) from four free photos, with flaws added on purpose so each
picture tool has something easy and something hard to fix. Run: python make_stock.py <folder of sources> <lab/stock>

Sources (from scikit-image's sample data, all free to reuse):
  astronaut.png  Eileen Collins, NASA photo, public domain
  chelsea.png    "Chelsea" the cat, Stefan van der Walt, CC0
  coffee.png     cup of coffee, Rachel Michetti / Pikolo Espresso Bar, CC0
  rocket.jpg     Falcon 9 on the pad, SpaceX, CC0
"""
import io, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

src, out = sys.argv[1], sys.argv[2]
rng = np.random.default_rng(7)
load = lambda n: Image.open(f"{src}/{n}").convert("RGB")
astro, cat, coffee, rocket = load("astronaut.png"), load("chelsea.png"), load("coffee.png"), load("rocket.jpg")
arr = lambda im: np.asarray(im, np.float32) / 255.0
pic = lambda a: Image.fromarray((np.clip(a, 0, 1) * 255).round().astype(np.uint8))
def save(im, name, q=92): im.save(f"{out}/{name}", quality=q)
def noisy(im, sigma): return pic(arr(im) + rng.normal(0, sigma / 255.0, (im.height, im.width, 3)))
def jpeg(im, q):
    b = io.BytesIO(); im.save(b, "JPEG", quality=q); return Image.open(io.BytesIO(b.getvalue())).convert("RGB")
def motion(im, n):
    k = np.zeros((n, n), np.float32); k[n // 2, :] = 1.0 / n
    return im.filter(ImageFilter.Kernel((n, n), k.ravel().tolist(), 1)) if n <= 5 else Image.fromarray(
        np.stack([np.apply_along_axis(lambda r: np.convolve(r, np.ones(n) / n, "same"), 1, np.asarray(im, np.float32)[..., c]) for c in range(3)], 2).clip(0, 255).astype(np.uint8))
def font(size):
    try: return ImageFont.load_default(size=size)
    except TypeError: return ImageFont.load_default()
def write(im, lines):
    im = im.copy(); d = ImageDraw.Draw(im)
    for text, xy, size, fill in lines:
        d.text(xy, text, font=font(size), fill=fill, stroke_width=max(1, size // 14), stroke_fill=(0, 0, 0) if sum(fill) > 380 else (255, 255, 255))
    return im

save(astro, "astro.jpg"); save(cat, "cat.jpg"); save(coffee, "coffee.jpg"); save(rocket, "rocket.jpg")
save(pic(arr(astro) ** 1.8 * 0.28), "astro_dark.jpg")
save(noisy(pic(arr(astro) ** 2.0 * 0.07), 5), "astro_dark_hard.jpg")
save(pic(arr(astro) * 1.3 + 0.10), "astro_over.jpg")     # washed out, but the face is still there to bring back
save(astro.resize((160, 160), Image.LANCZOS), "astro_small.jpg", 85)
save(astro.filter(ImageFilter.GaussianBlur(2.0)), "astro_blur.jpg")
save(motion(cat, 13), "cat_motion.jpg")
save(noisy(coffee, 12), "coffee_noise.jpg"); save(noisy(coffee, 34), "coffee_noise_hard.jpg")
save(jpeg(rocket, 12), "rocket_jpeg.jpg", 95); save(jpeg(rocket.resize((320, 214), Image.LANCZOS), 5), "rocket_jpeg_hard.jpg", 95)
save(write(coffee, [("GOOD MORNING", (40, 330), 44, (255, 255, 255))]), "coffee_text.jpg")
save(write(rocket, [("LAUNCH DAY", (24, 20), 30, (255, 255, 255)), ("photo: test archive 2015", (430, 400), 15, (255, 235, 120)),
                    ("PAD 40", (300, 190), 20, (20, 20, 20))]), "rocket_text_hard.jpg")
save(rocket.rotate(7, resample=Image.BICUBIC, expand=False), "rocket_tilt.jpg")
# red eyes: a red disc with a small highlight over each pupil (positions passed in, found with a face finder)
if len(sys.argv) > 3:
    eyes = [tuple(float(v) for v in p.split(",")) for p in sys.argv[3].split(";")]
    a = arr(astro).copy(); yy, xx = np.mgrid[0:astro.height, 0:astro.width]
    for ex, ey in eyes:
        r2 = (xx - ex) ** 2 + (yy - ey) ** 2
        w = np.clip(1.2 - r2 / 4.5 ** 2, 0, 1)[..., None]
        a = a * (1 - w) + np.array([0.86, 0.06, 0.05], np.float32) * w
        a[r2 < 1.3] = [1.0, 0.85, 0.8]
    save(pic(a), "astro_redeye.jpg", 95)
