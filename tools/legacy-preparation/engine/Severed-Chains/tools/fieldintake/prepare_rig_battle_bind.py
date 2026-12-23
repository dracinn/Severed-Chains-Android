"""Battle rig (source-rig preserve-lengths, bind v3) for the ACCEPTED field Lavitz and Albert against their native battle models. Claude 2026-11-23.
Generalisation of prepare_shana_battle_bind.py (method = prepare_lavitz_rig.py); the HD mesh, weights, skeleton and texture are reused byte-identically from the field runtime-rig-v3.

Native battle layouts (verified with tools/fieldintake/discover_battle_layout.py: limb chains by proximity, left side by the chest frame for Lavitz, by chain consistency and the
spear-hand for Albert):
  Lavitz (char 1, 16 parts, files/characters/lavitz/models/combat/32): 0/1 forearms, 2 chest, 3 SPEAR, 4/5 feet, 6/7 hands, 8 head, 9 pelvis, 10/11 shins, 12/13 upper arms, 14/15 thighs
  Albert (char 5, 21 parts): 0/1 forearms, 2 chest, 3 SPEAR, 4/5 feet, 6/7 hands, 8 head, 9 pelvis, 10-14 cape pieces (not skeleton drivers), 15/16 shins, 17/18 upper arms, 19/20 thighs
First of each pair = the character's left. Role order: LeftForeArm RightForeArm Spine1 LeftFoot RightFoot LeftHand RightHand Neck Hips LeftLeg RightLeg LeftArm RightArm LeftUpLeg RightUpLeg.
Usage: python -I tools/fieldintake/prepare_rig_battle_bind.py lavitz|albert|haschel|kongol|miranda|meru|rose
"""
import hashlib, json, shutil, sys
from pathlib import Path

import numpy as np

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "plos"))
sys.path.insert(0, str(HERE))
from audit_native import FILES, animation, model, resolve, rotation  # noqa: E402
from prepare_lavitz_rig import palette, skin  # noqa: E402

ROOT = Path("X:/PSX/Dart Remaster Workspace")
BASELINE = "affcef0cba71819515fdf05521c1fedb1d7a92f0"
CHAINS = {0: 5, 1: 6, 9: 3, 10: 4, 11: 0, 12: 1, 13: 9, 14: 10}  # role -> child role
CONFIG = {
    "lavitz": dict(field="Lavitz112", native="lavitz", name="Lavitz", drivers=[0, 1, 2, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15], hips=9, parts=16, spear=3, axes="geometry"),
    "albert": dict(field="Albert689", native="albert", name="Albert", drivers=[0, 1, 2, 4, 5, 6, 7, 8, 9, 15, 16, 17, 18, 19, 20], hips=9, parts=21, spear=3),
    # Haschel (char 4, 17 parts, files/characters/haschel/models/combat/32), verified with discover_battle_layout.py (PASS): 0/1 forearms, 2 chest, 3/4 feet, 5/6 hands, 7 head,
    # 8/9 two 4-vertex head accessories (not drivers), 10 pelvis, 11/12 shins, 13/14 upper arms, 15/16 thighs. Fights with his fists: no prop.
    "haschel": dict(field="Haschel", native="haschel", name="Haschel", drivers=[0, 1, 2, 3, 4, 5, 6, 7, 10, 11, 12, 13, 14, 15, 16], hips=10, parts=17, spear=None, archive="DRGN21.BIN"),
    # Kongol (char 7, 18 parts, files/characters/kongol/models/combat/32), verified (PASS): 0/1 forearms, 2 chest, 3/4 feet, 5/6 hands, 7 head, 8 pelvis, 9 AXE (100 units from the
    # right hand), 10/11 static shoulder pauldrons (no source role), 12/13 shins, 14/15 upper arms, 16/17 thighs. The field rig is Kongol (#148, DRGN23 bank 398 model 6).
    # Miranda (char 8, 19 parts, files/characters/miranda/models/combat/32): 0/1 forearms, 2/3/4 BOW (limb A, grip, limb B; 72 units from part 9), 5 hair accessory, 6 chest,
    # 7/8 feet, 9/10 hands, 11 head, 12 pelvis, 13/14 shins, 15/16 upper arms, 17/18 thighs. The chain check passes; the chest/pelvis frame rule is not usable for her (frames rotated),
    # so the left/right order (first of each pair = left, as for every other character) is confirmed by the bow hand (part 9 holds the bow, like Shana's first-of-pair hand) and by the render.
    "miranda": dict(field="Miranda", native="miranda", name="Miranda", drivers=[0, 1, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18], hips=12, parts=19, spear=None, archive="DRGN23.BIN"),
    # Meru (char 6, 22 parts, files/characters/meru/models/combat/32): 0/1 forearms, 2 chest, 3/4 feet, 5 flat cloth panel (hidden), 6/7 hands, 8 head, 9/10/11 head accessories (hidden),
    # 12 pelvis/skirt, 13/14 hanging cloth (hidden), 15/16 shins, 17/18 upper arms, 19/20 thighs, 21 HAMMER (63 units from part 7: held in the second-of-pair hand). Chains pass; the chest-frame
    # rule is unusable for her, so first-of-pair = left is confirmed numerically (HD hand centroids vs native hand parts) in the Meru report.
    "meru": dict(field="Meru", native="meru", name="Meru", drivers=[0, 1, 2, 3, 4, 6, 7, 8, 12, 15, 16, 17, 18, 19, 20], hips=12, parts=22, spear=21, archive="DRGN23.BIN"),
    # Rose (char 3, 19 parts, files/characters/rose/models/combat/32): 0/1 forearms, 2 chest, 3/4 hair/neck accessories (hidden), 5/6 feet, 7 flat head accessory (hidden), 8/9 hands,
    # 10 head, 11 pelvis/skirt, 12/13 shins, 14/15 upper arms, 16/17 thighs, 18 RAPIER (88 units from part 9: held in the second-of-pair hand). Chains pass; the chest-frame rule is unusable
    # (left offsets of several pairs are tiny at the reference pose), so first-of-pair = left is confirmed numerically (HD hand centroids vs native hand parts) in the Rose report.
    "rose": dict(field="Rose", native="rose", name="Rose", drivers=[0, 1, 2, 5, 6, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17], hips=11, parts=19, spear=18, archive="DRGN23.BIN", axes="geometry"),
    "kongol": dict(field="Kongol", native="kongol", name="Kongol", drivers=[0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 13, 14, 15, 16, 17], hips=8, parts=18, spear=9, archive="DRGN23.BIN"),
}


