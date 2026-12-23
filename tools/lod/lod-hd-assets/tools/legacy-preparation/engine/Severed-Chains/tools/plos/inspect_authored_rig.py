"""Compare a submitted static-humanoid GLB rig to Plos master; never adopt/edit."""
import argparse
import hashlib
import io
import itertools
import json
import struct
from pathlib import Path

import numpy as np
from PIL import Image


def load(path):
    raw = path.read_bytes()
    assert struct.unpack_from('<III', raw) == (0x46546c67, 2, len(raw))
    chunks, offset = {}, 12
    while offset < len(raw):
        length, kind = struct.unpack_from('<II', raw, offset)
        offset += 8
        chunks[kind] = raw[offset:offset + length]
        offset += length
    doc, binary = json.loads(chunks[0x4e4f534a]), chunks[0x004e4942]

    def accessor(i):
        a = doc['accessors'][i]
        assert not a.get('sparse') and not a.get('normalized')
        v = doc['bufferViews'][a['bufferView']]
        dt = np.dtype({5126: '<f4', 5125: '<u4', 5123: '<u2', 5121: 'u1'}[a['componentType']])
        width = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}[a['type']]
        return np.ndarray((a['count'], width), dt, binary,
                          v.get('byteOffset', 0) + a.get('byteOffset', 0),
                          (v.get('byteStride', dt.itemsize * width), dt.itemsize)).copy()

    def image_bytes(item):
        v = doc['bufferViews'][item['bufferView']]
        start = v.get('byteOffset', 0)
        return binary[start:start + v['byteLength']]

    return raw, doc, accessor, image_bytes


def proximity(a, b, cell=.001):
    """Search neighboring position cells; assert a close match for every point."""
    cells = {}
    for vertex in b:
        key = tuple(np.floor(vertex / cell).astype(int))
        cells.setdefault(key, []).append(vertex)
    shifts = list(itertools.product((-1, 0, 1), repeat=3))
    distances = []
    for vertex in a:
        key = tuple(np.floor(vertex / cell).astype(int))
        nearby = [v for shift in shifts for v in cells.get(tuple(x + y for x, y in zip(key, shift)), ())]
        assert nearby, 'Geometry comparison exceeds local search radius'
        distance = np.linalg.norm(np.asarray(nearby) - vertex, axis=1).min()
        assert distance < cell, 'Geometry comparison exceeds local search radius'
        distances.append(float(distance))
    return dict(max_nearest_distance=max(distances), mean_nearest_distance=float(np.mean(distances)))


