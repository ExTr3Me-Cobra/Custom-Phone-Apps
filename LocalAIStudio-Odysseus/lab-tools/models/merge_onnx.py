"""Fold a model's separate weights file into the model file itself: merge_onnx.py in.onnx out.onnx
(in.onnx_data must sit next to in.onnx)."""
import sys
import onnx
onnx.save(onnx.load(sys.argv[1]), sys.argv[2])
