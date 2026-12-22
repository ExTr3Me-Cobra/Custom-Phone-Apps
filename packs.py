"""One-time downloads for the AI tools that are too big to ship inside the installer.

Everything lands in %LOCALAPPDATA%\\Basilisk 7\\packs (not Program Files: no administrator rights needed,
and updating the app keeps it). Nothing is fetched until a feature that needs it is first used:

  * the GPU pack: its own copy of Python with PyTorch (about 4.5 GB unpacked), installed by the bundled
    `uv` tool. Fortuna and Split vocals run in it.
  * model files (Fortuna, the vocal splitter, Whisper), each checked against a known SHA-256.
  * the NVIDIA build of whisper.cpp, only on a PC with an NVIDIA card.

Downloads resume where they stopped, report exact progress, and a file is only used once its checksum
matches.
"""
import hashlib
import json
import os
import shutil
import subprocess
import threading
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

import applog
import core

lg = applog.get('packs')

FORTUNA_REPO = 'https://raw.githubusercontent.com/HolyWu/vs-gmfss_fortuna/f4f990a456678942beb7bcbca3fd5645d139ebe4/vsgmfss_fortuna/models/'
WHISPER_REPO = 'https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/'
WHISPER_BIN = 'https://github.com/ggml-org/whisper.cpp/releases/download/b5907/'

# Every file below is also kept in a release of the app's own repository (the "mirror workflow" copies
# them there and checks each against its checksum). The app asks there first, so a download doesn't
# depend on the original site staying up; the checksum is checked wherever the file came from.
MIRROR = 'https://github.com/ExTr3Me-Cobra/Custom-Phone-Apps/releases/download/basilisk-models/'


def mirror_name(file: str, sha256: str) -> str:
    return f'{sha256[:16]}-{file}'


def mirror_url(file: str, sha256: str) -> str | None:
    return None if os.environ.get('BASILISK_NO_MIRROR') else MIRROR + mirror_name(file, sha256)


# name: folder, [(file, url, bytes, sha256)]
FILES = {
    'fortuna': ('fortuna', [
        ('flownet.pkl', FORTUNA_REPO + 'flownet.pkl', 18916681, '31fa34960d6326f231c35db9070728419dbad78b463567601dfb6b34049789ef'),
        ('rife.pkl', FORTUNA_REPO + 'rife.pkl', 21261539, 'a222360fa1b3e794d2d5236a3b8513f4c9c09960b0742733546888930f383e56'),
        ('feat_union.pkl', FORTUNA_REPO + 'feat_union.pkl', 3259059, '3de9e046c68b8cdedaba7490c7b33d50bca69f4b2e8932b23b28836f5c2d81f9'),
        ('fusionnet_union.pkl', FORTUNA_REPO + 'fusionnet_union.pkl', 31423429, '6098e143f239aedcac854267df251ff6945a10d8ca14e0b1ac9afe5f51c36474'),
        ('metric_union.pkl', FORTUNA_REPO + 'metric_union.pkl', 484523, 'b4fe92d9fb0d18cca98989f28733a45b9fbf0c3a23e1a9d8a19f4df42680e519'),
    ]),
    'vocals': ('vocals', [
        ('MelBandRoformer.ckpt', 'https://huggingface.co/KimberleyJSN/melbandroformer/resolve/main/MelBandRoformer.ckpt',
         913106900, '87201f4d31afb5bc79993230fc49446918425574db48c01c405e44f365c7559e'),
    ]),
    # Whisper large-v3 (the only size that translates well) and large-v3-turbo (faster, same language only)
    'whisper-large': ('whisper', [('ggml-large-v3-q5_0.bin', WHISPER_REPO + 'ggml-large-v3-q5_0.bin', 1081140203,
                                   'd75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1')]),
    'whisper-turbo': ('whisper', [('ggml-large-v3-turbo-q5_0.bin', WHISPER_REPO + 'ggml-large-v3-turbo-q5_0.bin', 574041195,
                                   '394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2')]),
    'whisper-tiny': ('whisper', [('ggml-tiny-q5_1.bin', WHISPER_REPO + 'ggml-tiny-q5_1.bin', 32152673,
                                  '818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7')]),
    # the AI upscalers: tiny models, run through spandrel in the GPU pack (both licensed CC BY-NC-SA 4.0)
    'up-live': ('upscale', [('2xLiveActionV1_SPAN.pth', 'https://raw.githubusercontent.com/jcj83429/upscaling/f73a3a02874360ec6ced18f8bdd8e43b5d7bba57/2xLiveActionV1_SPAN/2xLiveActionV1_SPAN_490000.pth',
                             8947821, '8b166c75831ea7f694d9058ee9c8df8148af8cc1d2b57e69e6581b15cab572f7')]),
    'up-anime': ('upscale', [('AnimeJaNai_HD_V3.zip', 'https://github.com/the-database/mpv-upscale-2x_animejanai/releases/download/3.0.0/2x_AnimeJaNai_HD_V3_ModelsOnly.zip',
                              24674026, '50eefb2b657a19934f33ca002ab8f701b5c960566bd54b23f658bdeb19d7788f')]),
    'whisper-cuda': ('whisper-cuda', [('whisper-cuda.zip', WHISPER_BIN + 'whisper-bin-win-cuda-12.4.0-x64.zip', 735571214,
                                       '34f872ce724ca1ff0a4afca481853e5ee74250f8cb22153e499f953562846039')]),
}
# downloads that are zips: the files kept out of each (everything else in the zip is dropped)
UNPACK = {'up-anime': ['2x_AnimeJaNai_HD_V3_Compact.pth', '2x_AnimeJaNai_SD_V1beta34_Compact.pth']}
NAMES = {'up-live': 'the live-action upscaler model', 'up-anime': 'the anime upscaler model', 'fortuna': 'the Fortuna model', 'vocals': 'the vocal-splitting model', 'whisper-large': 'the Whisper model',
         'whisper-turbo': 'the Whisper model', 'whisper-tiny': 'the Whisper model',
         'whisper-cuda': 'Whisper\'s NVIDIA engine', 'torch': 'the GPU pack'}