def sha(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def frame(d, forward):
    x = np.array(d, float)
    x /= np.linalg.norm(x)
    y = np.array(forward, float)
    y -= x * np.dot(x, y)
    y /= np.linalg.norm(y)
    return np.column_stack((x, y, np.cross(x, y)))


def fingerprint(parts):
    h = hashlib.sha256()
    for p in parts:
        h.update(";".join("%d,%d,%d" % tuple(int(c) for c in v) for v in p["vertices"]).encode() + b"|")
    return h.hexdigest()


def main():
    who = sys.argv[1]
    cfg = CONFIG[who]
    drivers, hips_part, spear = cfg["drivers"], cfg["hips"], cfg["spear"]
    base = ROOT / f"AI_Models/{cfg['field']}/Field/Derivatives"
    out = ROOT / f"AI_Models/{cfg['name']}/Battle/Derivatives/battle-rig-v1"
    native = FILES / "characters" / cfg["native"] / "models" / "combat"
    native_sha = sha(native / "32")
    nb = json.loads((base / "native-bind-v2/bind.json").read_text())
    rig = json.loads((base / "runtime-rig-v3/bind.json").read_text())
    if nb["source_sha256"] != rig["source_sha256"]:
        raise SystemExit("field bind sources differ")
    a = dict(np.load(base / "native-bind-v2/source-arrays.npz"))
    archive = cfg.get("archive", "DRGN22.BIN" if cfg["field"] in ("Albert869",) else "DRGN21.BIN")
    folder = FILES / "SECT" / archive / str(nb["bank"])
    _, fposes = animation(resolve(folder, nb["model"] * 33 + 1))
    frot = np.array([rotation(p[:3]) for p in fposes[0]])
    flin = np.array(nb["source_to_part_linears"])
    field_drivers = np.array(nb["native_drivers"])
    gl_field = frot[field_drivers[8]] @ flin[8]
    scale_field = float(np.cbrt(np.linalg.det(gl_field)))
    axes = gl_field / scale_field
    _, parts = model(native / "32")
    if len(parts) != cfg["parts"]:
        raise SystemExit(f"{who}: expected {cfg['parts']} battle parts, found {len(parts)}")
    clips = {c: animation(native / c)[1] for c in ["0", "1", "5", "10", "11", "14", "29"]}
    ref = clips["0"][0]
    R = np.array([rotation(p[:3]) for p in ref])
    t = ref[:, 3:].astype(float)
    allposes = np.concatenate(list(clips.values()))
    body = sorted(set(drivers))
    nativev = np.concatenate([parts[i]["vertices"] @ R[i].T + t[i] for i in body])
    height = float(np.ptp(nativev[:, 1]))
    scale = height / float(np.ptp(a["positions"][:, 1]))
    gl = axes * scale
    piv15 = np.array(nb["source_pivots"])
    constraints = {c["role"]: c for c in nb["endpoint_constraints"]}
    linears, records = [], []
    for r in range(15):
        pr = drivers[r]
        if r in CHAINS:
            cr = CHAINS[r]
            pc = drivers[cr]
            endpoints = np.array([rotation(p[pr, :3]).T @ (p[pc, 3:].astype(float) - p[pr, 3:].astype(float)) for p in allposes])
            end = np.median(endpoints, axis=0)
            axis_note = None
            if cfg.get("axes") == "geometry":
                # Bone direction from the part's own geometry (principal axis of its local vertices) oriented toward the child's centroid at the reference pose: the part origins of this
                # model are not joints (shin origin at the ankle, upper arm origin mid-bone), so child-origin offsets are not a rigid bone vector.
                vp = parts[pr]["vertices"].astype(float)
                mp = vp.mean(0)
                u = np.linalg.svd(vp - mp, full_matrices=False)[2][0]
                wc = parts[pc]["vertices"].astype(float) @ R[pc].T + t[pc]
                to_child = R[pr].T @ (wc.mean(0) - t[pr]) - mp
                if np.dot(u, to_child) < 0:
                    u = -u
                angle = float(np.degrees(np.arccos(np.clip(np.dot(u, to_child) / np.linalg.norm(to_child), -1, 1))))
                end = u * np.linalg.norm(to_child)
                axis_note = dict(axis_local=u.tolist(), angle_to_child_centroid_deg=angle, length=float(np.linalg.norm(to_child)))
            d = np.array(constraints[r]["source_endpoint"]) - piv15[r]
            sf = frame(d, [0, 0, 1])
            tf = frame(end, R[pr].T @ np.array([0, 0, -1.0]))
            stretch = np.linalg.norm(end) / np.linalg.norm(d)
            linears.append(tf @ np.diag([stretch, scale, scale]) @ sf.T)
            records.append(dict(role=r, native_part=pr, native_child=pc, axial_scale=float(stretch), endpoint_rms_variation=float(np.sqrt(np.mean((endpoints - end) ** 2))), geometry_axis=axis_note))
        else:
            linears.append(R[pr].T @ gl)
    roles = np.array(nb["source_joint_roles"])
    names = rig["joint_names"]
    roles[names.index("LeftShoulder")] = 2
    roles[names.index("RightShoulder")] = 2
    bases = []
    for role in roles:
        u, _, vt = np.linalg.svd(linears[role])
        rr = u @ vt
        assert np.linalg.det(rr) > 0
        bases.append(rr)
    bscale = float(np.cbrt(np.linalg.det(linears[2])))
    hips_joint = names.index("Hips")
    piv = np.array(rig["source_pivots"])
    offset = t[hips_part] - gl @ piv15[8]
    bind = dict(version=3, mode="source_rig_preserve_lengths", source_sha256=rig["source_sha256"], native_sha256=native_sha, native_parts=cfg["parts"], hips_part=hips_part,
                joint_names=names, parents=rig["parents"], source_pivots=piv.tolist(), native_drivers=[drivers[r] for r in roles.tolist()], rotation_bases=np.array(bases).tolist(),
                scale=bscale, root_target=(gl @ piv[hips_joint] + offset).tolist(), native_hips_reference=t[hips_part].tolist(),
                intent="Battle: native part rotations drive the accepted field skeleton (source proportions and weights preserved); native root once at queue.",
                native_fingerprint=fingerprint(parts), native_body_height=height, spear_part=spear, role_fit=records)
    verts, _ = skin(bind, np.array([rotation(p[:3]) for p in ref]), t, a)
    floor = float(nativev[:, 1].max())
    bind["root_target"][1] += floor - float(verts[:, 1].max())
    out.mkdir(parents=True, exist_ok=True)
    (out / "bind.json").write_text(json.dumps(bind, indent=2))
    for name in ("mesh.trls", "basecolor.png", "native-weights.bin"):
        shutil.copyfile(base / "runtime-rig-v3" / name, out / name)
        if sha(out / name) != sha(base / "runtime-rig-v3" / name):
            raise SystemExit("copy mismatch " + name)
    rm = json.loads((base / "runtime-rig-v3/manifest.json").read_text())
    manifest = dict(version=1, character=cfg["native"], bind_version=3, source_sha256=rig["source_sha256"], native_sha256=native_sha, baseline_commit=BASELINE, vertices=rm["vertices"], triangles=rm["triangles"],
                    files={n: sha(out / n) for n in ("mesh.trls", "basecolor.png", "native-weights.bin", "bind.json")}, parent_field_rig=str(base / "runtime-rig-v3"), parent_manifest_sha256=sha(base / "runtime-rig-v3/manifest.json"),
                    status="Development candidate; battle rig of the accepted field " + cfg["name"] + "; not visually accepted in battle")
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2))
    print(json.dumps(dict(who=who, output=str(out), scale=bscale, scale_field=scale_field, height=height, stretch=[round(r["axial_scale"] / scale, 3) for r in records],
                          rms=[round(r["endpoint_rms_variation"], 2) for r in records], geometry_axes=[(r["role"], r["native_part"], r["geometry_axis"]["axis_local"], round(r["geometry_axis"]["angle_to_child_centroid_deg"], 1)) for r in records if r["geometry_axis"]], native_sha=native_sha, fingerprint=bind["native_fingerprint"], ground_shift=floor - float(verts[:, 1].max())), indent=1))


if __name__ == "__main__":
    main()
