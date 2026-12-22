"""Whisper subtitles: writes subtitles from what is said in a video, for when the site has none to grab.

Uses whisper.cpp (MIT) with OpenAI's Whisper large-v3 models (MIT). "Same language" writes down what is
said; "English" translates it (Japanese speech, English subtitles). The model is downloaded the first
time (see packs.py). On a PC with an NVIDIA card the NVIDIA build is used; if that can't start, or on
any other PC, the bundled processor build does the job, only slower. Silence is skipped (Silero VAD),
which also stops Whisper inventing lines over music.
"""
import os
import re
import subprocess
import threading
import time
from pathlib import Path

import applog
import core
import packs

lg = applog.get('whisper')

MODES = ('same', 'english')


class WhisperError(Exception):
    pass


def bundled_dir() -> Path:
    return core.resource_dir() / 'whisper'


def available() -> str | None:
    if not (bundled_dir() / 'whisper-cli.exe').is_file() and os.name == 'nt':
        return 'Whisper\'s files are missing from this copy of the app.'
    return None


def model_pack(mode: str) -> str:
    forced = os.environ.get('BASILISK_WHISPER_MODEL')
    if forced:
        return 'whisper-' + forced
    return 'whisper-large' if mode == 'english' else 'whisper-turbo'   # turbo can't translate


def needed(mode: str) -> list[str]:
    """The one-time downloads this mode needs on this PC."""
    return [model_pack(mode)] + (['whisper-cuda'] if packs.has_nvidia() else [])


def _engines() -> list[tuple[str, Path]]:
    found = []
    if packs.has_nvidia() and packs.have('whisper-cuda'):
        found.append(('the graphics card', packs.folder('whisper-cuda') / 'whisper-cli.exe'))
    found.append(('the processor', bundled_dir() / 'whisper-cli.exe'))
    return found


def _run(exe: Path, args: list[str], report, cancelled, log_path: Path) -> tuple[int, str]:
    """Runs whisper-cli, following its progress lines. Returns (exit code, detected language or '')."""
    lang = ['']
    env = {**os.environ}
    proc = subprocess.Popen([str(exe), *args], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                            creationflags=core.NO_WINDOW, cwd=str(exe.parent), env=env)

    def pump():
        with open(log_path, 'ab') as log:
            for raw in proc.stderr:
                log.write(raw)
                line = raw.decode('utf-8', 'replace')
                m = re.search(r'progress\s*=\s*(\d+)%', line)
                if m:
                    report(float(m.group(1)))
                m = re.search(r'auto-detected language:\s*([a-z]{2,3})', line)
                if m:
                    lang[0] = m.group(1)
    t = threading.Thread(target=pump, daemon=True)
    t.start()
    try:
        while proc.poll() is None:
            if cancelled():
                raise core.Cancelled()
            time.sleep(0.2)
    except BaseException:
        try:
            proc.kill()
            proc.wait(timeout=20)
        except Exception:  # noqa: BLE001
            pass
        raise
    t.join(timeout=10)
    return proc.returncode, lang[0]


def cues(srt: Path) -> int:
    try:
        return len(re.findall(r'\d\d:\d\d:\d\d,\d{3} --> ', srt.read_text('utf-8', 'replace')))
    except OSError:
        return 0


def make(src: str, mode: str, tmp: Path, report, cancelled) -> dict | None:
    """Writes subtitles for src. Returns {'file', 'lang', 'name', 'device', 'cues'}, or None when nothing
    was said. report(percent, sentence). Raises WhisperError or core.Cancelled."""
    reason = available()
    if reason:
        raise WhisperError(reason)
    tmp.mkdir(parents=True, exist_ok=True)
    model = packs.path(model_pack(mode))
    if not model.is_file():
        raise WhisperError('The Whisper model isn\'t downloaded.')
    wav = tmp / 'speech.wav'
    report(0.0, 'Whisper subtitles: pulling the sound out of the video.')
    try:
        r = core.run([core.tool('ffmpeg'), '-v', 'error', '-nostdin', '-y', '-i', src, '-vn', '-map', '0:a:0',
                      '-ar', '16000', '-ac', '1', '-c:a', 'pcm_s16le', str(wav)], 1800)
    except subprocess.TimeoutExpired:
        raise WhisperError('Pulling the sound out of the video took more than half an hour, so it was stopped.') from None
    said = (r.stderr or '').strip()
    if r.returncode != 0 and 'matches no streams' not in said:
        lg.error('whisper: ffmpeg couldn\'t read the sound: %s', said[-1500:])
        last = said.splitlines()[-1].split(': ', 1)[-1].strip()[:200] if said else ''   # (the last line, without the file's path)
        raise WhisperError(f'The sound couldn\'t be read from this video ({last or f"ffmpeg exit code {r.returncode}"}).')
    if r.returncode != 0 or not wav.is_file() or wav.stat().st_size < 16000:
        raise WhisperError('This video has no sound to write subtitles from.')
    base = tmp / 'subs'
    srt = Path(str(base) + '.srt')
    threads = str(max(1, min(8, (os.cpu_count() or 4) - 1)))
    common = ['-m', str(model), '-f', str(wav), '-l', 'auto', '-osrt', '-of', str(base), '-pp', '-t', threads,
              '-mc', '0', '-sns'] + (['-tr'] if mode == 'english' else [])
    vad = bundled_dir() / 'ggml-silero-v6.2.0.bin'
    careful = ['--vad', '-vm', str(vad)] if vad.is_file() else []
    doing = 'translating the speech into English' if mode == 'english' else 'writing down what is said'
    log_path = tmp / 'whisper.log'
    rc, lang, device = 1, '', ''
    attempts = [(dev, exe, extra) for dev, exe in _engines() for extra in ([careful, []] if careful else [[]])]
    for device, exe, extra in attempts:
        if not exe.is_file():
            continue
        srt.unlink(missing_ok=True)
        lg.info('whisper on %s: %s %s', device, exe, ' '.join(common + extra))

        def rep(pct, device=device):
            report(min(99.9, pct), f'Whisper subtitles: {doing} on {device}.')
        rep(0.0)
        try:
            rc, lang = _run(exe, common + extra, rep, cancelled, log_path)
        except OSError as e:
            lg.warning('whisper on %s could not start: %s', device, e)
            rc = 1
        if rc == 0 and srt.is_file():
            break
        lg.warning('whisper on %s failed (code %s): %s', device, rc,
                   log_path.read_text('utf-8', 'replace')[-800:] if log_path.exists() else '')
    else:
        raise WhisperError('Whisper couldn\'t process this video.')
    wav.unlink(missing_ok=True)
    n = cues(srt)
    lg.info('whisper wrote %d subtitle lines (spoken language: %s)', n, lang or '?')
    if not n:
        return None
    out_lang = 'en' if mode == 'english' else (lang or 'und')
    name = 'English (Whisper translation)' if mode == 'english' else f'{core.lang_name(out_lang)} (Whisper)'
    report(100.0, f'Whisper subtitles: {n:,} line{"" if n == 1 else "s"} written.')
    return {'file': str(srt), 'lang': out_lang, 'name': name, 'device': device, 'cues': n, 'spoken': lang}
