"""Action Mirror: records mouse movement, clicks, scrolling and keys exactly, and plays them back.
Small always-on-top overlay. Hotkeys (F9 record, F10 play, F11 stop by default) are never recorded."""
import ctypes, json, logging, random, sys, threading, time, traceback
from ctypes import wintypes
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, messagebox, simpledialog

# Real screen pixels on every monitor and scaling setting.
try: ctypes.windll.shcore.SetProcessDpiAwareness(2)
except Exception:
    try: ctypes.windll.user32.SetProcessDPIAware()
    except Exception: pass
ctypes.windll.winmm.timeBeginPeriod(1)  # 1 ms timer resolution while running

from pynput import keyboard, mouse  # noqa: E402

APP = 'Action Mirror'
HERE = Path(sys.executable).parent if getattr(sys, 'frozen', False) else Path(__file__).parent
SETTINGS = HERE / 'settings.json'
logging.basicConfig(filename=HERE / 'action_mirror.log', level=logging.INFO, encoding='utf-8',
                    format='%(asctime)s.%(msecs)03d %(levelname)s [%(threadName)s] %(message)s', datefmt='%Y-%m-%d %H:%M:%S')
log = logging.getLogger('am')
sys.excepthook = lambda t, v, tb: log.critical(''.join(traceback.format_exception(t, v, tb)))
threading.excepthook = lambda a: log.critical(''.join(traceback.format_exception(a.exc_type, a.exc_value, a.exc_traceback)))
SPEEDS = [1, 2, 5, 10, 15]
PIXEL_JITTER = 2  # mouse positions move up to this many pixels when an offset is set


def key_id(k):
    """A stable name for a key: 'Key.f9', or 'vk65' for normal keys (keyboard-layout safe)."""
    if isinstance(k, keyboard.Key): return str(k)
    if getattr(k, 'vk', None) is not None: return f'vk{k.vk}'
    return f'ch{k.char}'


def key_obj(s):
    if s.startswith('Key.'): return getattr(keyboard.Key, s[4:])
    if s.startswith('vk'): return keyboard.KeyCode.from_vk(int(s[2:]))
    return keyboard.KeyCode.from_char(s[2:])


def key_label(s):
    if s.startswith('Key.'): return s[4:].upper()
    if s.startswith('vk'):
        v = int(s[2:]); return chr(v) if 48 <= v <= 90 else f'VK{v}'
    return s[2:]


