"""GMFSS Fortuna (union), ready to use: load once, then ask for any in-between frame of a pair.

The networks in model/ are from 98mxr/GMFSS_Fortuna (MIT; GMFlow inside it is Apache 2.0, the RIFE
branch MIT), unchanged except that they no longer assume an NVIDIA card and the local matching's mask fits
in half precision. This file (the wrapper and the forward-warp below) is written for Basilisk 7.
"""
import os

import torch
import torch.nn.functional as F

from model.FeatureNet import FeatureNet
from model.FusionNet_u import GridNet
from model.gmflow.gmflow import GMFlow
from model.IFNet_HDv3 import IFNet
from model.MetricNet import MetricNet

FILES = {'flownet': 'flownet.pkl', 'ifnet': 'rife.pkl', 'metricnet': 'metric_union.pkl',
         'feat_ext': 'feat_union.pkl', 'fusionnet': 'fusionnet_union.pkl'}

_grids = {}


def _forward_warp(src, flow):
    """Pushes every pixel of src along its motion vector and adds it, bilinearly, into the four pixels
    it lands between. (The standard forward warp, done with one scatter-add per corner.)"""
    n, c, h, w = src.shape
    key = (h, w, str(src.device))
    if key not in _grids:
        ys, xs = torch.meshgrid(torch.arange(h, device=src.device, dtype=torch.float32),
                                torch.arange(w, device=src.device, dtype=torch.float32), indexing='ij')
        _grids[key] = (xs.reshape(1, -1), ys.reshape(1, -1))
    xs, ys = _grids[key]
    x = xs + flow[:, 0].reshape(n, -1)
    y = ys + flow[:, 1].reshape(n, -1)
    x0, y0 = torch.floor(x), torch.floor(y)
    fx, fy = x - x0, y - y0
    flat = src.reshape(n, c, -1)
    out = torch.zeros_like(flat)
    for dx, dy, wgt in ((0, 0, (1 - fx) * (1 - fy)), (1, 0, fx * (1 - fy)), (0, 1, (1 - fx) * fy), (1, 1, fx * fy)):
        xi, yi = x0 + dx, y0 + dy
        inside = (xi >= 0) & (xi <= w - 1) & (yi >= 0) & (yi <= h - 1)
        idx = (yi.clamp(0, h - 1) * w + xi.clamp(0, w - 1)).long()
        out.scatter_add_(2, idx.unsqueeze(1).expand(-1, c, -1), flat * (wgt * inside).unsqueeze(1))
    return out.reshape(n, c, h, w)


def warp(src, flow, metric):
    """Forward warp where, if several pixels land on the same spot, the ones the metric rates as more
    reliable win (a weighted average with exp(metric) as the weight)."""
    dtype = src.dtype
    with torch.autocast(src.device.type, enabled=False):
        src, flow = src.float(), flow.float()
        weight = metric.float().clamp(-20.0, 20.0).exp()
        pushed = _forward_warp(torch.cat([src * weight, weight], 1), flow)
        out = pushed[:, :-1] / (pushed[:, -1:] + 1e-7)
    return out.to(dtype)


class Fortuna:
    def __init__(self, weights_dir, device=None, half=None):
        self.dev = torch.device(device or ('cuda' if torch.cuda.is_available() else 'cpu'))
        self.half = self.dev.type == 'cuda' if half is None else bool(half) and self.dev.type == 'cuda'
        self.nets = {'flownet': GMFlow(), 'ifnet': IFNet(), 'metricnet': MetricNet(), 'feat_ext': FeatureNet(),
                     'fusionnet': GridNet()}
        for name, net in self.nets.items():
            state = torch.load(os.path.join(weights_dir, FILES[name]), map_location='cpu', weights_only=True)
            net.load_state_dict(state)
            net.eval().to(self.dev)
        self.pair = None

    def _cast(self):
        return torch.autocast(self.dev.type, dtype=torch.float16, enabled=self.half)

    def size_for(self, w, h, scale=1.0):
        m = max(64, int(64 / scale))
        return ((w - 1) // m + 1) * m, ((h - 1) // m + 1) * m

    @torch.inference_mode()
    def prepare(self, a, b, scale=1.0):
        """a, b: uint8 tensors (H, W, 3) already on the device. Everything that depends only on the pair
        is worked out here, once, however many in-between frames are then asked for."""
        h, w = a.shape[:2]
        pw, ph = self.size_for(w, h, scale)

        def prep(x):
            x = x.permute(2, 0, 1)[None].float() / 255.0
            return F.interpolate(x, (ph, pw), mode='bilinear', align_corners=False) if (ph, pw) != (h, w) else x
        i0, i1 = prep(a), prep(b)
        n = self.nets
        with self._cast():
            f0, f1 = n['feat_ext'](i0), n['feat_ext'](i1)
            h0 = F.interpolate(i0, scale_factor=0.5, mode='bilinear', align_corners=False)
            h1 = F.interpolate(i1, scale_factor=0.5, mode='bilinear', align_corners=False)
            if scale != 1.0:
                g0 = F.interpolate(h0, scale_factor=scale, mode='bilinear', align_corners=False)
                g1 = F.interpolate(h1, scale_factor=scale, mode='bilinear', align_corners=False)
            else:
                g0, g1 = h0, h1
            flow01, flow10 = n['flownet'](g0, g1), n['flownet'](g1, g0)
            if scale != 1.0:
                flow01 = F.interpolate(flow01, scale_factor=1.0 / scale, mode='bilinear', align_corners=False) / scale
                flow10 = F.interpolate(flow10, scale_factor=1.0 / scale, mode='bilinear', align_corners=False) / scale
            flow01, flow10 = flow01.float(), flow10.float()
            m0, m1 = n['metricnet'](h0, h1, flow01, flow10)
        self.pair = (h0, h1, flow01, flow10, m0.float(), m1.float(), f0, f1, (h, w), (ph, pw))

    @torch.inference_mode()
    def between(self, t: float):
        """The frame a fraction t of the way from a to b: a uint8 tensor (H, W, 3) on the device."""
        h0, h1, flow01, flow10, m0, m1, f0, f1, (h, w), (ph, pw) = self.pair
        n = self.nets
        down = lambda x, s: F.interpolate(x, scale_factor=s, mode='bilinear', align_corners=False)  # noqa: E731
        with self._cast():
            fa, fb = t * flow01, (1 - t) * flow10
            za, zb = t * m0, (1 - t) * m1
            ia, ib = warp(h0, fa, za), warp(h1, fb, zb)
            rife = n['ifnet'](torch.cat((h0, h1), 1), t, scale_list=[8, 4, 2, 1])
            levels = []
            for k, s in enumerate((1.0, 0.5, 0.25)):
                fa_s = fa if s == 1.0 else down(fa, s) * s
                fb_s = fb if s == 1.0 else down(fb, s) * s
                za_s = za if s == 1.0 else down(za, s)
                zb_s = zb if s == 1.0 else down(zb, s)
                levels.append(torch.cat([warp(f0[k], fa_s, za_s), warp(f1[k], fb_s, zb_s)], 1))
            out = n['fusionnet'](torch.cat([ia, rife, ib], 1), *levels).float().clamp(0, 1)
        if (ph, pw) != (h, w):
            out = F.interpolate(out, (h, w), mode='bilinear', align_corners=False)
        return (out[0] * 255.0 + 0.5).clamp(0, 255).byte().permute(1, 2, 0)
