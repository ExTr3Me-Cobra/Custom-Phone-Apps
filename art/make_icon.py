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
        R = 418 - 210 * max(t, 0)                          # wide base, narrow top
        yc = 790 - 285 * t
        ry = 0.30 * R
        w = (128 - 28 * max(t, 0)) * min(1.0, 0.01 + ((t - t0) / 0.1)) ** 0.8
        near = 0.954 * R * math.sin(th) + 0.3 * (790 - yc) / 0.954     # how near the viewer (seen from a little above)
        pts.append((CX + R * math.cos(th), yc + ry * math.sin(th), w, math.sin(th), t, near))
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
    # The coils are cut into short pieces. Each piece is a white line with a narrower black line
    # on top, so a piece drawn later covers the ones under it.
    chunks = []
    i0 = next(i for i, p in enumerate(h) if p[4] >= 0)
    for i in range(i0, len(h) - 1, 4):
        seg = h[max(0, i - 1):i + 6]
        mid = seg[len(seg) // 2]
        behind = mid[3] < 0 and abs(mid[0] - CX) < 230      # passes behind the stick
        chunks.append((behind, [(x, y) for x, y, *_ in seg], sum(p[2] for p in seg) / len(seg), mid[5]))

    # The tail thins to a point, and its outline thins with it.
    tp = h[:i0 + 6]
    oL, oR = edges([(x, y, w + min(LW, w * 0.5)) for x, y, w, *_ in tp])
    iL, iR = edges([(x, y, max(w - min(LW, w * 0.5), 0.1)) for x, y, w, *_ in tp])
    tail = f'<polygon points="{poly(oL + oR[::-1])}" fill="#fff"/><polygon points="{poly(iL + iR[::-1])}" fill="#000"/>'

    def piece(c):
        p, w = c[1], c[2]
        lw = min(LW, w * 0.5)       # the outline thins out with the tail
        return (f'<polyline points="{poly(p)}" fill="none" stroke="#fff" stroke-width="{w + lw:.1f}" stroke-linejoin="round" stroke-linecap="{"round" if w < 2 * LW else "butt"}"/>'
                f'<polyline points="{poly(p)}" fill="none" stroke="#000" stroke-width="{max(w - lw, 0.1):.1f}" stroke-linejoin="round" stroke-linecap="round"/>')

    # Pieces are drawn from the farthest to the nearest, so nearer coils hide farther ones.
    # The stick goes in after the pieces that pass behind it.
    back = "".join(piece(c) for c in sorted((c for c in chunks if c[0]), key=lambda c: c[3]))
    front = "".join(piece(c) for c in sorted((c for c in chunks if not c[0]), key=lambda c: c[3]))

    # Neck and head: up from the top coil, over the stick, head looking down to the left.
    xe, ye, we = h[-1][:3]
    dx, dy = h[-1][0] - h[-6][0], h[-1][1] - h[-6][1]
    d = math.hypot(dx, dy)
    c1 = (xe + dx / d * 170, ye + dy / d * 170)
    neck_c = bez((xe, ye), c1, (CX + 300, 60), (CX - 60, 118), 90) + \
             bez((CX - 60, 118), (CX - 105, 125), (CX - 138, 134), (CX - 165, 150), 16)
    NECK_W = 72
    neck = [(x, y, w) for x, y, w, *_ in h[-14:]]
    n = len(neck_c)
    for i, (x, y) in enumerate(neck_c):
        neck.append((x, y, we + (NECK_W - we) * min(1.0, (i + 1) / (n * 0.8))))     # the neck slims towards the head
    # Drawn like the coils, which copes with the tight turn.
    neck_art = "".join(piece((0, [(x, y) for x, y, _ in neck[max(0, i - 1):i + 6]], neck[min(i + 2, len(neck) - 1)][2]))
                       for i in range(0, len(neck) - 1, 4))

    # The head: a flat, angular viper head with a blunt snout, set on the end of the neck.
    bx, by = neck_c[-1]
    fx, fy = bx - neck_c[-4][0], by - neck_c[-4][1]
    fl = math.hypot(fx, fy); fx, fy = fx / fl, fy / fl          # forward (towards the snout)
    ux, uy = (fy, -fx) if -fx < 0 else (-fy, fx)                # the top side of the head (up on screen)
    def P(x, y): return f"{bx + x * fx + y * ux:.1f},{by + x * fy + y * uy:.1f}"
    hw = NECK_W / 2
    outline = (f"M{P(-6, hw)} Q{P(26, hw + 6)} {P(52, 66)} Q{P(84, 84)} {P(128, 70)} L{P(214, 36)} "
               f"Q{P(262, 16)} {P(264, -8)} Q{P(262, -30)} {P(226, -36)} L{P(120, -62)} "
               f"Q{P(66, -76)} {P(40, -56)} Q{P(22, -40)} {P(-6, -hw)}")
    head = (f'<path d="{outline} Z" fill="#000"/>'
            f'<path d="{outline}" fill="none" stroke="#fff" stroke-width="{LW}" stroke-linecap="round" stroke-linejoin="round"/>')
    eye = f'<path d="M{P(92, 44)} Q{P(150, 42)} {P(188, 8)} Q{P(124, -4)} {P(92, 44)} Z" fill="#fff"/>'
    line = f'fill="none" stroke="#fff" stroke-width="{LW-3}" stroke-linecap="round" stroke-linejoin="round"'
    tongue = (f'<path d="M{P(258, -18)} Q{P(286, -30)} {P(296, -52)} Q{P(326, -52)} {P(350, -84)}" {line}/>'
              f'<path d="M{P(296, -52)} Q{P(296, -86)} {P(280, -112)}" {line}/>')
    neck_art += head

    art = tail + back + stick() + front + tongue + neck_art + eye
    tr = f'translate({S/2*(1-scale):.1f},{S/2*(1-scale):.1f}) scale({scale})'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {S} {S}" width="{S}" height="{S}">'
            + (f'<rect width="{S}" height="{S}" fill="#000"/>' if bg else '')
            + f'<g transform="{tr}">{art}</g></svg>')

if __name__ == "__main__":
    open("ram_constrictor.svg", "w").write(build())
    # Launcher icon: Android crops the outer third, so the drawing is shrunk to stay inside.
    open("ram_constrictor_foreground.svg", "w").write(build(scale=0.62, bg=False))