TORCH = '2.7.1'
# (the newest versions that support the pack's Python 3.11 are picked when it's installed)
TORCHVISION = '0.22.1'
PACK = 2                    # goes up when the list of libraries changes, so an older pack is brought up to date
TORCH_EXTRAS = ['spandrel==0.4.2', 'einops>=0.8', 'rotary-embedding-torch==0.6.5', 'beartype>=0.18', 'librosa>=0.10', 'packaging']
TORCH_SIZE = {'cu118': 4_700_000_000, 'cpu': 1_000_000_000}    # roughly what lands on disk, for the progress bar


class PackError(Exception):
    pass


def root() -> Path:
    base = os.environ.get('LOCALAPPDATA') or os.path.join(os.path.expanduser('~'), '.cache')
    p = Path(base) / core.APP / 'packs'
    p.mkdir(parents=True, exist_ok=True)
    return p


def folder(name: str) -> Path:
    return root() / FILES[name][0]


def path(name: str, file: str | None = None) -> Path:
    d, files = FILES[name]
    return root() / d / (file or files[0][0])


# ---------------------------------------------------------------- model files

def _marker(p: Path) -> Path:
    return p.with_name(p.name + '.ok')


def have(name: str) -> bool:
    if name == 'torch':
        return torch_ready()
    if name == 'whisper-cuda':
        return (folder(name) / 'whisper-cli.exe').is_file() and _marker(folder(name) / 'whisper-cli.exe').is_file()
    if name in UNPACK:
        return all((folder(name) / f).is_file() and _marker(folder(name) / f).is_file() for f in UNPACK[name])
    return all(_marker(path(name, f)).is_file() and path(name, f).is_file() for f, *_ in FILES[name][1])


def missing_bytes(names) -> int:
    """How much would have to be downloaded before these can be used."""
    total = 0
    for name in names:
        if have(name):
            continue
        if name == 'torch':
            total += 2_900_000_000 if torch_index() == 'cu118' else 300_000_000
        else:
            total += sum(size for *_x, size, _sha in FILES[name][1])
    return total


