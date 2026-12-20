"""Copies the whole GPU pack into the 'basilisk-models' release of this repository, so the app can install
it without any other site: Python itself and every library, as files. Run on Windows by
.github/workflows/mirror-basilisk-models.yml, once for each kind of pack (cu118 for NVIDIA cards, cpu).

A release file can't be over 2 GB, so a bigger file (PyTorch) is stored in pieces that the app joins.
The set is installed here first, with the internet switched off, and the list the app reads is only
published once that worked.
"""
import hashlib
import json
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import packs  # noqa: E402

TAG = 'basilisk-models'
PIECE = 1_900_000_000


def run(*cmd, **kw):
    print('$', ' '.join(str(c) for c in cmd), flush=True)
    return subprocess.run([str(c) for c in cmd], check=True, **kw)


def sha_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            h.update(block)
    return h.hexdigest()


def assets() -> set:
    out = subprocess.run(['gh', 'release', 'view', TAG, '--json', 'assets'], check=True, capture_output=True, text=True).stdout
    return {a['name'] for a in json.loads(out)['assets']}


def python_zip(work: Path) -> Path:
    z = work / 'python-3.11-windows.zip'
    if not z.exists():
        home = work / 'python'
        run('uv', 'python', 'install', '3.11', '--install-dir', home)
        top = next(p for p in home.iterdir() if p.is_dir() and (p / 'python.exe').is_file())
        with zipfile.ZipFile(z, 'w', zipfile.ZIP_DEFLATED) as out:
            for f in sorted(top.rglob('*')):
                if f.is_file() and '__pycache__' not in f.parts:
                    out.write(f, f.relative_to(top).as_posix())
    return z


def main(index: str):
    manifest = packs.pack_manifest_name(index)
    have = assets()
    if manifest in have:
        print('already there:', manifest)
        return
    work = Path('pack-tmp').resolve()
    wheels = work / f'wheels-{index}'
    wheels.mkdir(parents=True, exist_ok=True)
    pins = [f'torch=={packs.TORCH}', f'torchvision=={packs.TORCHVISION}']
    run(sys.executable, '-m', 'pip', 'wheel', '--no-cache-dir', '-w', wheels,
        '--index-url', f'https://download.pytorch.org/whl/{index}', *pins)
    run(sys.executable, '-m', 'pip', 'wheel', '--no-cache-dir', '-w', wheels, '--find-links', wheels,
        f'torch=={packs.TORCH}+{index}', f'torchvision=={packs.TORCHVISION}+{index}', *packs.TORCH_EXTRAS)
    install = pins + list(packs.TORCH_EXTRAS)
    pyzip = python_zip(work)

    # prove the set is complete: unpack Python and install everything with the internet switched off
    test = work / f'test-{index}'
    shutil.rmtree(test, ignore_errors=True)
    with zipfile.ZipFile(pyzip) as z:
        z.extractall(test / 'py')
    env = test / 'env'
    run('uv', 'venv', '--offline', '--python', test / 'py' / 'python.exe', env)
    run('uv', 'pip', 'install', '--python', env / 'Scripts' / 'python.exe', '--offline', '--no-index', '--find-links', wheels, *install)
    run(env / 'Scripts' / 'python.exe', '-I', '-c',
        'import torch, torchvision, spandrel, einops, librosa, beartype, rotary_embedding_torch; print(torch.__version__)')
    shutil.rmtree(test, ignore_errors=True)

    up = work / 'upload'
    files = []
    for kind, f in [('python', pyzip)] + [('wheel', w) for w in sorted(wheels.glob('*.whl'))]:
        size, sha = f.stat().st_size, sha_of(f)
        parts = []
        count = max(1, -(-size // PIECE))
        with open(f, 'rb') as src:
            for i in range(count):
                asset = f'gp-{sha[:20]}' + (f'.{i + 1}' if count > 1 else '')
                shutil.rmtree(up, ignore_errors=True)
                up.mkdir()
                piece, h, left = up / asset, hashlib.sha256(), min(PIECE, size - i * PIECE)
                with open(piece, 'wb') as out:
                    while left:
                        block = src.read(min(1 << 20, left))
                        out.write(block)
                        h.update(block)
                        left -= len(block)
                parts.append({'asset': asset, 'size': piece.stat().st_size, 'sha256': h.hexdigest()})
                if asset not in have:
                    run('gh', 'release', 'upload', TAG, piece)
                    have.add(asset)
        files.append({'name': f.name, 'kind': kind, 'size': size, 'sha256': sha, 'parts': parts})
        print(f'{f.name}: {size:,} bytes in {count} piece(s)', flush=True)
    shutil.rmtree(up, ignore_errors=True)
    up.mkdir()
    doc = {'pack': packs.PACK, 'index': index, 'install': install, 'files': files}
    (up / manifest).write_text(json.dumps(doc, indent=1), 'utf-8')
    run('gh', 'release', 'upload', TAG, up / manifest)
    print('published', manifest, f'{sum(f["size"] for f in files):,} bytes in {len(files)} files')


if __name__ == '__main__':
    main(sys.argv[1])
