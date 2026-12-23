"""Proportion-preserving source-rig field binding (Lavitz, Shana); borrow motion, not native joint positions."""
import hashlib,json,math,shutil,struct,sys
from pathlib import Path
import numpy as np
sys.dont_write_bytecode=True
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'plos'))
from inspect_authored_rig import load
from audit_native import FILES,resolve,animation,model,posed,rotation
ROOT=Path(__file__).resolve().parents[4]

def palette(bind,rotations,translations):
    scale=bind['scale'];piv=np.array(bind['source_pivots']);drivers=bind['native_drivers'];bases=np.array(bind['rotation_bases'])
    mapping=np.array(rotations)[drivers]@bases;positions=np.zeros_like(piv);done=set()
    for lim in bind.get('joint_limits',[]):  # cap the rotation of `joint` away from `reference` (e.g. wrist flexion), see prepare()
        rel=mapping[lim['reference']].T@mapping[lim['joint']];angle=math.acos(np.clip((np.trace(rel)-1)/2,-1,1));cap=math.radians(lim['max_degrees'])
        if angle>cap:
            if abs(math.sin(angle))>1e-6:axis=np.array([rel[2,1]-rel[1,2],rel[0,2]-rel[2,0],rel[1,0]-rel[0,1]])/(2*math.sin(angle))
            else:axis=np.sqrt(np.maximum((np.diag(rel)+1)/2,0));axis/=np.linalg.norm(axis)+1e-12
            k=np.array([[0,-axis[2],axis[1]],[axis[2],0,-axis[0]],[-axis[1],axis[0],0]]);mapping[lim['joint']]=mapping[lim['reference']]@(np.eye(3)+math.sin(cap)*k+(1-math.cos(cap))*k@k)
    def visit(j):
        if j in done:return
        parent=bind['parents'][j]
        if parent<0:positions[j]=np.array(bind['root_target'])+translations[bind.get('hips_part',8)]-np.array(bind['native_hips_reference'])
        else:visit(parent);positions[j]=positions[parent]+mapping[parent]@(piv[j]-piv[parent])*scale
        done.add(j)
    for j in range(len(piv)):visit(j)
    return mapping*scale,positions

def skin(bind,rotations,translations,a):
    linear,t=palette(bind,rotations,translations);piv=np.array(bind['source_pivots']);v=np.zeros_like(a['positions']);normal=np.zeros_like(a['normals'])
    for k in range(4):
        joint=a['source_joints'][:,k];w=a['source_weights'][:,k,None]
        v+=w*(np.einsum('nij,nj->ni',linear[joint],a['positions']-piv[joint])+t[joint])
        normal+=w*np.einsum('nij,nj->ni',np.linalg.inv(linear[joint]).transpose(0,2,1),a['normals'])
    normal/=np.linalg.norm(normal,axis=1)[:,None]
    return v,normal