def fetch(origin: str, dest: Path, size: int, sha256: str, report, cancelled, what: str, mirror: bool = True):
    """Downloads url to dest, resuming a partial file, and checks it. report(bytes done, bytes total, speed)."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_name(dest.name + '.part')
    last_error = None
    mine = mirror_url(dest.name, sha256) if mirror else None   # the owner's own copy first, then where the file came from
    for attempt in range(8):
        url = mine if mine and attempt < 2 else origin
        if cancelled():
            raise core.Cancelled()
        done = part.stat().st_size if part.exists() else 0
        if done > size:
            part.unlink()
            done = 0
        try:
            if done < size:
                req = urllib.request.Request(url, headers={'User-Agent': 'Basilisk7', **({'Range': f'bytes={done}-'} if done else {})})
                with urllib.request.urlopen(req, timeout=60) as r:
                    if done and r.status != 206:      # the server ignored the resume request: start over
                        done = 0
                    started, got = time.monotonic(), 0
                    with open(part, 'ab' if done else 'wb') as f:
                        while True:
                            if cancelled():
                                raise core.Cancelled()
                            block = r.read(1 << 18)
                            if not block:
                                break
                            f.write(block)
                            done += len(block)
                            got += len(block)
                            report(done, size, got / max(0.5, time.monotonic() - started))
            if done != size:
                raise PackError(f'the download stopped at {done:,} of {size:,} bytes')
            report(size, size, 0)
            h = hashlib.sha256()
            with open(part, 'rb') as f:
                for block in iter(lambda: f.read(1 << 20), b''):
                    h.update(block)
            if h.hexdigest() != sha256:
                part.unlink()
                raise PackError('the downloaded file didn\'t match its checksum')
            os.replace(part, dest)
            return
        except core.Cancelled:
            raise
        except (OSError, urllib.error.URLError, PackError) as e:
            lg.warning('download of %s failed (try %d): %s', url, attempt + 1, e)
            if url == mine and isinstance(e, urllib.error.HTTPError) and e.code in (403, 404, 410):
                mine = None                    # not in the owner's copy (yet): straight to the original
                continue
            last_error = e
            time.sleep(min(20, 2 * (attempt + 1)))
    raise PackError(f'{what[0].upper() + what[1:]} couldn\'t be downloaded ({last_error}). Check the internet connection and try again.')


_one_at_a_time = threading.RLock()


def ensure(name: str, report, cancelled):
    """Makes sure a set of files is on disk. report(percent, sentence). One download at a time: a job that
    needs a file the start-up download is already fetching waits for it instead of fetching it twice."""
    waited = False
    while not _one_at_a_time.acquire(timeout=0.5):   # (in steps, so a Cancel while waiting is heard)
        if cancelled():
            raise core.Cancelled()
        if not waited:
            report(0.0, 'Waiting for another one-time download to finish.')
            waited = True
    try:
        return _ensure(name, report, cancelled)
    finally:
        _one_at_a_time.release()


def everything() -> list:
    """Every one-time download this PC can use, in the order they're fetched."""
    import whisper
    names = ['torch', 'up-live', 'up-anime', 'fortuna', 'vocals']
    for mode in ('same', 'english'):
        names += [n for n in whisper.needed(mode) if n not in names]
    return names


def _ensure(name: str, report, cancelled):
    if name == 'torch':
        return ensure_torch(report, cancelled)
    if have(name):
        return
    what = NAMES[name]
    files = FILES[name][1]
    total = sum(size for *_x, size, _sha in files)
    free = shutil.disk_usage(str(root())).free
    if free < total * (2.2 if name == 'whisper-cuda' else 1.1) + 500_000_000:
        raise PackError(f'There isn\'t enough free disk space to download {what} ({core.human_size(total)}).')
    before = 0
    for file, url, size, sha in files:
        dest = path(name, file)
        if not (dest.is_file() and _marker(dest).is_file()):
            def rep(done, _size, speed, before=before):
                at = before + done
                rate = f' at {core.human_size(speed)} a second' if speed > 0 else ''
                report(min(99.9, 100.0 * at / total),
                       f'One-time download of {what}: {core.human_size(at)} of {core.human_size(total)}{rate}.')
            lg.info('downloading %s', url)
            fetch(url, dest, size, sha, rep, cancelled, what)
            if name != 'whisper-cuda' and name not in UNPACK:
                _marker(dest).write_text('ok', 'utf-8')
        before += size
    if name == 'whisper-cuda':
        report(99.9, 'Unpacking Whisper\'s NVIDIA engine.')
        _unpack_whisper(path(name), folder(name))
    if name in UNPACK:
        with zipfile.ZipFile(path(name)) as z:
            members = {Path(i.filename).name: i for i in z.infolist() if not i.is_dir()}
            for f in UNPACK[name]:
                if f not in members:
                    raise PackError(f'{what[0].upper() + what[1:]} wasn\'t in the download.')
                with z.open(members[f]) as src, open(folder(name) / f, 'wb') as out:
                    shutil.copyfileobj(src, out, 1 << 20)
                _marker(folder(name) / f).write_text('ok', 'utf-8')
        path(name).unlink(missing_ok=True)
    report(100.0, f'{what[0].upper() + what[1:]} is ready.')


