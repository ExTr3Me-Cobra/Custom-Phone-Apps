"""Split vocals: separates a song into its vocals and everything else with a Mel-Band RoFormer model.

Run by the app as:  <pack python> vocals.py cfg.json
The network code in roformer/ is from ZFTurbo's Music-Source-Separation-Training (MIT); the weights are
KimberleyJSN's Mel-Band RoFormer (MIT). The song is processed in overlapping 8-second pieces that are
cross-faded back together, so there are no seams.
"""
import os
import subprocess
import sys
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, 'roformer'))
sys.path.insert(0, HERE)

import common  # noqa: E402

RATE = 44100
CHUNK = 352800           # 8 seconds: what the model was trained on
MODEL = dict(dim=384, depth=6, stereo=True, num_stems=1, time_transformer_depth=1, freq_transformer_depth=1,
             num_bands=60, dim_head=64, heads=8, attn_dropout=0, ff_dropout=0, flash_attn=True,
             dim_freqs_in=1025, sample_rate=RATE, stft_n_fft=2048, stft_hop_length=441, stft_win_length=2048,
             stft_normalized=False, mask_estimator_depth=2)


def load_audio(cfg):
    """The whole song as float32 stereo at 44.1 kHz (ffmpeg does the decoding)."""
    import numpy as np
    raw = os.path.join(cfg['tmp'], 'mix.f32')
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    r = subprocess.run([cfg['ffmpeg'], '-v', 'error', '-nostdin', '-y', '-i', cfg['src'], '-vn', '-map', '0:a:0',
                        '-f', 'f32le', '-ac', '2', '-ar', str(RATE), raw],
                       stdin=subprocess.DEVNULL, capture_output=True, creationflags=flags)
    if r.returncode != 0 or not os.path.exists(raw):
        raise RuntimeError('The audio couldn\'t be read: ' + r.stderr.decode('utf-8', 'replace')[-300:])
    data = np.fromfile(raw, dtype='<f4')
    os.remove(raw)
    if data.size < 2 * RATE // 10:
        raise RuntimeError('There is no sound in this file to split.')
    return np.ascontiguousarray(data[: data.size // 2 * 2].reshape(-1, 2).T)


def save_wav(path, audio):
    pcm = (audio.clamp(-1, 1).T.contiguous().numpy() * 32767.0).round().astype('<i2')
    with wave.open(path, 'wb') as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm.tobytes())


def separate(torch, model, mix, dev, half, report, chunk=CHUNK, overlap=2):
    """mix: float tensor (2, T) on the CPU. Returns the vocals, same shape."""
    total = mix.shape[1]
    step = chunk // overlap
    fade = step
    win = torch.ones(chunk)
    ramp = torch.linspace(0.0, 1.0, fade + 2)[1:-1]
    win[:fade], win[-fade:] = ramp, ramp.flip(0)
    out = torch.zeros_like(mix)
    weight = torch.zeros(total)
    starts = list(range(0, max(1, total - chunk + step), step)) if total > chunk else [0]
    for k, s in enumerate(starts):
        piece = mix[:, s:s + chunk]
        n = piece.shape[1]
        if n < chunk:
            piece = torch.nn.functional.pad(piece, (0, chunk - n))
        with torch.inference_mode(), torch.autocast(dev, dtype=torch.float16, enabled=half):
            y = model(piece[None].to(dev))
        y = y.float().cpu().reshape(-1, 2, chunk)[0]
        w = win.clone()
        if s == 0:
            w[:fade] = 1.0          # nothing before the first piece to fade in from
        if s + chunk >= total:
            w[-fade:] = 1.0         # ...or after the last one
        out[:, s:s + n] += y[:, :n] * w[:n]
        weight[s:s + n] += w[:n]
        report(k + 1, len(starts))
    return out / weight.clamp_min(1e-6)


def work(cfg):
    import torch
    from models.bs_roformer.mel_band_roformer import MelBandRoformer
    report = common.Progress(cfg['progress'])
    report(0, 1, force=True, stage='load')
    dev, name = common.device_name(torch, cfg.get('cpu'))
    model = MelBandRoformer(**MODEL)
    state = torch.load(cfg['weights'], map_location='cpu', weights_only=True)
    if isinstance(state, dict) and 'state_dict' in state:
        state = state['state_dict']
    model.load_state_dict(state)
    model.to(dev).eval()
    mix = torch.from_numpy(load_audio(cfg))

    def go(dev, name):
        return separate(torch, model, mix, dev, dev == 'cuda',
                        lambda d, t: report(d, t, stage='split', device=name))
    try:
        vocals = go(dev, name)
    except RuntimeError as e:
        if dev != 'cuda' or 'out of memory' not in str(e).lower():
            raise
        torch.cuda.empty_cache()      # the graphics card is full: finish on the processor instead
        dev, name = 'cpu', 'the processor'
        model.to(dev)
        vocals = go(dev, name)
    save_wav(cfg['vocals'], vocals)
    save_wav(cfg['instrumental'], mix - vocals)
    report(1, 1, force=True, stage='done')
    return {'device': name, 'seconds': round(mix.shape[1] / RATE, 1)}


if __name__ == '__main__':
    sys.exit(common.run_job(work))
