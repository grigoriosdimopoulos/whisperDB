#!/usr/bin/env python3
"""Makes app/src/main/assets/voices/voice-separation.onnx, the network that pulls two simultaneous voices apart.

It is TIGER (Mohan Xu, Kai Li, Guo Chen, Xiaolin Hu, https://arxiv.org/abs/2410.01469, Apache 2.0). Somebody has
written the larger one of its two kinds down as ONNX, for four seconds of sound. The smaller one is the same network
with other weights that goes through its rounds four times and not eight, so it is made from that file here: it gets
the other weights, the last four rounds are left out, and so is everything that is only there to compute shapes.
What remains is a tenth of the size, does the same as the original, and takes half the time.

    pip install onnx onnxruntime numpy
    python3 scripts/build-separator.py tiger-speech.onnx large.safetensors small.safetensors voice-separation.onnx

    tiger-speech.onnx   https://huggingface.co/zune218/tiger-speech-onnx/resolve/a984f286dd3fcca73bd49dcc969dbdaf91ab3c57/tiger-speech.onnx
                        d8ba56ee598f4c89ef1b61cc083c926056ad09da5d3b5d235e5182ee4f40282d
    large.safetensors   https://huggingface.co/JusperLee/TIGER-speech/resolve/f0340340b2d9bbf72074edf8c076dcab59a10ba2/model.safetensors
                        7e5fac7a9083c94b3a00c524f323188d4dd19ef09a54c29d1fec12ac114922db
    small.safetensors   https://huggingface.co/JusperLee/TIGER-speech-small/resolve/46f86be1a7255790e5c6d3a06d1fc4c94dee74cc/model.safetensors
                        fd67d71a2d88c77dac37691f99d0a71f34d0f0747f4d17b10ae5efe06686cff2
"""
import collections
import hashlib
import json
import os
import struct
import sys
import tempfile

import numpy as np
import onnx
import onnxruntime as ort
from onnx import numpy_helper

ROUNDS = 4


def weights(path):
    with open(path, "rb") as f:
        data = f.read()
    length = struct.unpack("<Q", data[:8])[0]
    out = {}
    for name, about in json.loads(data[8 : 8 + length]).items():
        if name != "__metadata__":
            assert about["dtype"] == "F32", about
            begin, end = about["data_offsets"]
            out[name] = np.frombuffer(data[8 + length + begin : 8 + length + end], np.float32).reshape(about["shape"])
    return out


def exchange(graph, old, new):
    """Every weight of the network becomes the one of the same name in the other file. Some have lost their names: they are known by their values."""
    by_value = collections.defaultdict(list)
    for name, value in old.items():
        by_value[value.tobytes()].append(name)
    users = collections.defaultdict(list)
    for node in graph.node:
        for name in node.input:
            users[name].append(node.name)
    for tensor in graph.initializer:
        value = numpy_helper.to_array(tensor)
        names = [tensor.name] if tensor.name in old else by_value[value.tobytes()]
        if len(names) > 1:
            names = [n for n in names if any(n.rsplit(".", 1)[0] in user for user in users[tensor.name])]
        assert len(names) == 1, (tensor.name, names)
        tensor.CopyFrom(numpy_helper.from_array(np.ascontiguousarray(new[names[0]].reshape(value.shape)), tensor.name))


def shorten(graph):
    """What comes after the rounds takes what the last of the remaining ones hands on."""
    # Three sums belong to each round but the first, which has two; the first of a round lets in the one before.
    last, remaining = "/separator/Add_22_output_0", f"/separator/Add_{3 * ROUNDS - 2}_output_0"
    changed = 0
    for node in graph.node:
        for i, name in enumerate(node.input):
            if name == last:
                node.input[i] = remaining
                changed += 1
    assert changed == 1, changed


def prune(graph):
    made_by = {name: node for node in graph.node for name in node.output}
    needed, open_ends = set(), [o.name for o in graph.output]
    while open_ends:
        node = made_by.get(open_ends.pop())
        if node is not None and node.name not in needed:
            needed.add(node.name)
            open_ends += list(node.input)
    nodes = [n for n in graph.node if n.name in needed]
    used = {name for node in nodes for name in node.input}
    kept = [t for t in graph.initializer if t.name in used]
    del graph.node[:], graph.initializer[:], graph.value_info[:]
    graph.node.extend(nodes)
    graph.initializer.extend(kept)


def fold(model):
    """ONNX Runtime computes everything that does not depend on the sound."""
    with tempfile.TemporaryDirectory() as folder:
        source, target = os.path.join(folder, "a.onnx"), os.path.join(folder, "b.onnx")
        onnx.save(model, source)
        options = ort.SessionOptions()
        options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_BASIC
        options.optimized_model_filepath = target
        ort.InferenceSession(source, options, providers=["CPUExecutionProvider"])
        return onnx.load(target)


def tidy(graph):
    """Leaves out sums with nothing but zeros, and keeps equal numbers only once."""
    zero = {t.name for t in graph.initializer if not numpy_helper.to_array(t).any() and len(t.dims) > 1}
    instead = {}
    nodes = []
    for node in graph.node:
        if node.op_type == "Add" and any(name in zero for name in node.input):
            instead[node.output[0]] = next(name for name in node.input if name not in zero)
        else:
            nodes.append(node)
    first = {}
    kept = []
    for tensor in graph.initializer:
        value = numpy_helper.to_array(tensor)
        key = (tensor.data_type, value.shape, hashlib.sha256(value.tobytes()).digest())
        if key in first:
            instead[tensor.name] = first[key]
        else:
            first[key] = tensor.name
            kept.append(tensor)
    for node in nodes:
        for i, name in enumerate(node.input):
            while name in instead:
                name = instead[name]
            node.input[i] = name
    del graph.node[:], graph.initializer[:]
    graph.node.extend(nodes)
    graph.initializer.extend(kept)
    prune(graph)
    del graph.value_info[:]


def main(network, large, small, target):
    model = onnx.load(network)
    exchange(model.graph, weights(large), weights(small))
    shorten(model.graph)
    prune(model.graph)
    before = ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])
    model = fold(model)
    tidy(model.graph)
    del model.metadata_props[:]
    domains = {n.domain for n in model.graph.node}
    kept = [o for o in model.opset_import if o.domain in domains]
    del model.opset_import[:]
    model.opset_import.extend(kept)
    onnx.checker.check_model(model)
    onnx.save(model, target)

    after = ort.InferenceSession(target, providers=["CPUExecutionProvider"])
    sound = {"spec_ri": np.random.default_rng(0).normal(0, 1, (1, 2, 321, 401)).astype(np.float32)}
    one, other = before.run(None, sound)[0], after.run(None, sound)[0]
    print(f"{len(model.graph.node)} steps, {os.path.getsize(target) / 1e6:.1f} MB, largest difference {np.abs(one - other).max():.1e} of {np.abs(one).max():.1f}")
    assert np.abs(one - other).max() < 1e-3 * np.abs(one).max()


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit(__doc__)
    main(*sys.argv[1:])
