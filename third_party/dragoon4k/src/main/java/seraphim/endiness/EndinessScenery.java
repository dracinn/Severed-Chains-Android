package seraphim.endiness;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.core.gpu.Gpu;
import legend.core.gpu.GpuCommand;
import legend.core.renderer.*;
import legend.game.modding.events.RenderEvent;
import legend.game.tmd.TmdObjLoader;
import legend.game.wmap.WMap;
import legend.game.wmap.WmapStatics;
import legend.lodmod.characters.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import seraphim.pixel.Art.Access;
import java.util.*;

import static legend.core.GameEngine.GPU;
import static legend.core.GameEngine.RENDERER;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.Scus94491BpeSegment_800b.gameState_800babc8;

/** Substitutes only the material of retail world draws. Original primitives,
 * lighting, haze colours, blend modes, movement and animation remain in SC. */
@Mod(id="endiness_scenery",version="^3.0.0")
public final class EndinessScenery {
    private static final Logger LOG=LogManager.getLogger(EndinessScenery.class);
    private static final int STRIDE=TmdObjLoader.VERTEX_SIZE;
    private static final boolean TRACE=Boolean.getBoolean("endiness.trace");
    private final Map<String,Texture> textures=new HashMap<>();
    private final Set<String> failed=new HashSet<>();
    private final Map<MeshObj,Material> converted=new WeakHashMap<>();
    private Access batch,object;
    private WMap scene;
    private int continent=-1;
    private String prefix,thumbnail,leader;
    private enum Sheet { TERRAIN, PROPS, PLAYER, SHIP, COOLON, SPHERE, MAP, THUMB }
    private record Material(Sheet sheet,String name) {}

    public EndinessScenery() {
        try {
            batch=new Access(RenderEngine.class,"mainBatch",RenderBatch.class);
            object=new Access(QueuedModel.class,"obj",Obj.class);
            GameEngine.EVENTS.register(this);
        } catch(ReflectiveOperationException | RuntimeException ex) {
            LOG.warn("Unsupported world renderer, retaining original textures",ex);
        }
    }

    @EventListener public void render(RenderEvent event) {
        WMap active=currentEngineState_8004dd04 instanceof WMap map?map:null;
        int region=active==null||active.mapState_800c6798.continent_00==null?-1:active.mapState_800c6798.continent_00.continentNum;
        if(active!=scene || region!=continent) {
            textures.values().forEach(Texture::delete);
            textures.clear();
            failed.clear();
            if(active!=scene)converted.clear();
            sphere=null;
            scene=active;
            continent=region;
            prefix="Map model DRGN0/"+(5705+region)+" obj ";
            leader=thumbnail=null;
        }
        if(scene==null || region<0 || region>7)return;
        var queue=(RenderBatch)batch.get(RENDERER);
        for(int i=0;i<queue.modelPool.size();i++)bind(queue.modelPool.get(i),false);
        // WMap.overlayTick queues location pictures after RenderEvent.
        // GPU.endFrame runs these commands before SC draws the batch.
        GPU.queueCommand(0,overlays);
    }

    private final GpuCommand overlays=new GpuCommand() {
        @Override public void render(Gpu gpu) {
            if(scene==null||scene!=currentEngineState_8004dd04)return;
            var queue=(RenderBatch)batch.get(RENDERER);
            for(int i=0;i<queue.orthoPool.size();i++)bind(queue.orthoPool.get(i),true);
        }
    };

    private void release(String key) {
        if(key!=null) {
            var old=textures.remove(key);
            if(old!=null)old.delete();
        }
    }

