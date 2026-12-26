"""RealESRGAN_x4plus.pth (RRDBNet, 23 blocks, 64 features, growth 32) -> ONNX, without torch."""
import sys, zipfile, pickle, numpy as np, onnx
from onnx import helper as h, TensorProto as T, numpy_helper as nh
src, dst = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(src); root = [n for n in z.namelist() if n.endswith("data.pkl")][0][:-8]
class St:
    def __init__(s, dt, key): s.dt, s.key = dt, key
def rebuild(st, off, size, stride, *a):
    a = np.frombuffer(z.read(root + "data/" + st.key), st.dt)
    n = int(np.prod(size)) if size else 1
    return a[off:off + n].reshape(size).copy()
class U(pickle.Unpickler):
    def find_class(s, mod, name):
        if name == "_rebuild_tensor_v2": return rebuild
        if name == "FloatStorage": return np.float32
        if name == "OrderedDict":
            import collections; return collections.OrderedDict
        raise pickle.UnpicklingError(mod + "." + name)      # nothing else is allowed to load
    def persistent_load(s, pid): return St(pid[1], pid[2])
sd = U(z.open(root + "data.pkl")).load()
sd = sd.get("params_ema") or sd.get("params") or sd
nodes, inits = [], []
cnt = [0]
def nm(p="t"): cnt[0] += 1; return f"{p}{cnt[0]}"
def conv(x, key):
    w, b = nm("w"), nm("b"); inits.append(nh.from_array(sd[key + ".weight"], w)); inits.append(nh.from_array(sd[key + ".bias"], b))
    o = nm(); nodes.append(h.make_node("Conv", [x, w, b], [o], pads=[1, 1, 1, 1], kernel_shape=[3, 3])); return o
def lrelu(x): o = nm(); nodes.append(h.make_node("LeakyRelu", [x], [o], alpha=0.2)); return o
def cat(xs): o = nm(); nodes.append(h.make_node("Concat", xs, [o], axis=1)); return o
inits.append(nh.from_array(np.array(0.2, np.float32), "c02")); inits.append(nh.from_array(np.array([1, 1, 2, 2], np.float32), "sc2"))
def scaled_add(x, base):
    m = nm(); nodes.append(h.make_node("Mul", [x, "c02"], [m])); o = nm(); nodes.append(h.make_node("Add", [m, base], [o])); return o
def up(x): o = nm(); nodes.append(h.make_node("Resize", [x, "", "sc2"], [o], mode="nearest", nearest_mode="floor", coordinate_transformation_mode="asymmetric")); return o
def rdb(x, k):
    x1 = lrelu(conv(x, k + ".conv1")); x2 = lrelu(conv(cat([x, x1]), k + ".conv2")); x3 = lrelu(conv(cat([x, x1, x2]), k + ".conv3"))
    x4 = lrelu(conv(cat([x, x1, x2, x3]), k + ".conv4")); x5 = conv(cat([x, x1, x2, x3, x4]), k + ".conv5"); return scaled_add(x5, x)
feat = conv("input", "conv_first"); x = feat
nb = 1 + max(int(k.split(".")[1]) for k in sd if k.startswith("body."))
for i in range(nb):
    y = x
    for j in (1, 2, 3): y = rdb(y, f"body.{i}.rdb{j}")
    x = scaled_add(y, x)
b = conv(x, "conv_body"); o = nm(); nodes.append(h.make_node("Add", [feat, b], [o])); x = o
x = lrelu(conv(up(x), "conv_up1")); x = lrelu(conv(up(x), "conv_up2")); x = conv(lrelu(conv(x, "conv_hr")), "conv_last")
nodes.append(h.make_node("Identity", [x], ["output"]))
g = h.make_graph(nodes, "RealESRGAN_x4plus", [h.make_tensor_value_info("input", T.FLOAT, [1, 3, "h", "w"])], [h.make_tensor_value_info("output", T.FLOAT, [1, 3, "H", "W"])], inits)
m = h.make_model(g, opset_imports=[h.make_opsetid("", 17)], producer_name="medusa"); m.ir_version = 8
onnx.checker.check_model(m); onnx.save(m, dst); print("blocks", nb, "saved")