class App:
    def __init__(self, root):
        self.root = root
        try: self.s = json.loads(SETTINGS.read_text())
        except Exception: self.s = {}
        self.hot = self.s.get('hot', {'rec': 'Key.f9', 'play': 'Key.f10', 'stop': 'Key.f11'})
        self.events = []; self.recording = False; self.playing = False; self.stop_flag = threading.Event()
        self.speed_i = 0; self.remap_wait = None; self.remap_armed = False; self.held_hot = set()
        self.kb = keyboard.Controller(); self.ms = mouse.Controller()
        log.info('=== %s start', APP)
        self.build()
        keyboard.Listener(on_press=self.k_down, on_release=self.k_up, daemon=True).start()
        mouse.Listener(on_move=self.m_move, on_click=self.m_click, on_scroll=self.m_scroll, daemon=True).start()

    # ---------- overlay ----------
    def build(self):
        r = self.root; r.title(APP); r.overrideredirect(True); r.attributes('-topmost', True); r.attributes('-alpha', 0.85)
        r.configure(bg='#202024'); r.geometry(self.s.get('pos', '+40+40'))
        bar = tk.Label(r, text='⠿ Action Mirror', bg='#2c2c32', fg='#ddd', font=('Segoe UI', 9, 'bold'), anchor='w', padx=6)
        bar.grid(row=0, column=0, columnspan=4, sticky='ew')
        bar.bind('<ButtonPress-1>', lambda e: setattr(self, 'drag', (e.x, e.y)))
        bar.bind('<B1-Motion>', self.move)
        tk.Button(r, text='✕', command=self.quit, bg='#2c2c32', fg='#ddd', bd=0).grid(row=0, column=4, sticky='e')
        B = dict(bg='#34343c', fg='white', activebackground='#4a4a55', bd=0, font=('Segoe UI', 9), width=9, pady=4)
        self.b_rec = tk.Button(r, command=self.toggle_rec, **B); self.b_rec.grid(row=1, column=0, padx=2, pady=2)
        self.b_play = tk.Button(r, command=self.play, **B); self.b_play.grid(row=1, column=1, padx=2, pady=2)
        self.b_stop = tk.Button(r, command=self.stop, **B); self.b_stop.grid(row=1, column=2, padx=2, pady=2)
        self.b_speed = tk.Button(r, text='x1', command=self.speed, **{**B, 'width': 4}); self.b_speed.grid(row=1, column=3, padx=2)
        self.b_remap = tk.Button(r, text='Remap', command=self.remap, **{**B, 'width': 6}); self.b_remap.grid(row=1, column=4, padx=2)
        L = dict(bg='#202024', fg='#ccc', font=('Segoe UI', 9))
        tk.Label(r, text='Repeat', **L).grid(row=2, column=0, sticky='e')
        self.rep = tk.StringVar(value=str(self.s.get('rep', 1))); tk.Entry(r, textvariable=self.rep, width=6).grid(row=2, column=1, sticky='w')
        self.inf = tk.BooleanVar(value=self.s.get('inf', False))
        tk.Checkbutton(r, text='Infinite', variable=self.inf, selectcolor='#202024', activebackground='#202024', **L).grid(row=2, column=2, sticky='w')
        tk.Label(r, text='Offset ms', **L).grid(row=2, column=3, sticky='e')
        self.off = tk.StringVar(value=str(self.s.get('off', 0))); tk.Entry(r, textvariable=self.off, width=5).grid(row=2, column=4, sticky='w')
        tk.Button(r, text='Save', command=self.save, **{**B, 'width': 6}).grid(row=3, column=0, pady=2)
        tk.Button(r, text='Load', command=self.load, **{**B, 'width': 6}).grid(row=3, column=1, pady=2)
        self.status = tk.Label(r, text='Ready', anchor='w', **L); self.status.grid(row=3, column=2, columnspan=3, sticky='ew')
        self.labels()

    def labels(self):
        self.b_rec.config(text=('■ Stop rec' if self.recording else '● Record') + f'\n{key_label(self.hot["rec"])}')
        self.b_play.config(text=f'▶ Play\n{key_label(self.hot["play"])}')
        self.b_stop.config(text=f'⏹ Stop\n{key_label(self.hot["stop"])}')

    def move(self, e):
        x, y = self.root.winfo_x() + e.x - self.drag[0], self.root.winfo_y() + e.y - self.drag[1]
        self.root.geometry(f'+{x}+{y}'); self.s['pos'] = f'+{x}+{y}'

    def click_through(self, on):
        """While recording the overlay ignores the mouse: clicks pass to whatever is underneath."""
        hwnd = ctypes.windll.user32.GetParent(self.root.winfo_id()) or self.root.winfo_id()
        GWL_EXSTYLE, LAYERED, TRANSPARENT = -20, 0x80000, 0x20
        st = ctypes.windll.user32.GetWindowLongW(hwnd, GWL_EXSTYLE)
        st = (st | LAYERED | TRANSPARENT) if on else (st & ~TRANSPARENT)
        ctypes.windll.user32.SetWindowLongW(hwnd, GWL_EXSTYLE, st)
        self.root.attributes('-alpha', 0.45 if on else 0.85)

    def say(self, t): self.root.after(0, lambda: self.status.config(text=t))

    def save_settings(self):
        self.s.update(hot=self.hot, rep=self.rep.get(), inf=self.inf.get(), off=self.off.get())
        try: SETTINGS.write_text(json.dumps(self.s))
        except Exception: log.exception('settings')

    # ---------- hotkeys & remap ----------
    def k_down(self, k):
        kid = key_id(k)
        if self.remap_wait:
            which = self.remap_wait; self.remap_wait = None
            if kid in self.hot.values() and self.hot[which] != kid:
                self.say(f'{key_label(kid)} is already used')
            else:
                self.hot[which] = kid; self.save_settings(); self.say(f'{which} → {key_label(kid)}'); log.info('remap %s -> %s', which, kid)
            self.held_hot.add(kid); self.root.after(0, self.labels); return
        if kid in self.hot.values():
            if kid in self.held_hot: return  # held down: ignore repeats
            self.held_hot.add(kid)
            act = next(a for a, v in self.hot.items() if v == kid)
            self.root.after(0, {'rec': self.toggle_rec, 'play': self.play, 'stop': self.stop}[act]); return
        self.rec(('k', kid, True))

    def k_up(self, k):
        kid = key_id(k)
        if kid in self.held_hot: self.held_hot.discard(kid); return
        if kid in self.hot.values(): return
        self.rec(('k', kid, False))

    def remap(self):
        if self.recording or self.playing: return
        self.remap_armed = True; self.say('Remap: click Record, Play or Stop')

    def armed(self, which):
        if self.remap_armed:
            self.remap_armed = False; self.remap_wait = which; self.say(f'Press a key for {which}…'); return True
        return False

    # ---------- recording ----------
    def rec(self, ev):
        if self.recording: self.events.append((time.perf_counter() - self.t0, *ev))

    def m_move(self, x, y): self.rec(('m', x, y))
    def m_click(self, x, y, b, p): self.rec(('c', x, y, b.name, p))
    def m_scroll(self, x, y, dx, dy): self.rec(('s', x, y, dx, dy))

    def toggle_rec(self):
        if self.armed('rec') or self.playing: return
        if not self.recording:
            self.events = []; self.t0 = time.perf_counter(); self.recording = True
            self.click_through(True); self.say('Recording…'); log.info('record start')
        else:
            self.recording = False; self.click_through(False)
            n = len(self.events); dur = self.events[-1][0] if n else 0
            self.say(f'Recorded {n} actions, {dur:.1f}s'); log.info('record stop: %d events, %.2fs', n, dur)
        self.labels()

    # ---------- playback ----------
    def speed(self):
        self.speed_i = (self.speed_i + 1) % len(SPEEDS); self.b_speed.config(text=f'x{SPEEDS[self.speed_i]}')

    def play(self):
        if self.armed('play') or self.recording or self.playing: return
        if not self.events: return self.say('Nothing recorded')
        try:
            reps = 0 if self.inf.get() else max(1, int(self.rep.get()))
            off = max(0.0, float(self.off.get() or 0)) / 1000
        except ValueError:
            return self.say('Repeat and offset must be numbers')
        self.save_settings(); self.stop_flag.clear(); self.playing = True
        threading.Thread(target=self.run, args=(reps, SPEEDS[self.speed_i], off), name='play', daemon=True).start()

    def stop(self):
        if self.armed('stop'): return
        self.stop_flag.set()

    def wait_until(self, t):
        """Sleeps until perf_counter reaches t: coarse sleep, then a short spin for exact timing."""
        while True:
            d = t - time.perf_counter()
            if d <= 0 or self.stop_flag.is_set(): return
            time.sleep(d - 0.002) if d > 0.003 else None

    def run(self, reps, speed, off):
        log.info('play: reps=%s speed=x%s offset=%.0fms', reps or 'inf', speed, off * 1000)
        held_k, held_b = set(), set()
        jx = PIXEL_JITTER if off > 0 else 0
        n = 0
        try:
            while not self.stop_flag.is_set() and (reps == 0 or n < reps):
                n += 1; self.say(f'Playing {n}/{reps or "∞"} at x{speed}')
                # Timing offset: each click and key moves up to ±offset; order is always kept.
                times, last = [], 0.0
                for ev in self.events:
                    t = ev[0] / speed
                    if off and ev[1] in ('c', 'k'): t += random.uniform(-off, off)
                    t = max(t, last); times.append(t); last = t
                dx, dy = random.randint(-jx, jx), random.randint(-jx, jx)  # small position nudge for this run
                start = time.perf_counter()
                for t, ev in zip(times, self.events):
                    if self.stop_flag.is_set(): break
                    self.wait_until(start + t)
                    kind = ev[1]
                    if kind == 'm': self.ms.position = (ev[2] + dx, ev[3] + dy)
                    elif kind == 'c':
                        self.ms.position = (ev[2] + dx, ev[3] + dy); b = getattr(mouse.Button, ev[4])
                        (self.ms.press(b), held_b.add(b)) if ev[5] else (self.ms.release(b), held_b.discard(b))
                    elif kind == 's': self.ms.position = (ev[2] + dx, ev[3] + dy); self.ms.scroll(ev[4], ev[5])
                    elif kind == 'k':
                        k = key_obj(ev[2])
                        (self.kb.press(k), held_k.add(ev[2])) if ev[3] else (self.kb.release(k), held_k.discard(ev[2]))
        except Exception:
            log.exception('playback failed'); self.say('Playback error (see log)')
        finally:
            for k in list(held_k): self.kb.release(key_obj(k))  # never leave keys or buttons held down
            for b in list(held_b): self.ms.release(b)
            self.playing = False; log.info('play end after %d run(s)', n); self.say(f'Stopped after {n} run(s)')

    # ---------- files ----------
    def save(self):
        if not self.events: return self.say('Nothing to save')
        name = simpledialog.askstring(APP, 'Name this recording:', parent=self.root)
        if not name: return
        p = filedialog.asksaveasfilename(parent=self.root, initialdir=str(HERE), initialfile=f'{name}.amr',
                                         defaultextension='.amr', filetypes=[('Action Mirror recording', '*.amr')])
        if not p: return
        Path(p).write_text(json.dumps({'name': name, 'events': self.events})); self.say(f'Saved {Path(p).name}'); log.info('saved %s', p)

    def load(self):
        p = filedialog.askopenfilename(parent=self.root, initialdir=str(HERE), filetypes=[('Action Mirror recording', '*.amr')])
        if not p: return
        try:
            self.events = [tuple(e) for e in json.loads(Path(p).read_text())['events']]
            self.say(f'Loaded {Path(p).stem} ({len(self.events)} actions)'); log.info('loaded %s', p)
        except Exception as e:
            log.exception('load'); messagebox.showerror(APP, f'Could not load:\n{e}')

    def quit(self):
        self.stop_flag.set(); self.save_settings(); self.root.destroy()


if __name__ == '__main__':
    root = tk.Tk(); App(root); root.mainloop()