    private void bind(QueuedModel<?,?> q,boolean ortho) {
        if(!(object.get(q) instanceof MeshObj obj) || !obj.hasTexture())return;
        var material=converted.get(obj);
        if(material==null) {
            material=identify(obj,ortho);
            if(material==null)return;
        }
        if(failed.contains(material.name))return;
        try {
            var texture=textures.get(material.name);
            if(texture==null) {
                texture=load(material.name);
                textures.put(material.name,texture);
                if(material.sheet==Sheet.THUMB) {
                    release(thumbnail); thumbnail=material.name;
                } else if(material.sheet==Sheet.PLAYER) {
                    release(leader); leader=material.name;
                }
            }
            if(!converted.containsKey(obj)) {
                // Check all layers before editing any. Other mods can supply
                // their own PNGs in place of one or more model parts.
                if(!remap(obj,material,false))return;
                remap(obj,material,true);
                converted.put(obj,material);
                if(TRACE)LOG.info("Bound {} to {}",material.name,obj.name);
            }
            if(material.sheet==Sheet.SPHERE)scrollSphere(obj);
            q.texture(texture);
        } catch(IOException | RuntimeException ex) {
            if(failed.add(material.name))LOG.warn("World material unavailable = {}",material.name,ex);
        }
    }

    private Material identify(MeshObj obj,boolean ortho) {
        String name=obj.name;
        if(ortho) {
            if(name.equals("World Map Background MCQ"))return new Material(Sheet.MAP,"5696");
            if(!name.equals("PopupThumbnail"))return null;
            int location=scene.mapState_800c6798.locationIndex_10;
            if(location<0||location>=WmapStatics.locations_800f0e34.length)return null;
            int place=WmapStatics.locations_800f0e34[location].placeIndex_02;
            if(place<0||place>=WmapStatics.places_800f0234.length)return null;
            int file=WmapStatics.places_800f0234[place].fileIndex_04;
            return file>=0&&file<40?new Material(Sheet.THUMB,Integer.toString(5655+file)):null;
        }
        if(name.startsWith(prefix)) {
            // Part 0 is the animated ocean, reserved for WorldFX.
            if(name.endsWith(" obj 0"))return null;
            for(var mesh:obj.meshes) {
                var v=mesh.vertices();
                for(int j=0;j+STRIDE<=v.length;j+=STRIDE) {
                    if(((int)v[j+15]&2)==0)continue;
                    return switch((int)v[j+9]>>>7&3) {
                        case 0 -> new Material(Sheet.PROPS,"props-"+continent);
                        case 1 -> new Material(Sheet.TERRAIN,"terrain-"+continent);
                        default -> null;
                    };
                }
            }
        }
        // WMap initializes all four models with TmdObjLoader.fromModel.
        // A lazily recreated part instead carries its original container name.
        if(name.startsWith("WmapEntityModel (index 1) part ")||name.startsWith("DRGN0/5715 obj "))return new Material(Sheet.SHIP,"avatar-1");
        if(name.startsWith("WmapEntityModel (index 2) part ")||name.startsWith("DRGN0/5716 obj "))return new Material(Sheet.COOLON,"avatar-2");
        if(name.startsWith("WmapEntityModel (index 3) part ")||name.startsWith("DRGN0/5717 obj "))return new Material(Sheet.SPHERE,"avatar-3");
        if(!name.startsWith("WmapEntityModel (index 0) part ")&&!name.startsWith("Player model obj "))return null;
        var first=gameState_800babc8.getCharacterBySlot(0);
        if(first==null)return null;
        String actor=switch(first.template) {
            case AlbertTemplate a -> "albert";
            case HaschelTemplate h -> "haschel";
            case KongolTemplate k -> "kongol";
            case LavitzTemplate l -> "lavitz";
            case MeruTemplate m -> "meru";
            case MirandaTemplate m -> "miranda";
            case RoseTemplate r -> "rose";
            case ShanaTemplate s -> "shana";
            default -> null; // preserve GlobalDart and custom party members
        };
        return actor==null?null:new Material(Sheet.PLAYER,"leader-"+actor);
    }

