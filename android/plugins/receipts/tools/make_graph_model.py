"""
Writes graph.bin, the bill-structure model of Checksum Reader, into the plugin's assets.

The model reads the words of a bill as points on the page, linked pair by pair by how they stand
to each other (same row, same column, which comes first, whether one number times another is a
third), and says what each word is (an item's name, its count, its price, a tax, the total...)
and which price each name and count belongs to. GraphModel.kt runs it on the phone.

Several copies, trained apart, are kept and their answers averaged. Each weight is stored at
16 bits: on the test bills that gives the same answers as 32 bits, at half the size.

    python make_graph_model.py <out graph.bin> <copy1.pt> [<copy2.pt> ...]

The format (little-endian): b"CKG1", u32 copies, u32 tensors; then for each copy, for each
tensor in the same order: u16 name length, name (UTF-8), u8 dimensions, u32 each dimension,
and its values as 16-bit floats.
"""
import struct
import sys

import numpy as np
import torch


def main(out, copies):
    sds = [torch.load(p, map_location="cpu") for p in copies]
    names = list(sds[0].keys())
    for sd in sds[1:]:
        assert list(sd.keys()) == names, "the copies must be the same model"
    with open(out, "wb") as f:
        f.write(b"CKG1" + struct.pack("<II", len(sds), len(names)))
        for sd in sds:
            for n in names:
                w = sd[n].detach().cpu().numpy().astype(np.float32)
                b = n.encode("utf-8")
                f.write(struct.pack("<H", len(b)) + b + struct.pack("<B", w.ndim) + struct.pack("<%dI" % w.ndim, *w.shape))
                f.write(w.astype("<f2").tobytes())
    print(out, "copies", len(sds), "tensors", len(names), "weights a copy", sum(sds[0][n].numel() for n in names))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2:])
