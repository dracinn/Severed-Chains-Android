"""Package only checked Shana/Lavitz v2 data for existing mesh/texture readers."""
import hashlib,json,shutil,struct,sys
from pathlib import Path
import numpy as np
ROOT=Path(__file__).resolve().parents[4]
for name in (sys.argv[1:] or ('Shana','Lavitz')):
    base=ROOT/'AI_Models'/name/'Field/Derivatives/native-bind-v2'
    manifest=json.loads((base/'manifest.json').read_text())
    for filename,digest in manifest['files'].items():
        assert Path(filename).name==filename and hashlib.sha256((base/filename).read_bytes()).hexdigest()==digest
    a=np.load(base/'source-arrays.npz');p=a['positions'].astype('<f4');n=a['normals'].astype('<f4');uv=a['uv'].astype('<f4');ids=a['indices'].astype('<u4');w=a['role_weights'].astype('<f4')
    out=base.parent/'runtime-v2';out.mkdir(parents=True,exist_ok=True)
    (out/'mesh.trls').write_bytes(struct.pack('<4I',0x534c5254,1,len(p),ids.size)+p.tobytes()+n.tobytes()+uv.tobytes()+ids.tobytes())
    (out/'native-weights.bin').write_bytes(struct.pack('<4I',0x57534c50,1,len(p),15)+w.tobytes())
    for filename in ('bind.json','basecolor.png'):shutil.copyfile(base/filename,out/filename)
    files={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in out.iterdir() if p.name!='manifest.json'}
    payload=dict(version=1,character=name.lower(),bind_version=2,source_sha256=manifest['source_sha256'],native_sha256=manifest['native_sha256'],baseline_commit='affcef0cba71819515fdf05521c1fedb1d7a92f0',vertices=len(p),triangles=ids.size//3,files=files)
    (out/'manifest.json').write_text(json.dumps(payload,indent=2))
    print(name,len(p),ids.size//3,'runtime-v2 prepared')
