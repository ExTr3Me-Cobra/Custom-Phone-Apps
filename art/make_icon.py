#!/usr/bin/env python3
"""Draws the Ram Constrictor icon (a snake coiled round a RAM stick, wide at the base) as SVG."""
import math, sys

S = 1024
CX = 512
LW = 13                      # line width of the white outlines
STICK = (414, 610, 104, 940)  # left, right, top, bottom

T_END = 1 - 0.45 / (6 * math.pi)     # where the coils hand over to the neck

def helix():
    """Centre line of the coils, from the tail tip (bottom, behind) up to the neck (top)."""
    pts = []
    turns = 3.0
    n = 700
    t0 = -0.10                                              # the tail: an extra part-turn that thins to a point
    for i in range(n + 1):
        t = t0 + (T_END - t0) * i / n
        th = t * turns * 2 * math.pi                        # t=0 is at the right, then across the front
        R = 395 - 215 * max(t, 0) ** 0.9                    # wide base, narrow top
        yc = 770 - 470 * t
        ry = 6.4 * math.sqrt(R)
        w = (66 - 16 * max(t, 0)) * min(1.0, 0.01 + ((t - t0) / 0.1)) ** 0.8
        pts.append((CX + R * math.cos(th), yc + ry * math.sin(th), w, math.sin(th), t))
    return pts

def bez(p0, p1, p2, p3, n=60):
    out = []
    for i in range(1, n + 1):
        t = i / n; u = 1 - t
        out.append((u**3*p0[0] + 3*u*u*t*p1[0] + 3*u*t*t*p2[0] + t**3*p3[0],
                    u**3*p0[1] + 3*u*u*t*p1[1] + 3*u*t*t*p2[1] + t**3*p3[1]))
    return out

def edges(pts):
    """Left and right edge of a body section given (x, y, width) points."""
    L, Rr = [], []
    for i, (x, y, w) in enumerate(pts):
        a = pts[max(i - 1, 0)]; b = pts[min(i + 1, len(pts) - 1)]
        dx, dy = b[0] - a[0], b[1] - a[1]
        d = math.hypot(dx, dy) or 1
        nx, ny = -dy / d, dx / d
        L.append((x + nx * w / 2, y + ny * w / 2)); Rr.append((x - nx * w / 2, y - ny * w / 2))
    return L, Rr

def poly(points): return " ".join(f"{x:.1f},{y:.1f}" for x, y in points)

def body(pts, cap_start=False, cap_end=False):
    L, Rr = edges(pts)
    s = f'<polygon points="{poly(L + Rr[::-1])}" fill="#000"/>'
    line = f'fill="none" stroke="#fff" stroke-width="{LW}" stroke-linecap="round" stroke-linejoin="round"'
    if cap_end:      # one line round the tip (snout)
        s += f'<polyline points="{poly(L + Rr[::-1])}" {line}/>'
    else:
        s += f'<polyline points="{poly(L)}" {line}/><polyline points="{poly(Rr)}" {line}/>'
    return s

def coil(pts):
    """One half turn, drawn as a white line with a narrower black line on top."""
    w = sum(p[2] for p in pts) / len(pts)
    p = poly([(x, y) for x, y, _ in pts])
    return (f'<polyline points="{p}" fill="none" stroke="#fff" stroke-width="{w + LW:.1f}" stroke-linejoin="round"/>'
            f'<polyline points="{p}" fill="none" stroke="#000" stroke-width="{w - LW:.1f}" stroke-linejoin="round"/>')

def stick():
    l, r, t, b = STICK
    m = (l + r) / 2
    o = [f'<path d="M{l+16},{t} H{m-20} A20,20 0 0 0 {m+20},{t} H{r-16} Q{r},{t} {r},{t+16} V{b-16} Q{r},{b} {r-16},{b} '
         f'H{m+20} A20,20 0 0 0 {m-20},{b} H{l+16} Q{l},{b} {l},{b-16} V{t+16} Q{l},{t} {l+16},{t} Z" '
         f'fill="#000" stroke="#fff" stroke-width="{LW}" stroke-linejoin="round"/>']
    y = t + 52
    while y + 78 < b - 40:
        o.append(f'<rect x="{l+24}" y="{y}" width="84" height="78" rx="9" fill="none" stroke="#fff" stroke-width="{LW-3}"/>')
        y += 104
    y = t + 44
    while y + 14 < b - 36:
        o.append(f'<rect x="{r-48}" y="{y}" width="28" height="14" fill="#fff"/>')
        y += 30
    return "".join(o)