def _unpack_whisper(zip_path: Path, dest: Path):
    """Keeps only what whisper-cli needs out of the release zip (it also carries tests and other tools)."""
    skip = ('sdl2', 'llama', 'parakeet', 'test', 'bench', 'main.exe', 'stream', 'command', 'talk', 'server', 'lsp', 'quantize', 'vad-speech')
    with zipfile.ZipFile(zip_path) as z:
        for info in z.infolist():
            name = Path(info.filename).name
            low = name.lower()
            if info.is_dir() or not low.endswith(('.dll', '.exe')) or (any(k in low for k in skip) and low != 'whisper-cli.exe'):
                continue
            with z.open(info) as src, open(dest / name, 'wb') as out:
                shutil.copyfileobj(src, out, 1 << 20)
    if not (dest / 'whisper-cli.exe').is_file():
        raise PackError('Whisper\'s NVIDIA engine wasn\'t in the download.')
    _marker(dest / 'whisper-cli.exe').write_text('ok', 'utf-8')
    try:
        zip_path.unlink()
    except OSError:
        pass


# ---------------------------------------------------------------- the GPU pack (Python + PyTorch)

def pack_manifest_name(index: str) -> str:
    return f'gpu-pack-{PACK}-{index}.json'


def join_parts(parts: list, dest: Path, sha256: str):
    """Puts a file that was stored in pieces back together (a release file can't be over 2 GB) and checks it."""
    h = hashlib.sha256()
    if len(parts) == 1:                 # one piece is the whole file: check it and rename it, no second copy
        with open(parts[0], 'rb') as f:
            for block in iter(lambda: f.read(1 << 20), b''):
                h.update(block)
        if h.hexdigest() != sha256:
            Path(parts[0]).unlink(missing_ok=True)
            raise PackError(f'{dest.name} didn\'t match its checksum')
        os.replace(parts[0], dest)
        return
    tmp = dest.with_name(dest.name + '.joining')
    with open(tmp, 'wb') as out:
        for part in parts:
            with open(part, 'rb') as f:
                for block in iter(lambda: f.read(1 << 20), b''):
                    out.write(block)
                    h.update(block)
    if h.hexdigest() != sha256:
        tmp.unlink()
        raise PackError(f'{dest.name} didn\'t match its checksum after its pieces were joined')
    os.replace(tmp, dest)
    for part in parts:
        Path(part).unlink(missing_ok=True)


