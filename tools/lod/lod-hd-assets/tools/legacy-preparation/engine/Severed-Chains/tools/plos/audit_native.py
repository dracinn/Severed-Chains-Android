"""Inspect native Seles models without modifying extracted assets.

Produces diagnostic orthographic projections, not game-renderer screenshots.
Packet layout follows TmdObjTable1c/TmdObjLoader and CtmdTransformer.
"""
from pathlib import Path
import argparse, hashlib, json, math, struct
import numpy as np
from PIL import Image, ImageDraw

FILES = Path(r'X:\PSX\Severed_Chains_Windows\files')
def u32(b,o): return struct.unpack_from('<I',b,o)[0]
def sha(b): return hashlib.sha256(b).hexdigest()
def mapping(folder):
    return {int(k):(int(v.split(';')[0]),int(v.split(';')[1])) for k,v in (line.split('=') for line in (folder/'mrg').read_text().splitlines())}
def resolve(folder,index): return folder/str(mapping(folder)[index][0])
def rotation(v):
    x,y,z=np.array(v)*math.tau/4096
    cx,sx,cy,sy,cz,sz=math.cos(x),math.sin(x),math.cos(y),math.sin(y),math.cos(z),math.sin(z)
    return np.array([[cz,-sz,0],[sz,cz,0],[0,0,1]])@np.array([[cy,0,sy],[0,1,0],[-sy,0,cy]])@np.array([[1,0,0],[0,cx,-sx],[0,sx,cx]])
def model(path):
    b=path.read_bytes(); t=u32(b,0); assert u32(b,t)==0x41
    flags,n=struct.unpack_from('<II',b,t+4); assert flags==0, flags
    base=t+12; parts=[]
    for i in range(n):
        vo,nv,no,nn,po,nf,scale=struct.unpack_from('<7I',b,base+i*28)
        vertices=np.array([struct.unpack_from('<3h',b,base+vo+j*8) for j in range(nv)],float)
        faces=[];off=base+po;done=0
        while done<nf:
            # Disk TMD has one header per primitive; Models.updateTmdPacketIlen
            # groups headers only in runtime memory. Low 16 bits are olen/ilen.
            header=u32(b,off);off+=4;count=1;pid=header>>24
            quad=bool(pid&8);textured=bool(pid&4);lit=not(pid&1);gouraud=bool(pid&16);gradated=bool(header&0x40000)
            vc=4 if quad else 3
            normal=not(header&0x10000)
            size=vc*2+((vc if gouraud else 1)*2 if normal else 0)+(vc*4 if gradated or not lit else 4 if not textured else 0)+(vc*4 if textured else 0)
            size=(size+3)//4*4
            assert size == ((header >> 8) & 255)*4
            for j in range(count):
                p=b[off:off+size];off+=size;cursor=0;uv=[]
                if textured:
                    uv=[list(p[k*4:k*4+2]) for k in range(vc)];cursor=vc*4
                colour=[175,180,190]
                if gradated or not lit:
                    colour=list(p[cursor:cursor+3]);cursor+=vc*4
                elif not textured:
                    colour=list(p[cursor:cursor+3]);cursor+=4
                indices=[]
                for k in range(vc):
                    if lit and (gouraud or k==0):cursor+=2
                    indices.append(struct.unpack_from('<H',p,cursor)[0]);cursor+=2
                assert max(indices)<nv,(path,i,indices,nv)
                faces.append(dict(indices=indices,uv=uv,colour=colour,clut=struct.unpack_from('<H',p,2)[0] if textured else None))
            off=(off+3)//4*4;done+=count
        assert done==nf
        parts.append(dict(vertices=vertices,faces=faces,normal_count=nn,scale=scale))
    return b,parts
