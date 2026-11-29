"""Action Mirror: records mouse movement, clicks, scrolling and keys exactly, and plays them back.
Small always-on-top overlay. Hotkeys (F9 record, F10 play, F11 stop by default) are never recorded."""
import ctypes, json, logging, queue, random, sys, threading, time, traceback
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


APP = 'Action Mirror'
HERE = Path(sys.executable).parent if getattr(sys, 'frozen', False) else Path(__file__).parent
def _writable(d):
    try: d.mkdir(parents=True, exist_ok=True); (d / '.w').write_text('x'); (d / '.w').unlink(); return True
    except Exception: return False
# Settings, recordings and the log live next to the app; if Windows won't let it write there, in %LOCALAPPDATA%\ActionMirror.
if not _writable(HERE): HERE = Path(__import__('os').environ.get('LOCALAPPDATA', Path.home())) / 'ActionMirror'; HERE.mkdir(parents=True, exist_ok=True)
SETTINGS = HERE / 'settings.json'
logging.basicConfig(filename=HERE / 'action_mirror.log', level=logging.INFO, encoding='utf-8',
                    format='%(asctime)s.%(msecs)03d %(levelname)s [%(threadName)s] %(message)s', datefmt='%Y-%m-%d %H:%M:%S')
log = logging.getLogger('am')
import faulthandler; _crash = open(HERE / 'action_mirror_crash.log', 'a'); faulthandler.enable(_crash)  # native crashes
sys.excepthook = lambda t, v, tb: log.critical(''.join(traceback.format_exception(t, v, tb)))
threading.excepthook = lambda a: log.critical(''.join(traceback.format_exception(a.exc_type, a.exc_value, a.exc_traceback)))
try:
    from pynput import keyboard, mouse
except Exception:
    log.critical('could not load the input library %s', traceback.format_exc()); raise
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


class Tip:
    """A small pop-up with the button's name (and a short explanation) while the mouse is over it."""
    def __init__(self, w, name, text=None):
        self.w, self.name, self.text, self.tw = w, name, text, None
        w.bind('<Enter>', self.show, add='+'); w.bind('<Leave>', self.hide, add='+'); w.bind('<ButtonPress>', self.hide, add='+')

    blocked = staticmethod(lambda: False)  # set by the app: no tips while recording

    def show(self, e=None):
        self.hide()
        if Tip.blocked(): return
        tw = self.tw = tk.Toplevel(self.w); tw.overrideredirect(True); tw.attributes('-topmost', True)
        tw.geometry(f'+{self.w.winfo_rootx()}+{self.w.winfo_rooty() + self.w.winfo_height() + 4}')
        f = tk.Frame(tw, bg='#111', padx=6, pady=3); f.pack()
        tk.Label(f, text=self.name, bg='#111', fg='white', font=('Segoe UI', 9, 'bold')).pack(anchor='w')
        if self.text: tk.Label(f, text=self.text, bg='#111', fg='#bbb', font=('Segoe UI', 8), wraplength=220, justify='left').pack(anchor='w')

    def hide(self, e=None):
        if self.tw: self.tw.destroy(); self.tw = None


