// The muscle heatmap: the body picture with muscles shaded, drawn on a canvas.
let shapes, imgs;
export async function init(json) {
  const make = list => list.flatMap(([m, pts, mirror]) => [null, ...(mirror == null ? [] : [mirror])].map(mx => {
    const p = new Path2D();
    for (let i = 0; i < pts.length; i += 2) p.lineTo(mx == null ? pts[i] : 2 * mx - pts[i], pts[i + 1]);
    p.closePath(); return { m, p };
  }));
  shapes = { m: make(json.m), f: make(json.f) };
  const img = src => new Promise(ok => { const i = new Image(); i.onload = () => ok(i); i.onerror = () => ok(null); i.src = src; });
  const [m, f] = await Promise.all([img('img/body.jpg'), img('img/body_f.jpg')]);
  imgs = { m, f };
}
const STOPS = [[0, 255, 255, 255], [.12, 255, 210, 203], [.35, 244, 136, 124], [.65, 207, 48, 41], [1, 120, 0, 6]];
/** 0 = not worked (white) to 1 = worked hardest (dark red). */
export function heat(v) {
  const i = Math.max(1, STOPS.findIndex(s => s[0] >= Math.min(1, v))), a = STOPS[i - 1], b = STOPS[i], f = (Math.min(1, v) - a[0]) / (b[0] - a[0]);
  return `rgb(${[1, 2, 3].map(k => Math.round(a[k] + (b[k] - a[k]) * f)).join()})`;
}
const BOX = [60, 70, 962, 840];
/** Draws [levels] (muscle -> 0..1) on a canvas; with [colors] (muscle -> colour) in those colours instead. */
export function draw(canvas, levels, colors, male) {
  const sex = male ? 'm' : 'f', img = imgs?.[sex]; if (!img) return;
  const s = Math.min(1.5, canvas.clientWidth * Math.min(2, devicePixelRatio || 1) / BOX[2]) || .3;
  canvas.width = BOX[2] * s; canvas.height = BOX[3] * s;
  const c = canvas.getContext('2d');
  c.drawImage(img, ...BOX, 0, 0, canvas.width, canvas.height);
  if (!Object.values(levels).some(v => v > 0)) return;
  // The shading goes on a smaller layer first: scaling it up softens the edges, and overlaps don't darken twice.
  const t = document.createElement('canvas'), ts = Math.min(s, .5); t.width = BOX[2] * ts; t.height = BOX[3] * ts;
  const tc = t.getContext('2d');
  tc.fillStyle = '#fff'; tc.fillRect(0, 0, t.width, t.height); tc.scale(ts, ts); tc.translate(-BOX[0], -BOX[1]);
  for (const { m, p } of shapes[sex].filter(x => levels[x.m] > 0).sort((a, b) => levels[a.m] - levels[b.m])) { tc.fillStyle = colors?.[m] ?? heat(levels[m]); tc.fill(p); }
  c.globalCompositeOperation = 'multiply'; c.imageSmoothingQuality = 'high'; c.drawImage(t, 0, 0, canvas.width, canvas.height);
}