SOURCE_FILES={'Albert38':'Albert - rigged.glb','Albert536':'Albert - rigged.glb','Albert329':'Albert - rigged.glb','Albert1136':'Albert - rigged.glb','Albert689':'Albert - rigged.glb','Albert869':'Albert - rigged.glb','Lavitz':'Lavitz - rigged.glb','Shana':'Shana - v2.glb','Haschel':'Haschel - v2.glb','Haschel452':'Haschel - v2.glb','Meru641':'Meru - Animated and Rigged.glb','Meru968':'Meru - Animated and Rigged.glb','Meru809':'Meru - Animated and Rigged.glb','Meru686':'Meru - Animated and Rigged.glb','Meru190':'Meru - Animated and Rigged.glb','Meru197':'Meru - Animated and Rigged.glb','Haschel95':'Haschel - v2.glb','Rose121W2':'Rose - V3 - Walk animation included.glb','AlbertPrison':'Albert - prisoner - kneeling.glb','AlbertPrison3':'Albert - Prisoner 3.glb','Shana30W':'Shana - v2.glb','Haschel923':'Haschel - v2.glb','Haschel809':'Haschel - v2.glb','Kongol':'Kongol - Rigged.glb','Miranda':'Miranda - Rigged.glb','Meru':'Meru - Animated and Rigged.glb','Rose':'Rose - V3 - Walk animation included.glb','Lavitz112':'Lavitz - rigged.glb','Lavitz656':'Lavitz - rigged.glb','Shana114':'Shana - v2.glb','Rose118':'Rose - V3 - Walk animation included.glb','Rose121':'Rose - V3 - Walk animation included.glb','Rose121W':'Rose - V3 - Walk animation included.glb','Shana121':'Shana - v2.glb','Kongol107':'Kongol - Rigged.glb','Kongol96':'Kongol - Rigged.glb','Miranda174':'Miranda - Rigged.glb','Miranda180':'Miranda - Rigged.glb','Miranda848':'Miranda - Rigged.glb','Miranda423W':'Miranda - Rigged.glb'}
FOOT_PLANT={'Rose','Rose118','Rose121','Rose121W','Rose121W2','Shana','Shana114','Shana121','Shana30W'}  # idle foot plant (removes root sway that reads as floating); see cut118-hd-v1/foot-float
WRIST_LIMIT_DEGREES={'Meru':25,'Meru641':25,'Meru968':25,'Meru809':25,'Meru686':25,'Meru190':25,'Meru197':25}  # per character: max rotation of hand/finger joints away from the forearm
ARCHIVES={'Albert1136':'DRGN22.BIN','Albert869':'DRGN22.BIN','Meru641':'DRGN22.BIN','Meru968':'DRGN22.BIN','Meru809':'DRGN22.BIN','Meru686':'DRGN22.BIN','Meru190':'DRGN23.BIN','Meru197':'DRGN23.BIN','Haschel923':'DRGN22.BIN','Haschel809':'DRGN22.BIN','Rose':'DRGN23.BIN','Meru':'DRGN23.BIN','Kongol':'DRGN23.BIN','Miranda':'DRGN23.BIN','Miranda174':'DRGN23.BIN','Miranda180':'DRGN23.BIN','Miranda848':'DRGN24.BIN','Miranda423W':'DRGN23.BIN'}  # default DRGN21.BIN

