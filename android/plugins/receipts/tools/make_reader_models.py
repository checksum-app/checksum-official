"""Builds Checksum Reader's two models from PP-OCRv6 small (Apache-2.0) into the receipts plugin's assets.

find.ort: the text-finding model, unchanged weights, Checksum metadata and a change notice.
read.ort: the line-reading model with its last layer cut from 18,710 outputs to the 110 a bill
           uses (blank, printable ASCII, currency and a few marks, space), so it can't answer a
           smudge with a Chinese character, and it's 9 MB smaller.

Both are then optimised once, for ARM, and stored in ONNX Runtime's own format, which the app's
cut-down runtime reads (../../../third_party/onnxruntime/README.md); the operator list printed at
the end is what that runtime is built with.

Needs: pip install onnx numpy onnxruntime==1.32.0 rapidocr==3.10.1 (the upstream ONNX files and an
Apache-2.0 text).
usage: python make_reader_models.py <upstream models dir> <Apache LICENSE file> <assets dir>
  e.g. python make_reader_models.py .venv/Lib/site-packages/rapidocr/models LICENSE-2.0.txt ../src/main/assets/checksum-reader"""
import hashlib
import os
import shutil
import sys

import numpy as np
import onnx
from onnx import numpy_helper

M = sys.argv[1].rstrip('/') + '/'
LIC = sys.argv[2]
out = sys.argv[3]
work = out + '/.onnx'
os.makedirs(work, exist_ok=True)
os.makedirs(out, exist_ok=True)

CHANGED = ('Modified by Checksum: {what}. Derived from {src} (PP-OCRv6 small, PaddleOCR), '
           'copyright Baidu and/or the PaddleOCR rights holders, licensed under the Apache License, Version 2.0.')


def stamp(m, what, src):
    keep = [p for p in m.metadata_props if p.key == 'character']
    del m.metadata_props[:]
    m.metadata_props.extend(keep)
    for k, v in [('name', 'Checksum Reader'), ('license', 'Apache-2.0'), ('notice', CHANGED.format(what=what, src=src))]:
        p = m.metadata_props.add(); p.key = k; p.value = v
    m.producer_name = 'Checksum'
    m.producer_version = '1'


# reading
m = onnx.load(M + 'PP-OCRv6_rec_small.onnx')
chars = next(p for p in m.metadata_props if p.key == 'character').value.split('\n')
keep_set = set(chr(c) for c in range(0x21, 0x7F)) | set('₹€£¥°×·•–—‘’“”')
first = {}
for i, c in enumerate(chars):
    if c in keep_set:
        first.setdefault(c, i + 1)  # output index; 0 is blank
idx = sorted(first.values())
assert set(first) == keep_set, keep_set - set(first)
cols = [0] + idx + [len(chars) + 1]  # blank, kept characters, space
inits = {i.name: i for i in m.graph.initializer}
W = numpy_helper.to_array(inits['linear_8.w_0'])
b = numpy_helper.to_array(inits['linear_8.b_0'])
assert W.shape[1] == len(chars) + 2, W.shape
inits['linear_8.w_0'].CopyFrom(numpy_helper.from_array(np.ascontiguousarray(W[:, cols]), 'linear_8.w_0'))
inits['linear_8.b_0'].CopyFrom(numpy_helper.from_array(np.ascontiguousarray(b[cols]), 'linear_8.b_0'))
next(p for p in m.metadata_props if p.key == 'character').value = '\n'.join(chars[i - 1] for i in idx)
for o in m.graph.output:
    d = o.type.tensor_type.shape.dim
    if len(d) == 3:
        d[2].ClearField('dim_param'); d[2].dim_value = len(cols)
del m.graph.value_info[:]
stamp(m, f'output layer reduced from {W.shape[1]} to {len(cols)} classes (the characters printed on bills)', 'PP-OCRv6_rec_small.onnx')
onnx.checker.check_model(m)
onnx.save(m, work + '/read.onnx')

# finding
d = onnx.load(M + 'PP-OCRv6_det_small.onnx')
stamp(d, 'metadata only (weights unchanged)', 'PP-OCRv6_det_small.onnx')
onnx.checker.check_model(d)
onnx.save(d, work + '/find.onnx')

# optimised for ARM, in ONNX Runtime's format, with the operators (and types) they need listed
import subprocess
subprocess.run([sys.executable, '-m', 'onnxruntime.tools.convert_onnx_models_to_ort', work,
                '--optimization_style', 'Fixed', '--target_platform', 'arm', '--enable_type_reduction'], check=True)
for f in ['find.ort', 'read.ort']:
    shutil.move(work + '/' + f, out + '/' + f)
ops = open(work + '/required_operators_and_types.config', encoding='utf-8').read()
shutil.rmtree(work)
shutil.copy(LIC, out + '/LICENSE')
for f in ['find.ort', 'read.ort']:
    p = out + '/' + f
    print(f, os.path.getsize(p), hashlib.sha256(open(p, 'rb').read()).hexdigest())
print('classes', len(cols))
print('operators for the runtime build:')
print(ops)