    private boolean remap(MeshObj obj,Material material,boolean commit) {
        boolean any=false;
        for(var mesh:obj.meshes) {
            float[] v=mesh.vertices();
            if(v.length%STRIDE!=0)return false;
            boolean changed=false;
            for(int j=0;j<v.length;j+=STRIDE) {
                if(((int)v[j+15]&2)==0)continue;
                int page=(int)v[j+9],clut=(int)v[j+10],bpp=(page>>>7)&3;
                if(bpp!=((material.sheet==Sheet.TERRAIN||material.sheet==Sheet.THUMB)?1:0))return false;
                float u=v[j+7],y=v[j+8],w=64,h=112,mid=.5f;
                switch(material.sheet) {
                    case MAP -> {
                        if(v.length!=320*4*STRIDE)return false;
                        u=v[j];y=v[j+1];w=320;h=256;mid=0;
                    }
                    case THUMB -> {
                        if(clut!=32560 || (page&31)!=23)return false;
                        w=120;h=90;mid=0;
                    }
                    case TERRAIN -> {
                        // Fold the 1024 x 256 source surface between two
                        // complete columns of 128px TIMs for 4K hardware.
                        u+=((page&15)-8)*128;
                        if(u>=512){u-=512;y+=256;}
                        // At a shared edge the authored UVs are 127 and 0.
                        // Meet at the facing HD texel centres. Sampling the
                        // middle of each PSX texel would skip seven HD pixels.
                        u=terrainUv(u);
                        y=terrainUv(y);
                        mid=0;
                        w=h=512;
                    }
                    case PROPS -> {
                        u+=((page&15)-5)*256;
                        // Three Tiberoa quads straddle the PSX U byte boundary
                        // in the 16px TIM at DRGN0/5699/14.
                        if(continent==2&&clut==31285&&u==7)u+=256;
                        if(u>=512) {
                            u-=512;
                            if(y>=128){u+=256;y-=128;}
                            y+=256;
                        }
                        w=512;h=384;
                    }
                    case SHIP -> u-=64;
                    case COOLON -> u-=128;
                    case SPHERE -> y-=128;
                    case PLAYER -> {
                        if(material.name.equals("leader-miranda")) {
                            w=128;
                            if((clut>>>6&15)==0)u+=64;
                        }
                    }
                }
                if(u<0||y<0||u+mid>w||y+mid>h)return false;
                any=changed=true;
                if(commit) {
                    v[j+7]=(u+mid)/w;
                    v[j+8]=(y+mid)/h;
                    v[j+9]=page|0x180;
                }
            }
            if(commit&&changed)mesh.update();
        }
        return any;
    }

    private static float terrainUv(float uv) {
        return uv+switch((int)uv&127) {
            case 0 -> .0625f;
            case 127 -> .9375f;
            default -> .5f;
        };
    }

    // DRGN0/5717 scrolls only the top-left 32x32 tile. Read the distinct
    // third VRAM word of its current row so menu pauses, fades and changes
    // of frame rate use the same phase as the retail texture animation.
    private static final int[] ROWS={
        0x7cfe,0x39dc,0x2598,0x1457,0x2468,0x7977,0xde82,0xcd72,
        0x8852,0x6742,0x6731,0x6721,0x3631,0x2213,0x1301,0xca30,
        0xfe51,0xeb20,0xc401,0xb400,0xc510,0xc741,0x7643,0x8db6,
        0xcfd7,0xae94,0x6c62,0x4b41,0x4b52,0x5c87,0x9cb8,0x9aa8
    };
    private MeshObj sphere;
    private int row;
    private void scrollSphere(MeshObj obj) {
        if(sphere!=obj){sphere=obj;row=0;}
        int word=GPU.getPixel15(706,384);
        if(word==ROWS[row])return;
        int next=0;
        while(next<ROWS.length&&word!=ROWS[next])next++;
        if(next==ROWS.length)return;
        for(var mesh:obj.meshes) {
            var v=mesh.vertices();
            for(int j=0;j<v.length;j+=STRIDE)
                if(v[j+7]<.5f)v[j+8]+=(next-row)/112f;
            mesh.update();
        }
        row=next;
    }

    private Texture load(String name)throws IOException {
        try(var stream=Art.open(EndinessScenery.class,"EndinessScenery",name+".png")) {
            if(stream==null)throw new IOException(name);
            var bytes=stream.readAllBytes();
            var direct=java.nio.ByteBuffer.allocate(bytes.length);
            try {
                direct.put(bytes).flip();
                var tex=Texture.create("Endiness "+name,b->{
                    Art.pixels(b,direct);
                    b.minFilter(true);
                    b.magFilter(true);
                    b.wrapS(false);
                    b.wrapT(false);
                });
                tex.persistent=true;
                return tex;
            } finally {
                
            }
        }
    }
}