def prepare(who='Lavitz',out=None):
    base=ROOT/f'AI_Models/{who}/Field/Derivatives/native-bind-v2';a=np.load(base/'source-arrays.npz');old=json.loads((base/'bind.json').read_text())
    previous=json.loads((base/'manifest.json').read_text())
    for filename,digest in previous['files'].items():
        assert Path(filename).name==filename and hashlib.sha256((base/filename).read_bytes()).hexdigest()==digest
    source=ROOT/f'AI_Models/{who}/Field/Source/{SOURCE_FILES[who]}';raw,doc,acc,_=load(source);assert hashlib.sha256(raw).hexdigest()==old['source_sha256']
    primitive=doc['meshes'][0]['primitives'][0]
    for field,attribute in [('positions','POSITION'),('normals','NORMAL'),('uv','TEXCOORD_0'),('source_joints','JOINTS_0'),('source_weights','WEIGHTS_0')]:
        source_field=acc(primitive['attributes'][attribute]);cleaned={v for v,_ in old.get('stray_vertex_cleanup',[])}
        if field in ('source_joints','source_weights'):cleaned|=set(old.get('weight_repair',{}).get('vertices',[]))  # documented repair_weights.py region
        differing=set(np.flatnonzero((a[field]!=source_field).reshape(len(source_field),-1).any(1)).tolist())
        assert differing<=cleaned,(field,sorted(differing-cleaned)[:5])  # only the documented stray-vertex cleanup may differ
    assert np.array_equal(a['indices'],acc(primitive['indices']))
    s=doc['skins'][0];names=[doc['nodes'][n]['name'].split(':')[-1] for n in s['joints']];ib=acc(s['inverseBindMatrices']).astype(float).reshape(-1,4,4).transpose(0,2,1);piv=np.linalg.inv(ib)[:,:3,3]
    node_parents={child:i for i,n in enumerate(doc['nodes']) for child in n.get('children',[])};joint_index={node:i for i,node in enumerate(s['joints'])};parents=[]
    for node in s['joints']:
        parent=node_parents.get(node)
        while parent is not None and parent not in joint_index:parent=node_parents.get(parent)
        parents.append(-1 if parent is None else joint_index[parent])
    if 'neutral_bone' in names:parents[names.index('neutral_bone')]=names.index('Hips')  # Haschel: stationary stray root, unreferenced after cleanup
    assert parents.count(-1)==1 and parents[names.index('Hips')]==-1
    roles=np.array(old['source_joint_roles']);roles[names.index('LeftShoulder')]=2;roles[names.index('RightShoulder')]=2
    part_of_role=np.array(old['native_drivers'])  # role -> native part (identity for 15-part models; Kongol has 17 parts)
    bases=[]
    for role in roles:
        u,_,vt=np.linalg.svd(np.array(old['source_to_part_linears'])[role]);r=u@vt;assert np.linalg.det(r)>0;bases.append(r)
    scale=float(np.cbrt(np.linalg.det(np.array(old['source_to_part_linears'])[2])))
    folder=FILES/'SECT'/ARCHIVES.get(who,'DRGN21.BIN')/str(old['bank']);index=old['model'];_,poses=animation(resolve(folder,index*33+1));ref=poses[0];rotations=np.array([rotation(p[:3]) for p in ref]);global_linear=rotations[part_of_role[8]]@np.array(old['source_to_part_linears'])[8]
    hips_part=int(part_of_role[8])  # 8 for the 15/17-part layouts; Meru's hips are part 26 (part 8 is a ponytail piece)
    offset=ref[hips_part,3:]-global_linear@np.array(old['source_pivots'])[8]
    bind=dict(version=3,mode='source_rig_preserve_lengths',source_sha256=old['source_sha256'],native_sha256=old['native_sha256'],joint_names=names,parents=parents,source_pivots=piv.tolist(),native_drivers=part_of_role[roles].tolist(),rotation_bases=np.array(bases).tolist(),scale=scale,root_target=(global_linear@piv[names.index('Hips')]+offset).tolist(),native_hips_reference=ref[hips_part,3:].tolist(),intent='Preserve source proportions and weights. Native actor scripts/root authoritative; native part rotations suggest action. No native endpoint matching or per-bone scaling.')
    if hips_part!=8:bind['hips_part']=hips_part  # only when different, so existing payloads stay byte-identical
    if who in WRIST_LIMIT_DEGREES:  # native hand blocks sit ~80 deg off the forearm (hands on hips); keep the HD wrist natural
        limits=[]
        for role,fore in ((5,'LeftForeArm'),(6,'RightForeArm')):
            limits+=[dict(joint=int(j),reference=names.index(fore),max_degrees=WRIST_LIMIT_DEGREES[who]) for j in np.flatnonzero(roles==role)]
        bind['joint_limits']=limits
    # One reference standing placement, never per-frame foot locking or root edits.
    _,parts=model(resolve(folder,index*33));native_floor=np.concatenate(posed(parts,ref))[:,1].max();vertices,_=skin(bind,rotations,ref[:,3:].astype(float),a)
    bind['root_target'][1]+=float(native_floor-vertices[:,1].max())
    if who in FOOT_PLANT:  # idle foot plant reference: foot joints at the reference standing pose (frame 0 of the idle clip); applied at runtime only while the feet are near this level
        _,t0=palette(bind,rotations,ref[:,3:].astype(float));fj=[i for i,n in enumerate(names) if n in ('LeftFoot','RightFoot','LeftToe_End','RightToe_End')]
        bind['foot_plant']=dict(joints=fj,reference=[float(t0[fj,0].mean()),float(t0[fj,1].max()),float(t0[fj,2].mean())],range=6.0)
    out=Path(out) if out else base.parent/'runtime-rig-v3';out.mkdir(parents=True,exist_ok=True)
    (out/'bind.json').write_text(json.dumps(bind,indent=2))
    for name in ('mesh.trls','basecolor.png'):shutil.copyfile(base.parent/'runtime-v2'/name,out/name)
    joints=a['source_joints'].astype('<i4');weights=a['source_weights'].astype('<f4')
    (out/'native-weights.bin').write_bytes(struct.pack('<5I',0x52574754,1,len(joints),4,len(names))+joints.tobytes()+weights.tobytes())
    manifest=dict(version=1,character=who.lower(),bind_version=3,source_sha256=old['source_sha256'],native_sha256=old['native_sha256'],baseline_commit='affcef0cba71819515fdf05521c1fedb1d7a92f0',vertices=len(joints),triangles=a['indices'].size//3,files={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in out.iterdir() if p.name!='manifest.json'})
    (out/'manifest.json').write_text(json.dumps(manifest,indent=2));print(f'Prepared {who} source rig:',len(names),'joints; fixed source bone lengths; original 4-slot weights')
    return bind,a

if __name__=='__main__':prepare(*(sys.argv[1:2] or ['Lavitz']),*(sys.argv[2:3]))