class App:
    def __init__(self, root):
        self.root = root
        try: self.s = json.loads(SETTINGS.read_text())
        except Exception: self.s = {}
        self.hot = self.s.get('hot', {'rec': 'Key.f9', 'play': 'Key.f10', 'stop': 'Key.f11'})
        self.events = []; self.recording = False; self.playing = False; self.stop_flag = threading.Event()
        self.speed_i = 0; self.pick = False; self.remap_wait = None; self.remap_armed = False; self.held_hot = set()
        self.kb = keyboard.Controller(); self.ms = mouse.Controller(); self.ui = queue.Queue()
        log.info('=== %s start', APP)
        self.folder_icon()
        Tip.blocked = staticmethod(lambda: self.recording or self.pick)
        self.build(); self.pump(); self.blink_on = False; self.blink()
        # A callback that raises stops pynput's listener for good, so every callback is wrapped (errors go to the log).
        def safe(fn):
            def w(*a):
                try: fn(*a)
                except Exception: log.exception('in %s', fn.__name__)
            return w
        self.kw = {'kl': dict(on_press=safe(self.k_down), on_release=safe(self.k_up)),
                   'ml': dict(on_move=safe(self.m_move), on_click=safe(self.m_click), on_scroll=safe(self.m_scroll))}
        self.kl = keyboard.Listener(**self.kw['kl']); self.kl.daemon = True; self.kl.start()
        self.ml = mouse.Listener(**self.kw['ml']); self.ml.daemon = True; self.ml.start()
        log.info('log folder %s | hotkeys %s', HERE, self.hot)
        self.root.after(2000, self.watch)

    def watch(self):
        """Restarts a hook listener if it ever stops."""
        for name in ('kl', 'ml'):
            l = getattr(self, name)
            if not l.is_alive():
                log.error('%s listener stopped; restarting', name)
                cls = keyboard.Listener if name == 'kl' else mouse.Listener
                n = cls(**self.kw[name]); n.daemon = True; n.start(); setattr(self, name, n)
        self.root.after(2000, self.watch)

    def folder_icon(self):
        """Gives the app's folder the app's icon (desktop.ini + folder attributes), once."""
        if not getattr(sys, 'frozen', False): return
        try:
            d = Path(sys.executable).parent; ini = d / 'desktop.ini'
            if ini.exists(): return
            ini.write_text(f'[.ShellClassInfo]\r\nIconResource={Path(sys.executable).name},0\r\n', encoding='utf-16')
            k = ctypes.windll.kernel32
            k.SetFileAttributesW(str(ini), 0x2 | 0x4)                       # hidden + system
            k.SetFileAttributesW(str(d), k.GetFileAttributesW(str(d)) | 0x1)  # read-only flag tells Explorer to use desktop.ini
            log.info('folder icon set for %s', d)
        except Exception:
            log.exception('folder icon')

    # ---------- overlay ----------
    def build(self):
        r = self.root; r.title(APP); r.overrideredirect(True); r.attributes('-topmost', True); r.attributes('-alpha', 0.85)
        r.configure(bg='#202024'); r.geometry(self.s.get('pos', '+40+40'))
        top = tk.Frame(r, bg='#2c2c32'); top.pack(fill='x')
        bar = tk.Label(top, text='⠿ Action Mirror', bg='#2c2c32', fg='#ddd', font=('Segoe UI', 9, 'bold'), anchor='w', padx=6)
        bar.pack(side='left', fill='x', expand=True)
        bar.bind('<ButtonPress-1>', lambda e: setattr(self, 'drag', (e.x, e.y))); bar.bind('<B1-Motion>', self.move)
        self.title = bar
        x = tk.Button(top, text='✕', command=self.quit, bg='#2c2c32', fg='#ddd', bd=0); x.pack(side='right')
        Tip(x, 'Close')
        self.b_mode = tk.Button(top, command=self.switch_mode, bg='#2c2c32', fg='#7cc4ff', bd=0, font=('Segoe UI', 8)); self.b_mode.pack(side='right', padx=4)
        self.body = None; self.mode = self.s.get('mode', 'mirror'); self.build_body()

    def switch_mode(self):
        if self.recording or self.playing or self.pick: return
        self.save_settings()  # keep this mode's fields before switching
        self.mode = 'clicker' if self.mode == 'mirror' else 'mirror'; self.s['mode'] = self.mode; log.info('mode %s', self.mode)
        self.build_body()

    def build_body(self):
        if self.body: self.body.destroy()
        r = tk.Frame(self.root, bg='#202024'); r.pack(fill='both'); self.body = r
        B = dict(bg='#34343c', fg='white', activebackground='#4a4a55', bd=0, font=('Segoe UI', 9), width=9, pady=4)
        L = dict(bg='#202024', fg='#ccc', font=('Segoe UI', 9))
        def btn(text, cmd, tip, col, row=0, w=9):
            b = tk.Button(r, text=text, command=cmd, **{**B, 'width': 0, 'padx': 8}); b.grid(row=row, column=col, padx=2, pady=2, sticky='ew'); Tip(b, *tip); return b
        def entry(label, var, tip, col, row, w=6):
            l = tk.Label(r, text=label, **L); l.grid(row=row, column=col, sticky='e'); Tip(l, *tip)
            e = tk.Entry(r, textvariable=var, width=w); e.grid(row=row, column=col + 1, sticky='w'); Tip(e, *tip)
        self.rep = tk.StringVar(value=str(self.s.get('rep', 1))); self.inf = tk.BooleanVar(value=self.s.get('inf', False))
        self.off = tk.StringVar(value=str(self.s.get('off', 0)))
        self.b_mode.config(text='Auto clicker ▸' if self.mode == 'mirror' else '◂ Action Mirror')
        Tip(self.b_mode, 'Switch mode', 'Auto clicker clicks one spot over and over.' if self.mode == 'mirror' else 'Back to recording and replaying everything.')
        if self.mode == 'mirror':
            self.title.config(text='⠿ Action Mirror')
            self.b_rec = btn('', self.toggle_rec, ('Record', 'Records mouse moves, clicks, scrolls and keys. Press again to stop.'), 0)
            self.b_play = btn('', self.play, ('Play', 'Plays back the recording.'), 1)
            self.b_stop = btn('', self.stop, ('Stop', 'Stops playback.'), 2)
            self.b_speed = btn(f'x{SPEEDS[self.speed_i]}', self.speed, ('Speed', 'Click to change how fast it plays back.'), 3, w=4)
            btn('Remap', self.remap, ('Remap', 'Press this, then a button, then the new key for it.'), 4, w=6)
            fb = tk.Frame(r, bg='#202024'); fb.grid(row=1, column=0, columnspan=5, sticky='w', padx=4, pady=2)
            for row, (label, var, tip) in enumerate((('Offset (ms)', self.off, ('Offset', 'Random shift of up to this many ms on each click and key, and a few pixels on the mouse.')),
                                                    ('Repeat', self.rep, ('Repeat', 'How many times to play it.')))):
                l = tk.Label(fb, text=label, anchor='w', **L); l.grid(row=row, column=0, sticky='w', padx=(0, 6)); Tip(l, *tip)
                e = tk.Entry(fb, textvariable=var, width=8); e.grid(row=row, column=1, sticky='w', pady=1); Tip(e, *tip)
            c = tk.Checkbutton(fb, text='Infinite', variable=self.inf, selectcolor='#202024', activebackground='#202024', **L)
            c.grid(row=1, column=2, sticky='w', padx=6); Tip(c, 'Infinite', 'Keep going until you press Stop.')
            for col, (t, cmd, tip) in enumerate((('Save', self.save, ('Save', 'Name and save this recording.')), ('Load', self.load, ('Load', 'Open a saved recording.')))):
                b = tk.Button(fb, text=t, command=cmd, **{**B, 'width': 0, 'padx': 8}); b.grid(row=0, column=3 + col, padx=(12 if col == 0 else 2, 0)); Tip(b, *tip)
            irow = None
        else:
            self.title.config(text='⠿ Auto clicker')
            self.ivl = tk.StringVar(value=str(self.s.get('ivl', 100)))
            self.b_rec = btn('', self.toggle_rec, ('Record point', 'Your next mouse click sets the spot (and button) to click.'), 0)
            self.b_play = btn('', self.play, ('Play', 'Starts clicking.'), 1)
            self.b_stop = btn('', self.stop, ('Stop', 'Stops clicking.'), 2)
            btn('Remap', self.remap, ('Remap', 'Press this, then a button, then the new key for it.'), 3, w=6)
            # Fields in their own box so the labels get the room they need.
            fb = tk.Frame(r, bg='#202024'); fb.grid(row=1, column=0, columnspan=5, rowspan=2, sticky='w', padx=4, pady=2)
            for row, (label, var, tip) in enumerate((('ms between clicks', self.ivl, ('Interval', 'Milliseconds between clicks.')),
                                                    ('Offset (ms)', self.off, ('Offset', 'Random shift of up to this many ms on each click, and a few pixels.')),
                                                    ('Repeat', self.rep, ('Repeat', 'How many clicks.')))):
                l = tk.Label(fb, text=label, anchor='w', **L); l.grid(row=row, column=0, sticky='w', padx=(0, 6)); Tip(l, *tip)
                e = tk.Entry(fb, textvariable=var, width=8); e.grid(row=row, column=1, sticky='w', pady=1); Tip(e, *tip)
            c = tk.Checkbutton(fb, text='Infinite', variable=self.inf, selectcolor='#202024', activebackground='#202024', **L)
            c.grid(row=2, column=2, sticky='w', padx=6); Tip(c, 'Infinite', 'Keep going until you press Stop.')
            irow = None
        if irow is not None:
            c = tk.Checkbutton(r, text='Infinite', variable=self.inf, selectcolor='#202024', activebackground='#202024', **L)
            c.grid(row=irow, column=icol, sticky='w'); Tip(c, 'Infinite', 'Keep going until you press Stop.')
        self.status = tk.Label(r, text='Ready' if self.mode == 'mirror' else self.point_text(), anchor='w', wraplength=330, justify='left', **L)
        self.status.grid(row=3, column=0, columnspan=5, sticky='ew')
        self.labels()

    def blink(self):
        """Record flashes red while recording, Play flashes green while playing (slowly, every 0.6 s)."""
        self.blink_on = not self.blink_on
        try:
            rec = self.recording or self.pick
            self.b_rec.config(bg='#d02a3a' if rec and self.blink_on else ('#7a1f28' if rec else '#34343c'))
            self.b_play.config(bg='#21a64a' if self.playing and self.blink_on else ('#145c2a' if self.playing else '#34343c'))
        except tk.TclError: pass
        self.root.after(600, self.blink)

    def flash_stop(self):
        try:
            self.b_stop.config(bg='#d02a3a'); self.root.after(350, lambda: self.b_stop.config(bg='#34343c'))
        except tk.TclError: pass

    def point_text(self):
        p = self.s.get('point'); return f'Point: {p[0]}, {p[1]} ({p[2]})' if p else 'No point yet: press Record point'

    def labels(self):
        if self.mode == 'mirror':
            self.b_rec.config(text=('■ Stop rec' if self.recording else '● Record') + f'\n{key_label(self.hot["rec"])}')
        else:
            self.b_rec.config(text=('Click a spot…' if self.pick else '◎ Record point') + f'\n{key_label(self.hot["rec"])}')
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

    def say(self, t): self.ui.put(lambda: self.status.config(text=t))

    def pump(self):
        """Runs UI updates sent from the hook and playback threads (Tk may only be touched here)."""
        try:
            while True: self.ui.get_nowait()()
        except queue.Empty: pass
        except Exception: log.exception('ui update')
        self.root.after(30, self.pump)

    def save_settings(self):
        self.s.update(hot=self.hot, rep=self.rep.get(), inf=self.inf.get(), off=self.off.get())
        if getattr(self, 'mode', '') == 'clicker' and hasattr(self, 'ivl'): self.s['ivl'] = self.ivl.get()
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
            self.held_hot.add(kid); self.ui.put(self.labels); return
        if kid in self.hot.values():
            if kid in self.held_hot: return  # held down: ignore repeats
            self.held_hot.add(kid)
            act = next(a for a, v in self.hot.items() if v == kid); log.info('hotkey %s -> %s', kid, act)
            self.ui.put({'rec': self.toggle_rec, 'play': self.play, 'stop': self.stop}[act]); return
        self.rec(('k', kid, True))

    def k_up(self, k):
        kid = key_id(k)
        if kid in self.held_hot: self.held_hot.discard(kid); return
        if kid in self.hot.values(): return
        self.rec(('k', kid, False))

    def remap(self):
        if self.recording or self.playing or self.pick: return
        self.remap_armed = True; self.say('Remap: click Record, Play or Stop')

    def armed(self, which):
        if self.remap_armed:
            self.remap_armed = False; self.remap_wait = which; self.say(f'Press a key for {which}…'); return True
        return False

    # ---------- recording ----------
    def rec(self, ev):
        if self.recording: self.events.append((time.perf_counter() - self.t0, *ev))

    def m_move(self, x, y): self.rec(('m', x, y))
    def m_click(self, x, y, b, p):
        if self.pick and p:
            self.pick = False; self.s['point'] = [x, y, b.name]; log.info('clicker point %s,%s %s', x, y, b.name)
            self.ui.put(lambda: (self.click_through(False), self.save_settings(), self.labels(), self.say(self.point_text())))
            return
        self.rec(('c', x, y, b.name, p))
    def m_scroll(self, x, y, dx, dy): self.rec(('s', x, y, dx, dy))

    def toggle_rec(self):
        if self.armed('rec') or self.playing: return
        if self.mode == 'clicker':
            self.pick = not self.pick; self.click_through(self.pick); self.labels()
            return self.say('Click the spot to auto-click…' if self.pick else self.point_text())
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
        if self.mode == 'clicker': return self.play_clicker()
        if not self.events: return self.say('Nothing recorded')
        try:
            reps = 0 if self.inf.get() else max(1, int(self.rep.get()))
            off = max(0.0, float(self.off.get() or 0)) / 1000
        except ValueError:
            return self.say('Repeat and offset must be numbers')
        self.save_settings(); self.stop_flag.clear(); self.playing = True
        threading.Thread(target=self.run, args=(reps, SPEEDS[self.speed_i], off), name='play', daemon=True).start()

    def play_clicker(self):
        p = self.s.get('point')
        if not p: return self.say('Press Record point first')
        try:
            reps = 0 if self.inf.get() else max(1, int(self.rep.get()))
            off = max(0.0, float(self.off.get() or 0)) / 1000; ivl = max(1.0, float(self.ivl.get() or 0)) / 1000
        except ValueError:
            return self.say('Fields must be numbers')
        self.save_settings(); self.stop_flag.clear(); self.playing = True
        threading.Thread(target=self.run_clicker, args=(p, reps, ivl, off), name='clicker', daemon=True).start()

    def run_clicker(self, p, reps, ivl, off):
        log.info('clicker: %s reps=%s every %.0fms offset %.0fms', p, reps or 'inf', ivl * 1000, off * 1000)
        b = getattr(mouse.Button, p[2]); n = 0; jx = PIXEL_JITTER if off > 0 else 0; t = time.perf_counter()
        try:
            while not self.stop_flag.is_set() and (reps == 0 or n < reps):
                self.wait_until(t + (random.uniform(-off, off) if off else 0))
                if self.stop_flag.is_set(): break
                self.ms.position = (p[0] + random.randint(-jx, jx), p[1] + random.randint(-jx, jx))
                self.ms.press(b); self.ms.release(b); n += 1
                if n % 10 == 0 or n == reps: self.say(f'Clicked {n}/{reps or "∞"}')
                t += ivl
        except Exception:
            log.exception('clicker failed')
        finally:
            self.ms.release(b); self.playing = False; log.info('clicker end: %d clicks', n); self.say(f'Stopped after {n} clicks')

    def stop(self):
        if self.armed('stop'): return
        self.flash_stop()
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
    root = tk.Tk()
    # Any error in a button or key handler goes to the log (and a message), instead of vanishing.
    root.report_callback_exception = lambda t, v, tb: (log.critical('UI error %s', ''.join(traceback.format_exception(t, v, tb))),
                                                        messagebox.showerror(APP, f'Something went wrong: {v}\nThe log is action_mirror.log next to the app.'))
    try: App(root)
    except Exception:
        log.critical('startup failed %s', traceback.format_exc()); messagebox.showerror(APP, traceback.format_exc()); raise
    root.mainloop()