def _torch_from_mirror(d: Path, index: str, uv: str, py: str, step, report, cancelled):
    """Installs the GPU pack from the copy kept in the app's own repository: Python itself and every
    library as files, listed (with checksums) in a manifest there. Nothing else on the internet is asked."""
    if os.environ.get('BASILISK_NO_MIRROR'):
        raise PackError('the mirror is switched off')
    req = urllib.request.Request(MIRROR + pack_manifest_name(index), headers={'User-Agent': 'Basilisk7'})
    with urllib.request.urlopen(req, timeout=60) as r:
        doc = json.loads(r.read(4 << 20).decode('utf-8'))
    files = doc['files']
    if doc.get('pack') != PACK or doc.get('index') != index or not files:
        raise PackError('the list of files there is for a different pack')
    total, done = sum(f['size'] for f in files), 0
    dl = d / 'files'
    dl.mkdir(parents=True, exist_ok=True)
    for f in files:
        name = os.path.basename(f['name'])
        dest = dl / name
        if not (dest.is_file() and dest.stat().st_size == f['size']):
            parts, before = [], done
            for i, part in enumerate(f['parts']):
                pfile = dl / (f'{name}.{i + 1}' if len(f['parts']) > 1 else f'{name}.whole')
                if not (pfile.is_file() and pfile.stat().st_size == part['size']):
                    def rep(got, _size, speed, before=before):
                        rate = f' at {core.human_size(speed)} a second' if speed > 0 else ''
                        report(80.0 * (before + got) / total, 'One-time download of the GPU pack: '
                               f'{core.human_size(before + got)} of {core.human_size(total)}{rate}.')
                    fetch(MIRROR + part['asset'], pfile, part['size'], part['sha256'], rep, cancelled, 'the GPU pack', mirror=False)
                before += part['size']
                parts.append(pfile)
            join_parts(parts, dest, f['sha256'])
        done += f['size']
    report(80.0, 'One-time setup of the GPU pack: unpacking its own copy of Python.')
    home = d / 'py'
    shutil.rmtree(home, ignore_errors=True)
    zname = next(os.path.basename(f['name']) for f in files if f.get('kind') == 'python')
    with zipfile.ZipFile(dl / zname) as z:
        for info in z.infolist():
            target = (home / info.filename).resolve()
            if home.resolve() not in target.parents and target != home.resolve():
                raise PackError('the Python archive has a file outside its folder')
        z.extractall(home)
    exe = next((p for p in [home / 'python.exe', *home.glob('*/python.exe')] if p.is_file()), None)
    if not exe:
        raise PackError('Python wasn\'t in its archive')
    wheels = dl / 'wheels'
    shutil.rmtree(wheels, ignore_errors=True)
    wheels.mkdir()
    for f in files:
        if f.get('kind') == 'wheel':
            os.replace(dl / os.path.basename(f['name']), wheels / os.path.basename(f['name']))
    try:
        step([uv, 'venv', '--offline', '--python', str(exe), str(d / 'env')], 80, 81, 'One-time setup of the GPU pack: setting up Python')
        step([uv, 'pip', 'install', '--python', py, '--offline', '--no-index', '--find-links', str(wheels), *doc['install']],
             81, 97, 'One-time setup of the GPU pack: unpacking PyTorch and the other libraries', d / 'env', TORCH_SIZE.get(index, TORCH_SIZE['cu118']))
    except BaseException:
        for w in wheels.iterdir():          # keep what was downloaded, so a second try doesn't fetch it again
            os.replace(w, dl / w.name)
        raise
    shutil.rmtree(dl, ignore_errors=True)   # 3 GB of installers that have done their job


def torch_index() -> str:
    """cu118: PyTorch for NVIDIA cards (works with drivers from 2022 on). The build machine uses 'cpu'."""
    return os.environ.get('BASILISK_PACK_INDEX') or 'cu118'


def torch_dir() -> Path:
    return root() / 'gpu'


def python() -> str:
    d = torch_dir() / 'env'
    return str(d / 'Scripts' / 'python.exe' if os.name == 'nt' else d / 'bin' / 'python')


def torch_ready() -> bool:
    try:
        doc = json.loads((torch_dir() / 'ok.json').read_text('utf-8'))
    except (OSError, ValueError):
        return False
    return doc.get('torch') == TORCH and doc.get('index') == torch_index() and doc.get('pack') == PACK \
        and os.path.isfile(python())


def _tree_size(p: Path) -> int:
    total = 0
    for base, _dirs, files in os.walk(p):
        for f in files:
            try:
                total += os.lstat(os.path.join(base, f)).st_size
            except OSError:
                pass
    return total


