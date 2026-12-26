"""LaMa (erase) for older ONNX Runtime builds: the published model does part of its Fourier maths in
64-bit floats, and Cos/Sin on 64-bit floats is missing from the runtime the graphics-card build uses
(1.24). This rewrites those parts to 32-bit floats. Usage: python lama_f32.py in.onnx out.onnx
"""
import sys
import numpy as np
import onnx
from onnx import numpy_helper, TensorProto

m = onnx.load(sys.argv[1])
casts = consts = 0
for n in m.graph.node:
    if n.op_type == "Cast":
        for a in n.attribute:
            if a.name == "to" and a.i == TensorProto.DOUBLE:
                a.i = TensorProto.FLOAT
                casts += 1
    elif n.op_type in ("Constant", "ConstantOfShape"):
        for a in n.attribute:
            if a.name == "value" and a.t.data_type == TensorProto.DOUBLE:
                a.t.CopyFrom(numpy_helper.from_array(numpy_helper.to_array(a.t).astype(np.float32), a.t.name))
                consts += 1
for i, t in enumerate(m.graph.initializer):
    if t.data_type == TensorProto.DOUBLE:
        m.graph.initializer[i].CopyFrom(numpy_helper.from_array(numpy_helper.to_array(t).astype(np.float32), t.name))
        consts += 1
for v in list(m.graph.value_info):
    if v.type.tensor_type.elem_type == TensorProto.DOUBLE:
        v.type.tensor_type.elem_type = TensorProto.FLOAT
onnx.save(m, sys.argv[2])
print("casts", casts, "constants", consts)
