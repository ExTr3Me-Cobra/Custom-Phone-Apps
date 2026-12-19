"""Draws the app icon (icon.ico) at build time: a blue rounded square with a white download arrow."""
from PIL import Image, ImageDraw

S = 1024


def draw(size):
    im = Image.new('RGBA', (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((40, 40, S - 40, S - 40), radius=220, fill=(59, 130, 246))
    d.rounded_rectangle((40, 40, S - 40, S // 2), radius=220, fill=(80, 148, 250))
    d.rectangle((40, S // 2 - 230, S - 40, S // 2), fill=(80, 148, 250))
    d.rectangle((40, S // 2, S - 40, S // 2 + 1), fill=(59, 130, 246))
    w = 96
    d.rounded_rectangle((S // 2 - w // 2, 230, S // 2 + w // 2, 610), radius=w // 2, fill='white')
    d.polygon([(S // 2 - 230, 480), (S // 2 + 230, 480), (S // 2, 720)], fill='white')
    d.rounded_rectangle((260, 770, S - 260, 770 + w), radius=w // 2, fill='white')
    return im.resize((size, size), Image.LANCZOS)


if __name__ == '__main__':
    big = draw(256)
    big.save('icon.ico', sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
    big.save('icon.png')