def ensure_torch(report, cancelled):
    if torch_ready():
        return
    uv = core.tool('uv')
    if not os.path.isfile(uv) and not shutil.which('uv'):
        raise PackError('The installer for the GPU pack is missing from this copy of the app.')
    d = torch_dir()
    index = torch_index()
    expect = TORCH_SIZE.get(index, TORCH_SIZE['cu118'])
    # Room for the installers and what they unpack to, side by side (the installers go once it's done),
    # less whatever an earlier try already downloaded.
    need = int(expect * 1.9) - (_tree_size(d / 'files') if (d / 'files').is_dir() else 0)
    if shutil.disk_usage(str(root())).free < need:
        raise PackError(f'The GPU pack needs about {core.human_size(need)} of free disk space to set itself up '
                        f'(about {core.human_size(expect)} once it\'s done).')
    shutil.rmtree(d / 'env', ignore_errors=True)
    d.mkdir(parents=True, exist_ok=True)
    cache, pythons = d / 'cache', d / 'python'
    env = {**os.environ, 'UV_CACHE_DIR': str(cache), 'UV_PYTHON_INSTALL_DIR': str(pythons), 'UV_NO_PROGRESS': '1',
           'UV_PYTHON_PREFERENCE': 'only-managed', 'UV_LINK_MODE': 'hardlink', 'UV_HTTP_TIMEOUT': '120',
           'UV_NO_CONFIG': '1', 'PYTHONDONTWRITEBYTECODE': '1'}
    for k in ('VIRTUAL_ENV', 'PYTHONHOME', 'PYTHONPATH', 'UV_INDEX_URL', 'UV_EXTRA_INDEX_URL', 'PIP_INDEX_URL'):
        env.pop(k, None)
    log = d / 'install.log'
    state = {'pct': 0.0}

    def step(cmd, lo, hi, sentence, measure=None, expected=1):
        lg.info('gpu pack: %s', ' '.join(cmd))
        with open(log, 'ab') as out:
            out.write(('\n$ ' + ' '.join(cmd) + '\n').encode())
            out.flush()
            proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=out, stderr=out, env=env, creationflags=core.NO_WINDOW)
            base = _tree_size(measure) if measure else 0
            ticks = 0
            try:
                while proc.poll() is None:
                    if cancelled():
                        raise core.Cancelled()
                    if measure and ticks % 4 == 0:   # (adding up thousands of files every second costs a core)
                        got = max(0, _tree_size(measure) - base)
                        state['pct'] = max(state['pct'], lo + (hi - lo) * min(0.99, got / expected))
                        report(state['pct'], f'{sentence}: {core.human_size(got)} of about {core.human_size(expected)}.')
                    elif not measure:
                        report(state['pct'], sentence + '.')
                    ticks += 1
                    time.sleep(1.0)
            except BaseException:
                _kill_tree(proc)
                raise
        if proc.returncode != 0:
            tail = log.read_text('utf-8', 'replace').strip().splitlines()[-6:]
            lg.error('gpu pack step failed: %s', tail)
            raise PackError('The GPU pack couldn\'t be installed (' + ' '.join(tail)[-300:] + ').')
        state['pct'] = hi

    py = python()
    source = 'mirror'
    try:
        _torch_from_mirror(d, index, uv, py, step, report, cancelled)
    except core.Cancelled:
        raise
    except Exception as e:  # noqa: BLE001 - the owner's copy is the first choice, never the only one
        lg.warning('gpu pack: the copy in the app\'s own repository couldn\'t be used (%s): using the publishers\' servers',
                   e, exc_info=not isinstance(e, (PackError, OSError)))
        source = 'publishers'
        shutil.rmtree(d / 'env', ignore_errors=True)
        state['pct'] = 0.0
        step([uv, 'venv', '--python', '3.11', str(d / 'env')], 0, 4,
             'One-time setup of the GPU pack: fetching its own copy of Python', pythons, 45_000_000)
        step([uv, 'pip', 'install', '--python', py, f'torch=={TORCH}', f'torchvision=={TORCHVISION}', '--index-url', f'https://download.pytorch.org/whl/{index}'],
             4, 90, 'One-time setup of the GPU pack: downloading and unpacking PyTorch', cache, expect)
        step([uv, 'pip', 'install', '--python', py, *TORCH_EXTRAS], 90, 97,
             'One-time setup of the GPU pack: adding the audio and maths libraries', cache, 400_000_000)
    report(97.0, 'One-time setup of the GPU pack: checking that it works.')
    r = subprocess.run([py, '-I', '-c', 'import torch, torchvision, spandrel, einops, librosa, beartype, rotary_embedding_torch;'
                                        'print(torch.__version__, torch.cuda.is_available(),'
                                        ' torch.cuda.get_device_name(0) if torch.cuda.is_available() else "no NVIDIA card")'],
                       capture_output=True, text=True, encoding='utf-8', errors='replace', timeout=600,
                       creationflags=core.NO_WINDOW, env=env)
    if r.returncode != 0:
        lg.error('gpu pack check failed: %s', r.stderr[-1500:])
        raise PackError('The GPU pack was installed but doesn\'t start (' + r.stderr.strip()[-300:] + ').')
    lg.info('gpu pack ready: %s', r.stdout.strip())
    shutil.rmtree(cache, ignore_errors=True)       # the unpacked copies are in env now
    # Whatever the other way left behind: the mirror's Python and installers, or a fetched Python
    # from an earlier try at the publishers' servers.
    for stale in (('py', 'files') if source == 'publishers' else ('python',)):
        shutil.rmtree(d / stale, ignore_errors=True)
    (d / 'ok.json').write_text(json.dumps({'torch': TORCH, 'index': index, 'pack': PACK, 'source': source, 'check': r.stdout.strip()}), 'utf-8')
    report(100.0, 'The GPU pack is ready.')


