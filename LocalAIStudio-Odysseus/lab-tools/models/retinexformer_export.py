"""Retinexformer (Cai et al., ICCV 2023, MIT licence) rebuilt from the published design, to turn its weights into ONNX."""
import sys, torch, torch.nn as nn, torch.nn.functional as F, numpy as np
from PIL import Image

class PreNorm(nn.Module):
    def __init__(s, dim, fn): super().__init__(); s.fn = fn; s.norm = nn.LayerNorm(dim)
    def forward(s, x): return s.fn(s.norm(x))
class GELU(nn.Module):
    def forward(s, x): return F.gelu(x)
class Estimator(nn.Module):
    def __init__(s, mid):
        super().__init__(); s.conv1 = nn.Conv2d(4, mid, 1); s.depth_conv = nn.Conv2d(mid, mid, 5, padding=2, groups=4); s.conv2 = nn.Conv2d(mid, 3, 1)
    def forward(s, img):
        fea = s.depth_conv(s.conv1(torch.cat([img, img.mean(dim=1, keepdim=True)], 1))); return fea, s.conv2(fea)
class MSA(nn.Module):
    def __init__(s, dim, dim_head, heads):
        super().__init__(); s.h, s.d = heads, dim_head
        s.to_q = nn.Linear(dim, dim_head * heads, bias=False); s.to_k = nn.Linear(dim, dim_head * heads, bias=False); s.to_v = nn.Linear(dim, dim_head * heads, bias=False)
        s.rescale = nn.Parameter(torch.ones(heads, 1, 1)); s.proj = nn.Linear(dim_head * heads, dim)
        s.pos_emb = nn.Sequential(nn.Conv2d(dim, dim, 3, 1, 1, bias=False, groups=dim), GELU(), nn.Conv2d(dim, dim, 3, 1, 1, bias=False, groups=dim))
    def forward(s, x_in, illu):                       # both b,h,w,c
        b, h, w, c = x_in.shape
        x = x_in.reshape(b, h * w, c)
        split = lambda t: t.reshape(b, h * w, s.h, s.d).permute(0, 2, 1, 3)          # b,heads,n,d
        v_inp = s.to_v(x)
        q, k, v, ill = split(s.to_q(x)), split(s.to_k(x)), split(v_inp), split(illu.reshape(b, h * w, c))
        v = v * ill
        q, k, v = q.transpose(-2, -1), k.transpose(-2, -1), v.transpose(-2, -1)       # b,heads,d,n
        q = q / q.norm(dim=-1, keepdim=True).clamp_min(1e-12); k = k / k.norm(dim=-1, keepdim=True).clamp_min(1e-12)
        attn = ((k @ q.transpose(-2, -1)) * s.rescale).softmax(dim=-1)
        y = (attn @ v).permute(0, 3, 1, 2).reshape(b, h * w, s.h * s.d)
        out_c = s.proj(y).reshape(b, h, w, c)
        out_p = s.pos_emb(v_inp.reshape(b, h, w, c).permute(0, 3, 1, 2)).permute(0, 2, 3, 1)
        return out_c + out_p
class FF(nn.Module):
    def __init__(s, dim, mult=4):
        super().__init__(); s.net = nn.Sequential(nn.Conv2d(dim, dim * mult, 1, bias=False), GELU(), nn.Conv2d(dim * mult, dim * mult, 3, 1, 1, bias=False, groups=dim * mult), GELU(), nn.Conv2d(dim * mult, dim, 1, bias=False))
    def forward(s, x): return s.net(x.permute(0, 3, 1, 2)).permute(0, 2, 3, 1)
class IGAB(nn.Module):
    def __init__(s, dim, dim_head, heads, num_blocks):
        super().__init__(); s.blocks = nn.ModuleList([nn.ModuleList([MSA(dim, dim_head, heads), PreNorm(dim, FF(dim))]) for _ in range(num_blocks)])
    def forward(s, x, illu):
        x = x.permute(0, 2, 3, 1); ill = illu.permute(0, 2, 3, 1)
        for attn, ff in s.blocks:
            x = attn(x, ill) + x; x = ff(x) + x
        return x.permute(0, 3, 1, 2)
class Denoiser(nn.Module):
    def __init__(s, dim, nb, level=2):
        super().__init__(); s.level = level; s.embedding = nn.Conv2d(3, dim, 3, 1, 1, bias=False); s.encoder_layers = nn.ModuleList(); d = dim
        for i in range(level):
            s.encoder_layers.append(nn.ModuleList([IGAB(d, dim, d // dim, nb[i]), nn.Conv2d(d, d * 2, 4, 2, 1, bias=False), nn.Conv2d(d, d * 2, 4, 2, 1, bias=False)])); d *= 2
        s.bottleneck = IGAB(d, dim, d // dim, nb[-1]); s.decoder_layers = nn.ModuleList()
        for i in range(level):
            s.decoder_layers.append(nn.ModuleList([nn.ConvTranspose2d(d, d // 2, 2, 2), nn.Conv2d(d, d // 2, 1, bias=False), IGAB(d // 2, dim, (d // 2) // dim, nb[level - 1 - i])])); d //= 2
        s.mapping = nn.Conv2d(dim, 3, 3, 1, 1, bias=False)
    def forward(s, x, illu):
        fea = s.embedding(x); enc, ills = [], []
        for blk, down, idown in s.encoder_layers:
            fea = blk(fea, illu); ills.append(illu); enc.append(fea); fea = down(fea); illu = idown(illu)
        fea = s.bottleneck(fea, illu)
        for i, (up, fuse, blk) in enumerate(s.decoder_layers):
            fea = fuse(torch.cat([up(fea), enc[s.level - 1 - i]], 1)); fea = blk(fea, ills[s.level - 1 - i])
        return s.mapping(fea) + x
class Stage(nn.Module):
    def __init__(s, n, nb): super().__init__(); s.estimator = Estimator(n); s.denoiser = Denoiser(n, nb)
    def forward(s, img):
        fea, m = s.estimator(img); return s.denoiser(img * m + img, fea)
class RetinexFormer(nn.Module):
    def __init__(s, n_feat, stage, nb): super().__init__(); s.body = nn.Sequential(*[Stage(n_feat, nb) for _ in range(stage)])
    def forward(s, x): return s.body(x)

src, dst, pic = sys.argv[1:4]
ck = torch.load(src, map_location="cpu", weights_only=True); sd = ck.get("params", ck); sd = {k.replace("module.", ""): v for k, v in sd.items()}
n = sd["body.0.estimator.conv1.weight"].shape[0]; stages = 1 + max(int(k.split(".")[1]) for k in sd)
m = None
for nb in ([1, 2, 2], [2, 4, 4], [1, 1, 1]):
    try: m = RetinexFormer(n, stages, nb); m.load_state_dict(sd); break
    except Exception as e: err = str(e)[:200]; m = None
if m is None: sys.exit("no fit: " + err)
m.eval(); print("n_feat", n, "stages", stages, "blocks", nb)
x = torch.from_numpy((np.asarray(Image.open(pic).convert("RGB"), np.float32) / 255).transpose(2, 0, 1)[None])
with torch.no_grad(): y = m(x)
Image.fromarray((y[0].clamp(0, 1).numpy().transpose(1, 2, 0) * 255).astype(np.uint8)).save(dst + ".png")
torch.onnx.export(m, x, dst, input_names=["input"], output_names=["output"], dynamic_axes={"input": {2: "h", 3: "w"}, "output": {2: "h", 3: "w"}}, opset_version=17, dynamo=False)
