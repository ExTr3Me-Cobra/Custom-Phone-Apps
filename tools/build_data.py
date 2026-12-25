"""Builds data/body.json, data/thumbs.json, img/thumbs.webp and the icons from a checkout of the Android app.
Usage: python3 tools/build_data.py <path to app/src/main of claude/loadout-app>"""
import json, os, re, sys
from PIL import Image
src = sys.argv[1]; root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
k = src + '/java/com/ironlog/app/'
def regions(f):
    out = []
    for m in re.finditer(r'Region\("([^"]+)", floatArrayOf\(([^)]*)\), ([^,]+), (true|false)\)', open(k + f).read()):
        num = lambda s: float(s.strip().rstrip('f'))
        out.append([m[1], [num(x) for x in m[2].split(',')], None if m[3] == 'null' else num(m[3])])
    return out
json.dump({'m': regions('BodyMapData.kt'), 'f': regions('BodyMapDataF.kt')}, open(root + '/data/body.json', 'w'), separators=(',', ':'))
pics = sorted(os.listdir(src + '/assets/pictures')); COLS = 28; S = 96
sheet = Image.new('RGB', (COLS * S, -(-len(pics) // COLS) * S), 'white')
for i, p in enumerate(pics):
    sheet.paste(Image.open(f'{src}/assets/pictures/{p}').convert('RGB').resize((S, S), Image.LANCZOS), (i % COLS * S, i // COLS * S))
sheet.save(root + '/img/thumbs.webp', quality=72)
json.dump({'cols': COLS, 'rows': sheet.height // S, 'names': [p[:-4] for p in pics]}, open(root + '/data/thumbs.json', 'w'), separators=(',', ':'))
fg = Image.open(src + '/res/drawable-nodpi/ic_launcher_fg.png').convert('RGBA')
for s in (180, 192, 512):
    im = Image.new('RGBA', (s, s), (0, 0, 0, 255)); im.alpha_composite(fg.resize((s, s), Image.LANCZOS)); im.convert('RGB').save(f'{root}/img/icon-{s}.png')