def _kill_tree(proc):
    try:
        if os.name == 'nt':
            subprocess.run(['taskkill', '/F', '/T', '/PID', str(proc.pid)], capture_output=True,
                           creationflags=core.NO_WINDOW, timeout=30)
        else:
            proc.kill()
        proc.wait(timeout=30)
    except Exception:  # noqa: BLE001
        lg.debug('could not stop a helper cleanly', exc_info=True)


def has_nvidia() -> bool:
    if os.environ.get('BASILISK_NO_NVIDIA'):
        return False
    sysdir = Path(os.environ.get('SystemRoot') or r'C:\Windows') / 'System32'
    return os.name == 'nt' and any((sysdir / f).is_file() for f in ('nvcuda64.dll', 'nvcuda.dll', 'nvml.dll'))


def upscale_model(kind: str, height: int) -> str:
    """The model file for an upscaler. Anime below 720p gets AnimeJaNai's own model for SD sources (the HD
    one expects a clean HD picture and would sharpen an SD picture's flaws)."""
    if kind == 'anime':
        return str(folder('up-anime') / UNPACK['up-anime'][1 if 0 < (height or 0) < 720 else 0])
    return str(folder('up-live') / FILES['up-live'][1][0][0])


# ---------------------------------------------------------------- running a helper in the pack

def tool_script(name: str) -> str:
    return str(core.resource_dir() / 'aitools' / name)


def run_tool(script: str, cfg: dict, tmp: Path, on_progress, cancelled, idle: float = 900) -> dict:
    """Runs aitools/<script> under the pack's Python with cfg (it adds progress/result/tmp paths).
    on_progress(doc) gets each progress update. Returns the result document; raises PackError on failure."""
    tmp.mkdir(parents=True, exist_ok=True)
    cfg = {**cfg, 'progress': str(tmp / 'progress.json'), 'result': str(tmp / 'result.json'), 'tmp': str(tmp),
           'ffmpeg': core.tool('ffmpeg')}
    for stale in ('progress.json', 'result.json'):
        (tmp / stale).unlink(missing_ok=True)
    cfg_path = tmp / 'job.json'
    cfg_path.write_text(json.dumps(cfg), 'utf-8')
    env = {**os.environ, 'PYTHONDONTWRITEBYTECODE': '1', 'PYTHONIOENCODING': 'utf-8'}
    log_path = tmp / 'tool.log'
    with open(log_path, 'wb') as log:
        proc = subprocess.Popen([python(), '-I', tool_script(script), str(cfg_path)], stdin=subprocess.DEVNULL,
                                stdout=log, stderr=log, env=env, creationflags=core.NO_WINDOW)
        last, changed = None, time.monotonic()
        try:
            while proc.poll() is None:
                if cancelled():
                    raise core.Cancelled()
                try:
                    doc = json.loads((tmp / 'progress.json').read_text('utf-8'))
                except (OSError, ValueError):
                    doc = None
                if doc and doc != last:
                    last, changed = doc, time.monotonic()
                    on_progress(doc)
                elif time.monotonic() - changed > idle:
                    raise PackError('It stopped responding.')
                time.sleep(0.2)
        except BaseException:
            _kill_tree(proc)
            raise
    try:
        res = json.loads((tmp / 'result.json').read_text('utf-8'))
    except (OSError, ValueError):
        tail = log_path.read_text('utf-8', 'replace').strip().splitlines()[-1:]
        res = {'ok': False, 'error': f'it stopped unexpectedly (code {proc.returncode}) {" ".join(tail)[-300:]}'}
    if not res.get('ok'):
        lg.error('%s failed: %s\n%s', script, res.get('error'), log_path.read_text('utf-8', 'replace')[-3000:])
        raise PackError(res.get('error') or 'it failed')
    return res
