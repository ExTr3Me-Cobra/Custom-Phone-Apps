// Draws the island, the sea, the cannons and the explosions, and shows the list of events the host sends (see sim.js).
import * as T from './lib/three.js';
import { N, SIZE, CELL, HALF, COLORS, heading, rng } from './sim.js';
import { play as sound } from './sound.js';

const V = (x, y, z) => new T.Vector3(x, y, z), mix = (a, b, f) => a + (b - a) * f, clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const paint = (w, h, draw) => { const c = document.createElement('canvas'); c.width = w; c.height = h; draw(c.getContext('2d'), w, h); return c; };
const turnTo = (a, b, f) => a + Math.atan2(Math.sin(b - a), Math.cos(b - a)) * f;

export class View {
  constructor(canvas) {
    this.canvas = canvas; this.gl = new T.WebGLRenderer({ canvas, antialias: true, powerPreference: 'high-performance' });
    this.gl.shadowMap.enabled = true; this.gl.shadowMap.type = T.PCFShadowMap; this.sharp = Math.min(devicePixelRatio || 1, 2);
    this.scene = new T.Scene(); this.scene.fog = new T.Fog(0xbfd8ea, 130, 420); this.cam = new T.PerspectiveCamera(60, 1, 0.3, 900);
    this.time = 0; this.shake = 0; this.eye = V(0, 40, 80); this.look = V(0, 0, 0); this.mode = 'spin'; this.focus = null; this.bits = []; this.cannons = new Map(); this.balls = []; this.slow = 0;
    this.scene.add(new T.HemisphereLight(0xdcecff, 0x6f7f52, 1.7));
    const sun = this.sun = new T.DirectionalLight(0xfff0d0, 2.6); sun.position.set(60, 85, 35); sun.castShadow = true; sun.shadow.mapSize.set(2048, 2048);
    Object.assign(sun.shadow.camera, { left: -72, right: 72, top: 72, bottom: -72, near: 10, far: 230 }); sun.shadow.bias = -0.0006; sun.shadow.normalBias = 0.5; this.scene.add(sun);
    this.#sky(); this.#sea(); this.#puffs(); this.fit(); addEventListener('resize', () => this.fit());
  }
  fit() { const w = innerWidth, h = innerHeight; this.gl.setPixelRatio(this.sharp); this.gl.setSize(w, h, false); this.cam.aspect = w / h; this.cam.fov = w < h ? 72 : 55; this.cam.updateProjectionMatrix(); }
  #sky() {
    const r = rng(12), c = paint(2048, 1024, (g, w, h) => {
      const s = g.createLinearGradient(0, 0, 0, h * 0.52); s.addColorStop(0, '#2f6fd6'); s.addColorStop(0.55, '#62b4ee'); s.addColorStop(0.85, '#bfe3f3'); s.addColorStop(1, '#ffe2b8'); g.fillStyle = s; g.fillRect(0, 0, w, h);
      for (let n = 0; n < 24; n++) {
        const cx = r() * w, cy = h * (0.2 + 0.25 * r()), size = 26 + r() * 50 * (1.2 - cy / h * 1.4), blobs = [];
        for (let i = 0; i < 16; i++) { const a = (r() - 0.5) * 2; blobs.push([cx + a * size * 2.6, cy - (1 - a * a) * size * (0.3 + r() * 0.8), size * (0.35 + 0.6 * (1 - a * a)) * (0.7 + r() * 0.5)]); }
        for (const [tint, dy, k] of [['#c9b6dd', 8, 1.04], ['#ffd9cf', 2, 0.98], ['#ffffff', -6, 0.86]]) { g.fillStyle = tint; for (const [x, y, q] of blobs) for (const o of [0, -w, w]) { g.beginPath(); g.ellipse(x + o, y + dy, q * k, q * k * 0.62, 0, 0, 7); g.fill(); } }
      }
    });
    const t = new T.CanvasTexture(c); t.colorSpace = T.SRGBColorSpace;
    this.sky = new T.Mesh(new T.SphereGeometry(700, 40, 24), new T.MeshBasicMaterial({ map: t, side: T.BackSide, fog: false, depthWrite: false })); this.sky.renderOrder = -2; this.scene.add(this.sky);
    const far = new T.MeshLambertMaterial({ color: 0x5d8fa8 });
    for (const [a, d, s] of [[0.6, 330, 34], [0.8, 350, 22], [2.7, 340, 30], [4.4, 320, 26], [4.6, 335, 40]]) { const m = new T.Mesh(new T.ConeGeometry(s * 1.7, s, 7, 2), far); m.position.set(Math.sin(a) * d, s * 0.3, Math.cos(a) * d); m.rotation.y = a * 9; this.scene.add(m); }
  }
  #sea() {
    this.deep = new T.DataTexture(new Float32Array(N * N), N, N, T.RedFormat, T.FloatType); this.deep.minFilter = this.deep.magFilter = T.NearestFilter;
    this.water = new T.Mesh(new T.PlaneGeometry(1500, 1500).rotateX(-Math.PI / 2), new T.ShaderMaterial({ transparent: true, depthWrite: false, uniforms: { time: { value: 0 }, deep: { value: this.deep }, eye: { value: V(0, 0, 0) } },
      vertexShader: 'varying vec3 p; void main(){ p=(modelMatrix*vec4(position,1.)).xyz; gl_Position=projectionMatrix*viewMatrix*vec4(p,1.); }',
      // The depth is mixed by hand between four spots: phones do not all smooth this kind of picture themselves.
      fragmentShader: `precision highp float; varying vec3 p; uniform float time; uniform sampler2D deep; uniform vec3 eye;
        float h(vec2 a){ return fract(sin(dot(mod(a,289.),vec2(12.9898,78.233)))*43758.5453); }
        float n(vec2 a){ vec2 i=floor(a),f=fract(a); f=f*f*(3.-2.*f); return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+1.),f.x),f.y); }
        float g(vec2 i){ return texture2D(deep,(i+.5)/${N}.).r; }
        void main(){
          vec2 u=(p.xz+${HALF}.)/${CELL.toFixed(4)}; float d=5.;
          if(u.x>0.&&u.y>0.&&u.x<${N - 1}.&&u.y<${N - 1}.){ vec2 i=floor(u),f=fract(u); d=-mix(mix(g(i),g(i+vec2(1,0)),f.x),mix(g(i+vec2(0,1)),g(i+1.),f.x),f.y); }
          float far=length(p-eye), calm=exp(-far*.012), w=n(p.xz*.35+time*vec2(.5,.3))+.5*n(p.xz*.9-time*vec2(.4,.6));
          vec3 c=mix(vec3(.17,.79,.77),vec3(.03,.34,.66),smoothstep(0.,4.6,d+(w-.75)*.8)); c+=(w-.75)*.14*calm;
          c+=smoothstep(.80,.92,n(p.xz*1.3+time*vec2(.7,-.4))*n(p.xz*.7-time*.35)*1.5)*.5*calm;
          float edge=d+.22*sin(time*1.1+p.x*.25+p.z*.2)+(n(p.xz*1.1+time*.3)-.5)*.5; c=mix(c,vec3(1.),smoothstep(.55,.2,edge)*.85);
          c=mix(c,vec3(.55,.80,.90),1.-exp(-far*.0035)); gl_FragColor=vec4(c,mix(.62,1.,smoothstep(0.,2.6,d)));
        }` }));
    this.water.renderOrder = 1; this.scene.add(this.water);
  }
  #puffs() {
    const dot = (stops) => new T.CanvasTexture(paint(64, 64, g => { const s = g.createRadialGradient(32, 32, 0, 32, 32, 32); stops.forEach(([a, c]) => s.addColorStop(a, c)); g.fillStyle = s; g.fillRect(0, 0, 64, 64); }));
    this.looks = { soft: dot([[0, 'rgba(255,255,255,1)'], [0.55, 'rgba(255,255,255,.8)'], [1, 'rgba(255,255,255,0)']]), hard: dot([[0, '#fff'], [0.8, '#fff'], [0.9, 'rgba(255,255,255,0)'], [1, 'rgba(255,255,255,0)']]) };
    this.pool = Array.from({ length: 260 }, () => { const s = new T.Sprite(new T.SpriteMaterial({ map: this.looks.soft, transparent: true, depthWrite: false })); s.visible = false; s.renderOrder = 3; this.scene.add(s); return s; });
  }
  bit(x, y, z, o) { const s = this.pool.find(s => !s.visible); if (!s) return; s.visible = true; s.position.set(x, y, z); s.material.map = this.looks[o.look || 'soft']; s.material.color.set(o.c); s.material.opacity = 1; s.scale.setScalar(o.a); this.bits.push({ s, vx: 0, vy: 0, vz: 0, g: 0, b: o.a, age: 0, life: 1, c: o.c, c2: o.c, ...o }); }

  // ------------------------------------------------ a match
  /** Shows [w], this device's own copy of the match. */
  open(w) {
    if (this.stage) this.scene.remove(this.stage); this.stage = new T.Group(); this.scene.add(this.stage); this.w = w; this.cannons.clear(); this.balls = []; this.run = null; this.focus = null;
    const geo = this.geo = new T.PlaneGeometry(SIZE, SIZE, N - 1, N - 1).rotateX(-Math.PI / 2); geo.setAttribute('color', new T.BufferAttribute(new Float32Array(N * N * 3), 3));
    const grain = new T.CanvasTexture(paint(128, 128, g => { const r = rng(4); g.fillStyle = '#e9e9e9'; g.fillRect(0, 0, 128, 128); for (let i = 0; i < 1500; i++) { const v = 200 + r() * 55 | 0; g.fillStyle = `rgb(${v},${v},${v})`; g.fillRect(r() * 128, r() * 128, 1 + r() * 3, 1 + r() * 5); } })); grain.wrapS = grain.wrapT = T.RepeatWrapping; grain.repeat.set(26, 26); grain.colorSpace = T.SRGBColorSpace;
    this.land = new T.Mesh(geo, new T.MeshLambertMaterial({ vertexColors: true, map: grain })); this.land.receiveShadow = this.land.castShadow = true; this.stage.add(this.land);
    for (const p of w.players) this.#clear(p.x, p.z); this.#palms(); for (const p of w.players) this.#cannon(p); this.chests = []; this.ground(); this.setChests();
  }
  /** The ground as it is now. */
  ground() {
    const w = this.w, pos = this.geo.attributes.position, nor = this.geo.attributes.normal, col = this.geo.attributes.color, h = w.h;
    for (let j = 0; j < N; j++) for (let i = 0; i < N; i++) {
      const k = j * N + i, y = h[k]; pos.array[k * 3 + 1] = y;
      const nx = h[i ? k - 1 : k] - h[i < N - 1 ? k + 1 : k], nz = h[j ? k - N : k] - h[j < N - 1 ? k + N : k], l = 1 / Math.sqrt(nx * nx + nz * nz + 4 * CELL * CELL), up = 2 * CELL * l; nor.array[k * 3] = nx * l; nor.array[k * 3 + 1] = up; nor.array[k * 3 + 2] = nz * l;
      const v = ((i * 7919 + j * 104729) % 13) / 13, grass = clamp((y - 1 - v * 0.5) / 0.7, 0, 1), rock = clamp((0.8 - up) / 0.12, 0, 1), high = clamp((y - 6) / 8, 0, 1), d = w.dirt[k];
      let r = mix(0.93, mix(0.30, 0.52, high) + v * 0.05, grass), g = mix(0.78, mix(0.62, 0.66, high) + v * 0.05, grass), b = mix(0.47, mix(0.14, 0.2, high), grass);
      r = mix(r, 0.50 + v * 0.05, rock); g = mix(g, 0.42 + v * 0.04, rock); b = mix(b, 0.34, rock); r = mix(r, 0.42, d); g = mix(g, 0.27, d); b = mix(b, 0.15, d);
      col.array[k * 3] = r * r; col.array[k * 3 + 1] = g * g; col.array[k * 3 + 2] = b * b;
    }
    pos.needsUpdate = nor.needsUpdate = col.needsUpdate = true; this.geo.computeBoundingSphere(); this.deep.image.data.set(h); this.deep.needsUpdate = true; this.setPalms(); this.mapOld = true; this.setChests();
  }
  #palms() {
    const trunk = [], leaf = [], tri = (to, a, b, c, tint) => to.push([a, b, c, tint]);
    for (let i = 0; i < 6; i++) { const at = f => { const y = f * 5, x = f * f * 0.9; return [x, y, 0.26 - f * 0.12]; }, [x0, y0, r0] = at(i / 6), [x1, y1, r1] = at((i + 1) / 6); for (let s = 0; s < 6; s++) { const a = s / 6 * 6.283, b = (s + 1) / 6 * 6.283, q = (x, y, r, a) => [x + Math.cos(a) * r, y, Math.sin(a) * r], c = i % 2 ? [0.42, 0.27, 0.13] : [0.52, 0.35, 0.18]; tri(trunk, q(x0, y0, r0 * 1.15, a), q(x1, y1, r1, a), q(x1, y1, r1, b), c); tri(trunk, q(x0, y0, r0 * 1.15, a), q(x1, y1, r1, b), q(x0, y0, r0 * 1.15, b), c); } }
    for (let n = 0; n < 9; n++) { const a = n / 9 * 6.283 + (n % 2) * 0.2, dx = Math.cos(a), dz = Math.sin(a), at = (f, s) => { const w = Math.sin(Math.min(1, f * 1.15 + 0.12) * 3.05) * 0.42 * s; return [0.9 + dx * f * 2.7 - dz * w, 5 + f * 1.1 - f * f * 2.5 - Math.abs(w) * 0.45, dz * f * 2.7 + dx * w]; };
      for (let i = 0; i < 5; i++) for (const s of [-1, 1]) { const f = i / 5, e = (i + 1) / 5, c = s > 0 ? [0.12, 0.45, 0.1] : [0.2, 0.58, 0.14]; tri(leaf, at(f, 0), at(e, 0), at(e, s), c); tri(leaf, at(f, 0), at(e, s), at(f, s), c); } }
    const make = (list, side) => { const g = new T.BufferGeometry(), p = [], c = []; for (const [a, b, d, tint] of list) { p.push(...a, ...b, ...d); c.push(...tint, ...tint, ...tint); } g.setAttribute('position', new T.BufferAttribute(new Float32Array(p), 3)); g.setAttribute('color', new T.BufferAttribute(new Float32Array(c.map(v => v * v)), 3)); g.computeVertexNormals(); const m = new T.InstancedMesh(g, new T.MeshLambertMaterial({ vertexColors: true, side }), Math.max(1, this.w.palms.length)); m.castShadow = true; m.frustumCulled = false; this.stage.add(m); return m; };
    this.trees = [make(trunk, T.DoubleSide), make(leaf, T.DoubleSide)];
  }
  /** No palm stands between a cannon and whoever looks over it. Only for the eye: palms do not matter to the rules. */
  #clear(x, z) { for (const t of this.w.palms) if ((t.x - x) ** 2 + (t.z - z) ** 2 < 100) t.up = false; }
  setPalms() { const o = new T.Object3D(); this.w.palms.forEach((p, i) => { o.position.set(p.x, this.w.at(p.x, p.z) - 0.15, p.z); o.rotation.y = p.turn; o.scale.setScalar(p.up ? p.s : 0); o.updateMatrix(); for (const t of this.trees) t.setMatrixAt(i, o.matrix); }); for (const t of this.trees) t.instanceMatrix.needsUpdate = true; }
  #cannon(p) {
    const g = new T.Group(), base = new T.Group(), arm = new T.Group(), add = (to, geo, mat, x = 0, y = 0, z = 0) => { const m = new T.Mesh(geo, mat); m.position.set(x, y, z); m.castShadow = true; m.receiveShadow = true; to.add(m); return m; };
    const wood = new T.MeshLambertMaterial({ color: 0x7a4a22 }), dark = new T.MeshLambertMaterial({ color: 0x3c2614 }), gold = new T.MeshPhongMaterial({ color: 0xe0a92b, shininess: 90, specular: 0xfff0b0 }), body = new T.MeshPhongMaterial({ color: COLORS[p.color], shininess: 70, specular: 0x99a0aa }), black = new T.MeshLambertMaterial({ color: 0x101010 });
    for (const s of [-1, 1]) { add(base, new T.BoxGeometry(0.2, 0.75, 2), wood, s * 0.58, 0.72, -0.1); add(base, new T.BoxGeometry(0.22, 0.4, 0.8), wood, s * 0.58, 1.15, 0.1); for (const z of [0.6, -0.8]) { const w = add(base, new T.CylinderGeometry(0.42, 0.42, 0.18, 14), dark, s * 0.82, 0.42, z); w.rotation.z = Math.PI / 2; const c = add(base, new T.CylinderGeometry(0.13, 0.13, 0.24, 8), gold, s * 0.82, 0.42, z); c.rotation.z = Math.PI / 2; } }
    add(base, new T.BoxGeometry(1, 0.16, 1.7), wood, 0, 0.5, -0.1);
    const shape = [[0, -1.25], [0.2, -1.2], [0.24, -1.05], [0.5, -0.95], [0.6, -0.7], [0.58, 0], [0.46, 1], [0.42, 1.55], [0.55, 1.65], [0.56, 1.9], [0.36, 1.92], [0.3, 1.5]].map(([x, y]) => new T.Vector2(x, y));
    add(arm, new T.LatheGeometry(shape, 22).rotateX(Math.PI / 2), body); add(arm, new T.CylinderGeometry(0.31, 0.31, 0.1, 16).rotateX(Math.PI / 2), black, 0, 0, 1.6);
    for (const [z, r] of [[-0.62, 0.6], [0.15, 0.57], [1.05, 0.46]]) add(arm, new T.TorusGeometry(r, 0.065, 8, 22), gold, 0, 0, z); add(arm, new T.SphereGeometry(0.2, 10, 8), gold, 0, 0, -1.3); const pin = add(arm, new T.CylinderGeometry(0.17, 0.17, 1.5, 10), gold); pin.rotation.z = Math.PI / 2;
    arm.position.y = 1.3; base.add(arm); g.add(base);
    const tag = new T.Sprite(new T.SpriteMaterial({ map: new T.CanvasTexture(paint(256, 80, () => {})), transparent: true, depthTest: false, fog: false, sizeAttenuation: false })); tag.material.map.colorSpace = T.SRGBColorSpace; tag.position.y = 3.6; tag.scale.set(0.2, 0.0625, 1); tag.renderOrder = 5; g.add(tag);
    this.stage.add(g); const c = { g, base, arm, tag, yaw: p.yaw, pitch: p.pitch, x: p.x, y: p.y, z: p.z, kick: 0, gone: p.lives <= 0 }; this.cannons.set(p.id, c); this.tag(p); return c;
  }
  tag(p) {
    const c = this.cannons.get(p.id); if (!c) return; const m = c.tag.material.map, g = m.image.getContext('2d'); g.clearRect(0, 0, 256, 80);
    g.font = '700 34px "Lilita One", system-ui, sans-serif'; g.textAlign = 'center'; g.lineWidth = 7; g.strokeStyle = 'rgba(20,24,40,.9)'; g.lineJoin = 'round'; g.strokeText(p.name, 128, 36, 240); g.fillStyle = '#fff'; g.fillText(p.name, 128, 36, 240);
    g.fillStyle = 'rgba(20,24,40,.9)'; g.fillRect(48, 50, 160, 18); g.fillStyle = p.hp > 50 ? '#5fe36b' : p.hp > 25 ? '#ffc52e' : '#ff4d4d'; g.fillRect(51, 53, 154 * p.hp / 100, 12); m.needsUpdate = true; c.gone = p.lives <= 0;
  }
  setChests() {
    const w = this.w; if (!this.chests) return;
    w.chests.forEach((t, i) => { let m = this.chests[i]; if (!m) { m = this.chests[i] = new T.Group(); const red = new T.MeshLambertMaterial({ color: 0xd8262c }); for (const s of [-1, 1]) { const b = new T.Mesh(new T.BoxGeometry(3, 0.25, 0.65), red); b.rotation.y = s * Math.PI / 4; m.add(b); } this.stage.add(m); }
      const n = w.normal(t.x, t.z); m.position.set(t.x, w.at(t.x, t.z) + 0.12, t.z); m.rotation.set(Math.atan2(n.z, n.y), 0, -Math.atan2(n.x, n.y)); });
  }
  aim(id, yaw, pitch) { const c = this.cannons.get(id); if (c) { c.toYaw = yaw; c.toPitch = pitch; } }

  // ------------------------------------------------ showing a shot
  show(shot, told) { this.run = { ...shot, t: 0, at: 0, told }; this.balls = []; this.mode = 'shot'; this.focus = null; }
  #event(e) {
    const w = this.w, p = e.p && w.players.find(p => p.id === e.p), c = e.p && this.cannons.get(e.p);
    if (e.k === 'ball') { const m = new T.Mesh(new T.SphereGeometry(e.kind === 'roller' ? 0.5 : 0.36, 14, 10), e.kind === 'rocket' ? new T.MeshLambertMaterial({ color: 0xd8262c }) : e.kind === 'warp' ? new T.MeshBasicMaterial({ color: 0xb070ff }) : new T.MeshPhongMaterial({ color: 0x23262e, shininess: 80 })); m.castShadow = true; this.stage.add(m); this.balls.push({ m, e, from: this.run.t, puff: 0 }); }
    else if (e.k === 'shot') { sound.shot(); c.kick = 1; this.shake = Math.max(this.shake, 0.25); const d = heading(c.yaw, c.pitch), a = V(c.x + d.x * 2.4, c.y + 1.3 + d.y * 2.4, c.z + d.z * 2.4); for (let i = 0; i < 14; i++) this.bit(a.x, a.y, a.z, { c: i < 5 ? '#ffd060' : '#f1ede6', a: 0.5, b: 2.2, life: 0.4 + Math.random() * 0.7, vx: d.x * 5 * Math.random() + Math.random() - 0.5, vy: d.y * 5 * Math.random() + 0.6, vz: d.z * 5 * Math.random() + Math.random() - 0.5 }); }
    else if (e.k === 'boom') {
      sound.boom(e.r); if (navigator.vibrate) try { navigator.vibrate(e.r * 12 | 0); } catch (x) {} this.shake = Math.max(this.shake, 0.12 * e.r); this.seen = V(e.x, e.y, e.z); const n = 10 + e.r * 3, rnd = () => (Math.random() - 0.5) * 2;
      this.bit(e.x, e.y + 0.5, e.z, { c: '#fff6c8', a: e.r, b: e.r * 2.6, life: 0.18 });
      for (let i = 0; i < n; i++) this.bit(e.x + rnd() * e.r * 0.3, e.y + 0.4, e.z + rnd() * e.r * 0.3, { c: ['#ffd84a', '#ff9a1f', '#ff5a1f'][i % 3], c2: '#4a4040', a: e.r * 0.35, b: e.r * 0.9, life: 0.5 + Math.random() * 0.8, vx: rnd() * e.r, vy: 1 + Math.random() * e.r * 1.2, vz: rnd() * e.r });
      for (let i = 0; i < n; i++) this.bit(e.x, e.y + 0.4, e.z, { look: 'hard', c: ['#5a3a1c', '#7a5226', '#3d2812'][i % 3], a: 0.15 + Math.random() * 0.35, life: 1.4, g: 18, vx: rnd() * e.r * 1.8, vy: 6 + Math.random() * e.r * 2, vz: rnd() * e.r * 1.8 });
    } else if (e.k === 'splash') { sound.splash(); this.seen = V(e.x, 0, e.z); for (let i = 0; i < 26; i++) this.bit(e.x, 0.1, e.z, { c: i % 3 ? '#eafcff' : '#8fdcf0', a: 0.4, b: 0.9, life: 1.1, g: 16, vx: (Math.random() - 0.5) * 5, vy: 5 + Math.random() * 8, vz: (Math.random() - 0.5) * 5 }); }
    else if (e.k === 'puff') { sound.puff(); for (let i = 0; i < 14; i++) this.bit(e.x, e.y + 1, e.z, { c: i % 2 ? '#e9dcff' : '#ffffff', a: 0.6, b: 2.4, life: 0.8, vx: (Math.random() - 0.5) * 7, vy: Math.random() * 4, vz: (Math.random() - 0.5) * 7 }); }
    else if (e.k === 'edit') { w.edit(e.e); this.ground(); }
    else if (e.k === 'drop') { p.y = e.y; }
    else if (e.k === 'hurt') { p.hp = e.hp; this.tag(p); }
    else if (e.k === 'gold') { p.gold += e.gold; }
    else if (e.k === 'lost') { sound.lost(); p.hp = 0; p.lives = e.lives; this.tag(p); c.gone = true; for (let i = 0; i < 24; i++) this.bit(c.x, c.y + 1, c.z, { look: 'hard', c: i % 3 ? COLORS[p.color] : '#e0a92b', a: 0.4, life: 1.5, g: 14, vx: (Math.random() - 0.5) * 12, vy: 5 + Math.random() * 9, vz: (Math.random() - 0.5) * 12 }); }
    else if (e.k === 'move') { sound.puff(); p.x = e.x; p.y = e.y; p.z = e.z; if (p.hp <= 0) p.hp = 100; c.x = e.x; c.y = e.y; c.z = e.z; this.#clear(e.x, e.z); this.setPalms(); this.seen = V(e.x, e.y + 1, e.z); this.tag(p); this.mapOld = true; for (let i = 0; i < 14; i++) this.bit(e.x, e.y + 1, e.z, { c: '#e9dcff', a: 0.6, b: 2, life: 0.8, vx: (Math.random() - 0.5) * 6, vy: Math.random() * 4, vz: (Math.random() - 0.5) * 6 }); }
    else if (e.k === 'chest') { sound.coin(); for (let i = 0; i < 22; i++) this.bit(e.x, w.at(e.x, e.z) + 0.5, e.z, { look: 'hard', c: i % 2 ? '#ffd23e' : '#fff0a0', a: 0.35, life: 1.4, g: 15, vx: (Math.random() - 0.5) * 7, vy: 6 + Math.random() * 7, vz: (Math.random() - 0.5) * 7 }); }
    else if (e.k === 'hide') { w.chests[e.i] = e.c; this.setChests(); this.mapOld = true; }
    this.run.told(e, p);
  }
  #play(dt) {
    const r = this.run; r.t += dt; while (r.at < r.ev.length && r.ev[r.at].t <= r.t) this.#event(r.ev[r.at++]);
    let lead = null;
    for (const b of this.balls.slice()) {
      const f = (r.t - b.e.t) * 30, i = Math.floor(f), q = b.e.pts, last = q.length / 3 - 1, a = Math.min(i, last) * 3, c = Math.min(i + 1, last) * 3, k = Math.min(1, f - i); b.m.position.set(mix(q[a], q[c], k), mix(q[a + 1], q[c + 1], k), mix(q[a + 2], q[c + 2], k)); if (f > 0) { b.m.rotation.x += dt * 9; }
      if ((b.puff -= dt) < 0) { b.puff = 0.035; const s = b.m.position; this.bit(s.x, s.y, s.z, { c: b.e.kind === 'rocket' ? '#ffb340' : b.e.kind === 'warp' ? '#c79aff' : '#ffffff', c2: '#cfcfd6', a: 0.35, b: 0.75, life: 0.7 }); }
      if (f >= last) { this.stage.remove(b.m); this.balls.splice(this.balls.indexOf(b), 1); this.seen = b.m.position.clone(); } else if (!lead) lead = { p: b.m.position, d: V(q[c] - q[a], q[c + 1] - q[a + 1], q[c + 2] - q[a + 2]) };
    }
    this.lead = lead; if (r.t >= r.end) { for (const b of this.balls) this.stage.remove(b.m); this.balls = []; this.run = null; this.lead = this.seen = null; if (r.done) r.done(); }
  }

  // ------------------------------------------------ every picture
  frame(dt) {
    const raw = dt; dt = Math.min(dt, 0.05); this.time += dt; if (this.run) this.#play(dt);
    // A phone that cannot keep up gets a less sharp picture, then no shadows.
    this.slow = raw > 0.03 && raw < 0.5 ? this.slow + 1 : Math.max(0, this.slow - 2); if (this.slow > 60) { this.slow = 0; if (this.sharp > 1) { this.sharp = Math.max(1, this.sharp - 0.4); this.fit(); } else if (this.sun.castShadow) this.sun.castShadow = false; }
    if (this.w) for (const p of this.w.players) {
      const c = this.cannons.get(p.id); if (c.toYaw != null) { c.yaw = turnTo(c.yaw, c.toYaw, Math.min(1, dt * 14)); c.pitch = mix(c.pitch, c.toPitch, Math.min(1, dt * 14)); }
      if (c.y > p.y + 0.02) { c.fall = (c.fall || 0) + 22 * dt; c.y = Math.max(p.y, c.y - c.fall * dt); } else { c.fall = 0; c.y = mix(c.y, p.y, Math.min(1, dt * 8)); } c.kick = Math.max(0, c.kick - dt * 3); c.g.visible = !c.gone; if (p.lives > 0 && p.hp > 0) c.gone = false;
      const n = this.w.normal(c.x, c.z); c.g.position.set(c.x, c.y, c.z); c.g.rotation.set(Math.atan2(n.z, n.y) * 0.7, 0, -Math.atan2(n.x, n.y) * 0.7); c.base.rotation.y = c.yaw; c.arm.rotation.x = -c.pitch; c.arm.position.z = -0.55 * c.kick * c.kick; c.tag.visible = !(this.mode === 'aim' && this.focus === p.id);
    }
    for (const b of this.bits) { b.age += dt; const f = b.age / b.life, s = b.s; if (f >= 1) { s.visible = false; continue; } b.vy -= b.g * dt; if (!b.g) { const k = 1 - 1.8 * dt; b.vx *= k; b.vy *= k; b.vz *= k; } s.position.x += b.vx * dt; s.position.y += b.vy * dt; s.position.z += b.vz * dt; s.scale.setScalar(mix(b.a, b.b, Math.sqrt(f))); s.material.opacity = b.g ? Math.min(1, 3 - 3 * f) : 1 - f * f; if (b.c2 !== b.c) s.material.color.set(b.c).lerp((this.tint ||= new T.Color()).set(b.c2), Math.min(1, f * 1.6)); }
    this.bits = this.bits.filter(b => b.s.visible);
    this.#camera(dt); this.water.material.uniforms.time.value = this.time; this.water.material.uniforms.eye.value.copy(this.cam.position); this.sky.position.copy(this.cam.position); this.gl.render(this.scene, this.cam);
  }
  #camera(dt) {
    let eye, look, pace = 4; const c = this.focus && this.cannons.get(this.focus);
    if (this.above && this.w) { const y = c ? c.yaw : 0, x = c ? c.x * 0.35 : 0, z = c ? c.z * 0.35 : 0, far = innerWidth < innerHeight ? 95 : 72; eye = V(x - Math.sin(y) * far * 0.62, far, z - Math.cos(y) * far * 0.62); look = V(x, 0, z); }
    else if (this.run && this.lead) { const { p, d } = this.lead, l = Math.hypot(d.x, d.z) || 1; eye = V(p.x - d.x / l * 9, p.y + 3.5, p.z - d.z / l * 9); look = V(p.x + d.x / l * 7, p.y + (d.y < 0 ? -4 : -0.5), p.z + d.z / l * 7); pace = 5; this.way = [d.x / l, d.z / l]; }
    else if (this.run && this.seen) { const [a, b] = this.way || [0, 1]; eye = V(this.seen.x - a * 17, Math.max(this.seen.y, 0) + 10, this.seen.z - b * 17); look = this.seen; pace = 2.5; }
    else if (c && this.mode !== 'spin') { const d = heading(c.yaw, 0), up = Math.max(0, c.pitch); eye = V(c.x - d.x * 8.2, c.y + 5, c.z - d.z * 8.2); look = V(c.x + d.x * 18, c.y + 1 + up * 5, c.z + d.z * 18); pace = 7; }
    else { const a = this.time * 0.07; eye = V(Math.sin(a) * 84, 30, Math.cos(a) * 84); look = V(0, 2, 0); pace = 2; }
    if (this.w) eye.y = Math.max(eye.y, this.w.at(eye.x, eye.z) + 1.8, 1.6);
    const k = 1 - Math.exp(-pace * dt); this.eye.lerp(eye, k); this.look.lerp(look, k); if (this.w) this.eye.y = Math.max(this.eye.y, this.w.at(this.eye.x, this.eye.z) + 1.2);
    this.shake = Math.max(0, this.shake - dt * 1.6); const s = this.shake * 0.5; this.cam.position.copy(this.eye).add(V((Math.random() - 0.5) * s, (Math.random() - 0.5) * s, (Math.random() - 0.5) * s)); this.cam.lookAt(this.look);
  }
  /** The little map: north is up. [mine]: whose turn it is, shown with the way the barrel points. */
  drawMap(canvas, mine) {
    const w = this.w, g = canvas.getContext('2d'), S = canvas.width, at = v => (v + HALF) / SIZE * S; if (!w) return;
    if (this.mapOld || !this.mapPic) { this.mapOld = false; const M = 80; this.mapPic = paint(M, M, g => { const d = g.createImageData(M, M); for (let j = 0; j < M; j++) for (let i = 0; i < M; i++) { const y = w.h[Math.floor(j * 2) * N + Math.floor(i * 2)], k = (j * M + i) * 4, s = Math.floor(clamp(y, 0, 14) / 2) * 7; const c = y < -1.5 ? [38, 116, 176] : y < 0 ? [72, 170, 200] : y < 1.3 ? [240, 214, 150] : [70 + s, 140 + s, 60 + s * 0.6]; d.data.set([...c, 255], k); } g.putImageData(d, 0, 0); }); }
    g.imageSmoothingEnabled = true; g.drawImage(this.mapPic, 0, 0, S, S); g.lineCap = 'round';
    for (const t of w.chests) { const x = at(t.x), z = at(t.z), q = S * 0.022; g.strokeStyle = '#d8262c'; g.lineWidth = S * 0.016; g.beginPath(); g.moveTo(x - q, z - q); g.lineTo(x + q, z + q); g.moveTo(x + q, z - q); g.lineTo(x - q, z + q); g.stroke(); }
    for (const p of w.players) if (p.lives > 0) { const c = this.cannons.get(p.id), x = at(c.x), z = at(c.z); if (p.id === mine) { g.strokeStyle = 'rgba(255,255,255,.85)'; g.lineWidth = S * 0.014; g.beginPath(); g.moveTo(x, z); g.lineTo(x + Math.sin(c.yaw) * S * 0.2, z + Math.cos(c.yaw) * S * 0.2); g.stroke(); } g.fillStyle = COLORS[p.color]; g.strokeStyle = '#fff'; g.lineWidth = S * 0.012; g.beginPath(); g.arc(x, z, S * 0.034, 0, 7); g.fill(); g.stroke(); }
  }
}