def node_globals(doc):
    parents = {}
    for i, node in enumerate(doc['nodes']):
        for child in node.get('children', []):
            assert child not in parents
            parents[child] = i
    cache = {}
    def visit(i):
        if i in cache:
            return cache[i]
        n = doc['nodes'][i]
        if 'matrix' in n:
            local = np.array(n['matrix'], float).reshape(4, 4).T
        else:
            x, y, z, w = n.get('rotation', [0, 0, 0, 1])
            assert abs(np.linalg.norm([x, y, z, w]) - 1) < 1e-5
            r = np.array([[1-2*(y*y+z*z), 2*(x*y-z*w), 2*(x*z+y*w)],
                          [2*(x*y+z*w), 1-2*(x*x+z*z), 2*(y*z-x*w)],
                          [2*(x*z-y*w), 2*(y*z+x*w), 1-2*(x*x+y*y)]])
            local = np.eye(4)
            local[:3, :3] = r @ np.diag(n.get('scale', [1, 1, 1]))
            local[:3, 3] = n.get('translation', [0, 0, 0])
        cache[i] = (visit(parents[i]) @ local) if i in parents else local
        return cache[i]
    return np.array([visit(i) for i in range(len(doc['nodes']))]), parents


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--candidate', type=Path, required=True)
    ap.add_argument('--master', type=Path, required=True)
    ap.add_argument('--output', type=Path, required=True)
    ap.add_argument('--compare-near-identical', action='store_true')
    args = ap.parse_args()
    raw, doc, acc, encoded = load(args.candidate)
    original, old, oldacc, oldencoded = load(args.master)
    assert len(doc['meshes']) == len(old['meshes']) == 1
    primitive, oldprimitive = doc['meshes'][0]['primitives'][0], old['meshes'][0]['primitives'][0]
    attrs, oldattrs = primitive['attributes'], oldprimitive['attributes']
    p, oldp = acc(attrs['POSITION']), oldacc(oldattrs['POSITION'])
    normals, uv = acc(attrs['NORMAL']), acc(attrs['TEXCOORD_0'])
    indices = acc(primitive['indices'])
    assert primitive.get('mode', 4) == 4 and indices.size % 3 == 0
    assert indices.max() < len(p)
    assert len(p) == len(normals) == len(uv)
    assert all(np.isfinite(x).all() for x in (p, normals, uv))
    j, w = acc(attrs['JOINTS_0']), acc(attrs['WEIGHTS_0'])
    skin = doc['skins'][0]
    assert len(doc['skins']) == 1
    assert j.max() < len(skin['joints']) and len(j) == len(w) == len(p)
    assert np.isfinite(w).all() and (w >= 0).all()
    matrices = acc(skin['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1).astype(float)
    assert len(matrices) == len(skin['joints']) and np.isfinite(matrices).all()
    globals_, _ = node_globals(doc)
    skin_matrices = globals_[skin['joints']] @ matrices
    ph = np.column_stack((p, np.ones(len(p))))
    default = sum(w[:, k, None] * np.einsum('nij,nj->ni', skin_matrices[j[:, k]], ph) for k in range(w.shape[1]))
    rows = []
    for i, nodeindex in enumerate(skin['joints']):
        mask = (j == i) & (w > 0)
        rows.append(dict(joint=i, node=nodeindex, name=doc['nodes'][nodeindex]['name'],
                         influenced_vertices=int(mask.any(1).sum()),
                         total_weight=float(np.where(j == i, w, 0).sum()),
                         inferred_bind_origin=np.linalg.inv(matrices[i])[:3, 3].tolist()))
    image_checks = []
    oldmat = old['materials'][oldprimitive['material']]
    mat = doc['materials'][primitive['material']]
    def texture_image(document, material, role):
        container = material if role == 'normalTexture' else material['pbrMetallicRoughness']
        return document['images'][document['textures'][container[role]['index']]['source']]
    for role in ('baseColorTexture', 'metallicRoughnessTexture', 'normalTexture'):
        a, b = texture_image(old, oldmat, role), texture_image(doc, mat, role)
        x, y = oldencoded(a), encoded(b)
        image_checks.append(dict(role=role, candidate_dimensions=Image.open(io.BytesIO(y)).size, encoded_equal=x == y,
            decoded_rgba_equal=Image.open(io.BytesIO(x)).convert('RGBA').tobytes() == Image.open(io.BytesIO(y)).convert('RGBA').tobytes()))
    report = dict(candidate=str(args.candidate), candidate_sha256=hashlib.sha256(raw).hexdigest(),
        master=str(args.master), master_sha256=hashlib.sha256(original).hexdigest(),
        indexed_vertices=len(p), triangles=int(acc(primitive['indices']).size // 3),
        joints=len(skin['joints']), animations=len(doc.get('animations', [])),
        finite_geometry_attributes=True, indices_in_bounds=True,
        normal_max_unit_error=float(np.abs(np.linalg.norm(normals, axis=1)-1).max()),
        bounds=[p.min(0).tolist(), p.max(0).tolist()], uv_bounds=[uv.min(0).tolist(), uv.max(0).tolist()],
        weight_sum_max_error=float(np.abs(w.sum(1) - 1).max()),
        influence_histogram={str(k): int(v) for k, v in zip(*np.unique((w > 0).sum(1), return_counts=True))},
        joint_influence=rows,
        node_transforms_present=any(any(k in n for k in ('matrix', 'translation', 'rotation', 'scale')) for n in doc['nodes']),
        rest_skin_max_displacement=float(np.linalg.norm(default[:, :3] - p, axis=1).max()),
        rest_skin_rms_component_displacement=float(np.sqrt(((default[:, :3] - p) ** 2).mean())),
        joint_global_times_inverse_bind_max_identity_error=float(np.abs(skin_matrices-np.eye(4)).max()),
        geometry_proximity=(dict(master_to_candidate=proximity(oldp, p), candidate_to_master=proximity(p, oldp)) if args.compare_near_identical else 'not requested: source pose/geometry may differ'),
        indexed_arrays_equal={key: bool(np.array_equal(acc(attrs[key]), oldacc(oldattrs[key]))) for key in ('POSITION', 'NORMAL', 'TEXCOORD_0')},
        texture_checks=image_checks,
        limits='Proximity is not topology/UV equivalence. Rest calculation uses exported joint globals and inverse binds in glTF scene space; mesh-node transforms are not applied to skinning. No importer, native retargeting or runtime test. Review only; no source adoption.')
    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / 'rig-review.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    assert args.candidate.read_bytes() == raw and args.master.read_bytes() == original
    print(json.dumps({k: v for k, v in report.items() if k not in ('joint_influence', 'indexed_arrays_equal')}, indent=2))


if __name__ == '__main__':
    main()
