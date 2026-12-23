"""The Fortuna FPS Booster runs in half precision on the graphics card, where no number beyond about 65,500
fits. A value too big for that (GMFlow's -1e9 mask) stopped it on the first frame. This runs the whole
Fortuna pass (all five networks, untrained weights, so only the arithmetic is checked) under half-precision
autocast on the processor, and checks no network writes a literal too big for half precision.
Needs PyTorch (the CPU build is enough). Run: python tests/test_fortuna_half.py"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / 'aitools' / 'fortuna'
sys.path.insert(0, str(ROOT))

big = []
for f in sorted((ROOT / 'model').rglob('*.py')):
    for n, line in enumerate(f.read_text('utf-8').splitlines(), 1):
        code = line.split('#')[0]
        for m in re.finditer(r'(?<![\w.])(\d+(?:\.\d*)?)[eE]\+?(\d+)', code):
            if float(m.group(0)) > 65504:
                big.append(f'{f.relative_to(ROOT)}:{n}: {line.strip()}')
assert not big, 'numbers too big for half precision:\n' + '\n'.join(big)
print('ok   no literal too big for half precision in the networks')

import torch  # noqa: E402
import gmfss  # noqa: E402

torch.manual_seed(0)
f = gmfss.Fortuna.__new__(gmfss.Fortuna)
f.dev, f.half = torch.device('cpu'), True
f.nets = {'flownet': gmfss.GMFlow(), 'ifnet': gmfss.IFNet(), 'metricnet': gmfss.MetricNet(),
          'feat_ext': gmfss.FeatureNet(), 'fusionnet': gmfss.GridNet()}
for net in f.nets.values():
    net.eval()
f._cast = lambda: torch.autocast('cpu', dtype=torch.float16)
a = torch.randint(0, 256, (180, 320, 3), dtype=torch.uint8)
b = torch.roll(a, 6, 1)
f.prepare(a, b, 1.0)
out = f.between(0.5)
assert out.shape == (180, 320, 3) and out.dtype == torch.uint8, (out.shape, out.dtype)
print('ok   whole Fortuna pass in half precision')

from model.gmflow.matching import local_correlation_softmax  # noqa: E402
f0, f1 = torch.randn(1, 128, 34, 60), torch.randn(1, 128, 34, 60)
with torch.autocast('cpu', dtype=torch.float16):
    flow, prob = local_correlation_softmax(f0, f1, 4)
ref, _ = local_correlation_softmax(f0, f1, 4)
assert torch.isfinite(flow).all()
assert float((flow.float() - ref).abs().max()) < 0.1
assert float(prob.float()[0, 0].sort().values[:40].sum()) == 0.0   # spots past the edge get no weight
print('ok   local matching in half precision matches full precision, nothing past the edge counts')
print('FORTUNA HALF PRECISION TESTS PASSED')