def build(scale=1.0, bg=True):
    h = helix()
    # The coils are cut into short pieces, drawn from the farthest to the nearest, so nearer
    # parts cover farther ones. Each piece is a white line with a narrower black line on top.
    chunks = []
    i0 = next(i for i, p in enumerate(h) if p[4] >= 0)
    for i in range(i0, len(h) - 1, 4):
        seg = h[max(0, i - 1):i + 6]
        chunks.append((seg[len(seg) // 2][3], [(x, y) for x, y, *_ in seg], sum(p[2] for p in seg) / len(seg)))

    # The tail thins to a point, and its outline thins with it.
    tp = h[:i0 + 6]
    oL, oR = edges([(x, y, w + min(LW, w * 0.5)) for x, y, w, *_ in tp])
    iL, iR = edges([(x, y, max(w - min(LW, w * 0.5), 0.1)) for x, y, w, *_ in tp])
    tail = f'<polygon points="{poly(oL + oR[::-1])}" fill="#fff"/><polygon points="{poly(iL + iR[::-1])}" fill="#000"/>'
    chunks.sort(key=lambda c: c[0])

    def piece(c):
        _, p, w = c
        lw = min(LW, w * 0.5)       # the outline thins out with the tail
        return (f'<polyline points="{poly(p)}" fill="none" stroke="#fff" stroke-width="{w + lw:.1f}" stroke-linejoin="round" stroke-linecap="{"round" if w < 2 * LW else "butt"}"/>'
                f'<polyline points="{poly(p)}" fill="none" stroke="#000" stroke-width="{max(w - lw, 0.1):.1f}" stroke-linejoin="round" stroke-linecap="round"/>')

    back = "".join(piece(c) for c in chunks if c[0] < 0)
    front = "".join(piece(c) for c in chunks if c[0] >= 0)

    # Neck and head: up from the top coil, over the stick, head looking down to the left.
    xe, ye, we, _, _ = h[-1]
    dx, dy = h[-1][0] - h[-6][0], h[-1][1] - h[-6][1]
    d = math.hypot(dx, dy)
    c1 = (xe + dx / d * 150, ye + dy / d * 150)
    neck_c = bez((xe, ye), c1, (CX + 190, 70), (CX - 70, 112), 70) + \
             bez((CX - 70, 112), (CX - 170, 128), (CX - 262, 166), (CX - 330, 236), 40)
    neck = [(x, y, w) for x, y, w, _, _ in h[-14:]]
    n = len(neck_c)
    for i, (x, y) in enumerate(neck_c):
        t = (i + 1) / n
        if t < 0.55: w = we
        elif t < 0.80: w = we + (118 - we) * math.sin((t - 0.55) / 0.25 * math.pi / 2)     # widen into the head
        else: w = 118 * math.cos((t - 0.80) / 0.20 * math.pi / 2) ** 0.55 + 6               # round off to the snout
        neck.append((x, y, w))
    sx, sy = neck_c[-1]

    # The even part of the neck is drawn like the coils (copes with the tight turn); the head as one shape.
    cut = int(len(neck) * 0.5)
    neck_art = "".join(piece((0, [(x, y) for x, y, _ in neck[max(0, i - 1):i + 6]], we)) for i in range(0, cut + 4, 4))
    neck_art += body(neck[cut:], cap_end=True)

    line = f'fill="none" stroke="#fff" stroke-width="{LW-3}" stroke-linecap="round"'
    tongue = (f'<path d="M{sx-2:.0f},{sy+2:.0f} q-22,26 -30,54 q-6,-34 -32,-52 M{sx-32:.0f},{sy+56:.0f} q14,-22 8,-58" {line}/>'
              .replace("\n", ""))
    tongue = (f'<path d="M{sx:.0f},{sy:.0f} l-22,30" {line}/>'
              f'<path d="M{sx-22:.0f},{sy+30:.0f} q-30,10 -44,46" {line}/>'
              f'<path d="M{sx-22:.0f},{sy+30:.0f} q0,30 12,52" {line}/>')
    ex, ey = neck_c[int(n * 0.80)]
    eye = f'<path d="M{ex-34:.0f},{ey+22:.0f} q30,-34 62,-36 q-10,38 -62,36 Z" fill="#fff"/>'

    art = tail + back + stick() + front + tongue + neck_art + eye
    tr = f'translate({S/2*(1-scale):.1f},{S/2*(1-scale):.1f}) scale({scale})'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {S} {S}" width="{S}" height="{S}">'
            + (f'<rect width="{S}" height="{S}" fill="#000"/>' if bg else '')
            + f'<g transform="{tr}">{art}</g></svg>')

if __name__ == "__main__":
    open("ram_constrictor.svg", "w").write(build())
    # Launcher icon: Android crops the outer third, so the drawing is shrunk to stay inside.
    open("ram_constrictor_foreground.svg", "w").write(build(scale=0.62, bg=False))