def animation(path):
    b=path.read_bytes();n,frames=struct.unpack_from('<HH',b,12)
    assert 16+(frames//2)*n*12<=len(b)
    poses=np.array([struct.unpack_from('<6h',b,16+k*12) for k in range(frames//2*n)]).reshape(frames//2,n,6)
    return b,poses
def texture(path,palette_row=0):
    b=path.read_bytes();assert u32(b,0)==16
    flags=u32(b,4);assert flags&8
    clen=u32(b,8);cx,cy,cw,ch=struct.unpack_from('<4H',b,12)
    pal=np.frombuffer(b,dtype='<u2',count=cw*ch,offset=20)
    pos=8+clen;_,_,w,h=struct.unpack_from('<4H',b,pos+4)
    raw=np.frombuffer(b,dtype=np.uint8,offset=pos+12,count=w*h*2).reshape(h,w*2)
    if flags&3==0:
        ids=np.stack((raw&15,raw>>4),axis=-1).reshape(h,w*4)
    elif flags&3==1:ids=raw
    else:raise ValueError(flags)
    colours=pal[ids+palette_row*cw];rgb=np.stack([(colours&31)*255//31,((colours>>5)&31)*255//31,((colours>>10)&31)*255//31],axis=-1).astype('uint8')
    return Image.fromarray(rgb),dict(flags=flags,clut=[cx,cy,cw,ch],size=[rgb.shape[1],h],sha256=sha(b))
def posed(parts,pose): return [p['vertices']@rotation(v[:3]).T+v[3:] for p,v in zip(parts,pose)]
def draw_model(draw,parts,vertices,box,tex=None,axes=(0,1,2),part_colours=False,labels=False):
    allv=np.concatenate(vertices);x,y,z=axes
    low,high=allv.min(0),allv.max(0);extent=np.maximum(high-low,1);scale=min((box[2]-box[0]-35)/extent[x],(box[3]-box[1]-55)/extent[y]);cx=(box[0]+box[2])/2;cy=(box[1]+box[3]+25)/2
    transformed=[np.column_stack((cx+(v[:,x]-(low[x]+high[x])/2)*scale,cy+(v[:,y]-(low[y]+high[y])/2)*scale)) for v in vertices]
    polys=[];palette=['#ee7766','#77bbdd','#eebb44','#88cc88','#cc88cc','#bb8855','#66cccc','#9999dd','#dddd77','#dd88aa']
    for i,(p,v,screen) in enumerate(zip(parts,vertices,transformed)):
        for face in p['faces']:
            ids=face['indices'];order=ids if len(ids)==3 else [ids[0],ids[1],ids[3],ids[2]]
            colour=face['colour']
            if tex is not None and face['uv']:
                uv=np.array(face['uv']).mean(0).astype(int);colour=tex.getpixel((int(uv[0])%tex.width,int(uv[1])%tex.height))
            colour=palette[i%len(palette)] if part_colours else tuple(colour)
            polys.append((v[ids,z].mean(),[tuple(screen[k]) for k in order],colour))
        if labels:
            xy=screen.mean(0);draw.text(tuple(xy),str(i),fill='white',stroke_width=1,stroke_fill='black')
    for _,points,colour in sorted(polys,key=lambda a:a[0]):draw.polygon(points,fill=colour,outline=(55,55,60))
    if labels:
        for i,s in enumerate(transformed):draw.text(tuple(s.mean(0)),str(i),fill='white',stroke_width=1,stroke_fill='black')
    return [low.tolist(),high.tolist()]

def raster(parts,vertices,tex,size=(460,600),palettes=None):
    """Orthographic diagnostic with native UV sampling; no engine lighting."""
    width,height=size;allv=np.concatenate(vertices);lo,hi=allv.min(0),allv.max(0)
    scale=min((width-50)/max(1,hi[0]-lo[0]),(height-50)/max(1,hi[1]-lo[1]))
    screen=[np.column_stack((width/2+(v[:,0]-(hi[0]+lo[0])/2)*scale,height/2+(v[:,1]-(hi[1]+lo[1])/2)*scale,v[:,2])) for v in vertices]
    rgb=np.full((height,width,3),[27,30,36],dtype=np.uint8);depth=np.full((height,width),-np.inf)
    for part,v in zip(parts,screen):
        for face in part['faces']:
            face_tex=palettes[(face['clut']>>6)&15] if palettes is not None and face['uv'] else tex
            ids=face['indices'];tris=[(0,1,2)] if len(ids)==3 else [(0,1,2),(1,3,2)]
            for tri in tris:
                a,b,c=v[[ids[i] for i in tri]];den=(b[1]-c[1])*(a[0]-c[0])+(c[0]-b[0])*(a[1]-c[1])
                if abs(den)<1e-9:continue
                xmin=max(0,int(min(a[0],b[0],c[0])));xmax=min(width-1,math.ceil(max(a[0],b[0],c[0])))
                ymin=max(0,int(min(a[1],b[1],c[1])));ymax=min(height-1,math.ceil(max(a[1],b[1],c[1])))
                if xmax<xmin or ymax<ymin:continue
                yy,xx=np.mgrid[ymin:ymax+1,xmin:xmax+1];xx=xx+.5;yy=yy+.5
                wa=((b[1]-c[1])*(xx-c[0])+(c[0]-b[0])*(yy-c[1]))/den
                wb=((c[1]-a[1])*(xx-c[0])+(a[0]-c[0])*(yy-c[1]))/den;wc=1-wa-wb
                zz=wa*a[2]+wb*b[2]+wc*c[2];region=depth[ymin:ymax+1,xmin:xmax+1]
                mask=(wa>=0)&(wb>=0)&(wc>=0)&(zz>region);region[mask]=zz[mask]
                target=rgb[ymin:ymax+1,xmin:xmax+1]
                if face['uv'] and face_tex is not None:
                    uv=np.array(face['uv'],dtype=float)[[*tri]]
                    uv[:,0]*=face_tex.width/64;uv[:,1]*=face_tex.height/112
                    u=np.clip(np.rint(wa*uv[0,0]+wb*uv[1,0]+wc*uv[2,0]).astype(int),0,face_tex.width-1);vv=np.clip(np.rint(wa*uv[0,1]+wb*uv[1,1]+wc*uv[2,1]).astype(int),0,face_tex.height-1)
                    target[mask]=np.array(face_tex)[vv[mask],u[mask]]
                else:target[mask]=face['colour']
    return Image.fromarray(rgb)

def plos_detail(out,report):
    refs=out.parent/'references';refs.mkdir(exist_ok=True)
    folder=FILES/'SECT/DRGN21.BIN/725';result={}
    for obj,label in [(3,'full-body'),(6,'upper-body')]:
        b,parts=model(resolve(folder,obj*33));tex,tm=texture(folder/'textures'/str(obj));tex.save(refs/f'plos-{label}-texture.png')
        row=next(r for r in report['packages']['725'] if r['object']==obj)
        # Ignore shared placeholder aliases outside this object's 33-file block.
        clips=[];seen=set()
        for package,other_obj in [(725,obj),(41,5 if obj==3 else 7)]:
            other=next(r for r in report['packages'][str(package)] if r['object']==other_obj)
            for clip in other['clips']:
                if other_obj*33<int(clip['resolved'])<(other_obj+1)*33 and clip['parts']==len(parts) and clip['sha256'] not in seen:
                    clips.append(dict(clip,package=package,object=other_obj));seen.add(clip['sha256'])
        result[label]={'model':row,'local_clips':clips,'parts':[],'poses':{}}
        sheet=Image.new('RGB',(1380,len(clips)*350),(27,30,36));d=ImageDraw.Draw(sheet)
        for ri,clip in enumerate(clips):
            clip_folder=FILES/'SECT/DRGN21.BIN'/str(clip['package'])
            _,pp=animation(resolve(clip_folder,clip['object']*33+clip['slot']+1))
            for col,key in enumerate([0,len(pp)//2,len(pp)-1]):
                vv=posed(parts,pp[key]);vv=[v@np.diag([-1,1,-1]) for v in vv]
                im=raster(parts,vv,tex,(460,320));sheet.paste(im,(col*460,ri*350+30))
                d.text((col*460+10,ri*350+8),f'{label} pkg {clip["package"]} slot {clip["slot"]} key {key}/{len(pp)-1}',fill='white')
            transformed=np.array([np.concatenate(posed(parts,p)) for p in pp]);assert np.isfinite(transformed).all()
            result[label]['poses'][f'{clip["package"]}/{clip["slot"]}']={'raw_zyx_rotation_translation':pp.tolist(),'bounds_all_keys':[transformed.min((0,1)).tolist(),transformed.max((0,1)).tolist()]}
        sheet.save(refs/f'plos-{label}-poses.png')
        _,pp=animation(resolve(folder,obj*33+1));vv=posed(parts,pp[0]);overview=Image.new('RGB',(1380,660),(27,30,36));draw=ImageDraw.Draw(overview)
        for col,rot in enumerate([np.diag([-1,1,-1]),np.eye(3)]):
            im=raster(parts,[v@rot for v in vv],tex);overview.paste(im,(col*460,35));draw.text((col*460+15,12),f'{label} slot 0 / key 0: '+('front' if col==0 else 'back'),fill='white')
        draw_model(draw,parts,vv,(920,35,1380,635),tex,part_colours=True,labels=True);draw.text((935,12),'Native part IDs (back)',fill='white')
        overview.save(refs/f'plos-{label}-reference.png')
        for i,(p,v) in enumerate(zip(parts,vv)):
            result[label]['parts'].append(dict(part=i,vertices=p['vertices'].tolist(),faces=p['faces'],reference_bounds=[v.min(0).tolist(),v.max(0).tolist()]))
    (out/'plos-native.json').write_text(json.dumps(result,indent=2))

def main():
    ap=argparse.ArgumentParser();ap.add_argument('--output',type=Path,required=True);args=ap.parse_args();out=args.output;out.mkdir(parents=True,exist_ok=True)
    report={'note':'Diagnostic projections use average face texture samples; not runtime appearance or confirmed anatomical labels.','packages':{}}
    for package in [725,41]:
        folder=FILES/'SECT/DRGN21.BIN'/str(package);mp=mapping(folder);count=(max(mp)+1)//33
        sheet=Image.new('RGB',(1200,math.ceil(count/5)*340),(27,30,36));d=ImageDraw.Draw(sheet);rows=[]
        for obj in range(count):
            path=resolve(folder,obj*33)
            try:b,parts=model(path)
            except (AssertionError,struct.error):continue
            ab,poses=animation(resolve(folder,obj*33+1));assert poses.shape[1]==len(parts)
            texpath=resolve(folder/'textures',obj) if obj in mapping(folder/'textures') else folder/'textures'/str(obj);tex=None;tm=None
            if texpath.exists():tex,tm=texture(texpath);tex.resize((tex.width*4,tex.height*4),Image.Resampling.NEAREST).save(out/f'{package}-obj{obj}-texture.png')
            col=obj%5;row=obj//5;box=(col*240,row*340,(col+1)*240,(row+1)*340)
            bounds=draw_model(d,parts,posed(parts,poses[0]),box,tex)
            d.text((box[0]+8,box[1]+6),f'{package}/{obj*33}  obj {obj}\n{len(parts)} parts',fill='white')
            clips=[]
            for slot in range(32):
                p=resolve(folder,obj*33+slot+1);bb,pp=animation(p)
                clips.append(dict(slot=slot,resolved=p.name,sha256=sha(bb),parts=pp.shape[1],keys=pp.shape[0]))
            rows.append(dict(object=obj,model=str(path),sha256=sha(b),bytes=len(b),part_count=len(parts),vertices=sum(len(p['vertices']) for p in parts),polygons=sum(len(p['faces']) for p in parts),triangles=sum(len(f['indices'])-2 for p in parts for f in p['faces']),bounds_first_key=bounds,texture=tm,clips=clips,part_sizes=[{'part':i,'vertices':len(p['vertices']),'polygons':len(p['faces'])} for i,p in enumerate(parts)]))
        sheet.save(out/f'{package}-model-sheet.png');report['packages'][str(package)]=rows
    root=(FILES/'SUBMAP/NEWROOT.RDT').read_bytes();report['cuts']={}
    for i in range(1024):
        early,late=struct.unpack_from('<HH',root,i*8)
        if early>>13==0 and (early&8191)*3+4 in [40,724]:report['cuts'][str(i)]=dict(environment=(early&8191)*3+4,assets=(early&8191)*3+5,scripts=(early&8191)*3+6)
    (out/'inventory.json').write_text(json.dumps(report,indent=2))
    plos_detail(out,report)
    targets={r['sha256']:r for r in report['packages']['725'] if r['object'] in [3,6]}
    sizes={r['bytes'] for r in targets.values()};matches=[]
    for path in (FILES/'SECT').glob('DRGN2*.BIN/*/*'):
        if path.name.isdigit() and path.is_file() and path.stat().st_size in sizes:
            h=sha(path.read_bytes())
            if h in targets:matches.append({'path':str(path),'sha256':h})
    (out/'identical-model-occurrences.json').write_text(json.dumps(matches,indent=2))
    print(json.dumps({'cuts':report['cuts'],'models':{k:[(r['object'],r['part_count'],r['vertices'],r['sha256'][:10]) for r in v] for k,v in report['packages'].items()}},indent=2))
if __name__=='__main__':main()
