package seraphim.legacyui;
import seraphim.pixel.Art;

import java.io.DataInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;
import legend.core.gpu.Bpp;
import legend.core.renderer.*;
import legend.game.credits.Credits;
import legend.game.modding.events.RenderEvent;
import legend.game.submap.ChapterTitleCard;
import legend.game.submap.MapIndicator;
import legend.game.submap.SMap;
import legend.game.submap.SubmapState;
import legend.game.title.GameOver;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import static legend.core.GameEngine.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;

// These screens queue their sprites during EngineState.tick, before RenderEvent.
// Replace only those draw calls. All timing, fades, positioning and playback stay in the engine.
@Mod(id="legacy_ui",version="^3.0.0")
public final class LegacyUI {
    private static final boolean TRACE=Boolean.getBoolean("legacyui.trace");
    private final int[][] signatures=new int[4][6];
    private Field batch,obj,first,textured,over,scroll,card,chapter,solid,glow,plus,minus,mapIndicator,indicators;
    private boolean failed;
    private int active;
    private final Map<String,Texture> textures=new HashMap<>();
    private final Map<Integer,Obj> quads=new HashMap<>();
    private final Set<String> visible=new HashSet<>();
    private static Field field(Class<?> c,String name) throws ReflectiveOperationException {
        var f=c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
    public LegacyUI(){
        try(var in=new DataInputStream(Objects.requireNonNull(Art.open(LegacyUI.class,"LegacyUI","palettes.bin")))){
            for(var row:signatures) for(int k=0;k<row.length;k++) row[k]=in.readInt();
            batch=field(RenderEngine.class,"mainBatch");
            obj=field(QueuedModel.class,"obj");
            first=field(QueuedModel.class,"startVertex");
            textured=field(QueuedModel.class,"texturesUsed");
            over=field(GameOver.class,"background");
            scroll=field(Credits.class,"credits");
            card=field(SMap.class,"chapterTitleCard");
            chapter=field(ChapterTitleCard.class,"chapterTitleNum_800c6738");
            solid=field(ChapterTitleCard.class,"text");
            glow=field(ChapterTitleCard.class,"textTransparent");
            plus=field(ChapterTitleCard.class,"shadowBpf");
            minus=field(ChapterTitleCard.class,"shadowBmf");
            mapIndicator=field(SMap.class,"mapIndicator");
            indicators=field(MapIndicator.class,"indicators");
            EVENTS.register(this);
        }catch(ReflectiveOperationException|RuntimeException|IOException e){fallback(e);}
    }
    private void fallback(Exception e){
        failed=true;
        System.err.println("Legacy UI will keep the retail draws. "+e);
    }
    private void release(){
        textures.values().forEach(Texture::delete);
        textures.clear();
        quads.values().forEach(Obj::delete);
        quads.clear();
        if(TRACE)System.out.println("LEGACY_RELEASE "+active);
        active=0;
    }
    private Texture load(String key) throws IOException {
        var existing=textures.get(key);
        if(existing!=null)return existing;
        try(var in=Art.open(LegacyUI.class,"LegacyUI",key+".png")){
            if(in==null)throw new IOException("Missing resource "+key);
            byte[] bytes=in.readAllBytes();
            var data=java.nio.ByteBuffer.allocate(bytes.length);
            try{
                data.put(bytes).flip();
                var t=Texture.create("Legacy UI "+key,b->{
                    Art.pixels(b,data);
                    b.minFilter(true);b.magFilter(true);
                    b.wrapS(false);b.wrapT(false);
                });
                t.persistent=true;
                textures.put(key,t);
                if(TRACE)System.out.printf("LEGACY_DRAW %s %dx%d%n",key,t.width,t.height);
                return t;
            }finally{}
        }
    }
    private Obj quad(int w,int h,boolean credit){
        return quads.computeIfAbsent((w<<16)|h,key->{
            // Credit TIMs always omit their last UV scanline, including the two-line final entry.
            var q=new QuadBuilder("Legacy UI "+w+"x"+h).bpp(Bpp.BITS_24)
                .posSize(w,h).uv(0,0).uvSize(1,credit?(h-1f)/h:1f).build();
            q.persistent=true;
            return q;
        });
    }
    private int phase(int number){
        // Observe the palette the game uploaded. This tracks frame-rate modes and pause ticks.
        int signature=0;
        for(int i=0;i<16;i++)signature=signature*31+(GPU.getPixel15(512+i,508)&65535);
        int[] row=signatures[number-1];
        for(int i=0;i<row.length;i++)if(row[i]==signature)return i;
        return -1;
    }
    // The ! uses an independent slot. HDMarkers overrides player and door only.
    // The retail array owns this sprite and releases it with the other indicators.
    private void alert(SMap map) throws IllegalAccessException {
        if(map.smapLoadingStage_800cb430!=SubmapState.RENDER_SUBMAP_12||
            legend.game.EngineStates.engineStateOnceLoaded_8004dd24!=null)return;
        var provider=(MapIndicator)mapIndicator.get(map);
        if(provider.getClass()!=MapIndicator.class&&
            !provider.getClass().getName().equals("seraphim.markers.Markers$HD"))return;
        var slots=(Obj[])indicators.get(provider);
        if(slots[2]!=null)return;
        int border=GPU.getPixel15(981,464)&32767,ink=GPU.getPixel15(982,464)&32767,
            gold=GPU.getPixel15(985,464)&32767;
        if(border!=0x1ca5||ink!=0x0421||gold!=0x02ff)return;
        // SUBMAP/alert.tim. The 24px cell has an asymmetric margin, centre 12.5,12.
        var p=new PolyBuilder("Legacy alert").disableBackfaceCulling();
        float[] rows={2,3.3f,7,11,11.5f,12,12.5f,13,14,15,17,20.7f,22};
        for(int i=1;i<rows.length;i++){
            float y0=rows[i-1],y1=rows[i];
            boolean stem=y0>=7&&y1<=14,dot=y0>=15&&y1<=17;
            float[] upper=widths(y0,stem,dot),lower=widths(y1,stem,dot);
            int[] colours={ink,gold,ink,border};
            for(int j=0;j<4;j++)for(int dir:new int[]{-1,1}){
                if(upper[j]==upper[j+1]&&lower[j]==lower[j+1])continue;
                int col=colours[j];
                for(int a:new int[]{0,1,2,2,1,3}){
                    float x=(a<2?upper:lower)[j+(a&1)];
                    p.addVertex(12.5f+dir*x,a<2?y0:y1,0)
                        .rgb((col&31)/31f,((col>>5)&31)/31f,((col>>10)&31)/31f);
                }
            }
        }
        slots[2]=p.build();
        if(TRACE)System.out.println("LEGACY_ALERT");
    }
    private static float[] widths(float y,boolean stem,boolean dot){
        float d=Math.abs(y-12);
        return new float[]{0,stem?2.5f-(y-7)*.085f:dot?2.28f:0,
            Math.max(0,Math.min(8.5f,8.7f-d)),Math.min(9.5f,10-d),Math.min(10.5f,11.5f-d)};
    }
    @EventListener public void draw(RenderEvent event){
        if(failed){if(active!=0)release();return;}
        try{
            var state=currentEngineState_8004dd04;
            if(state instanceof SMap map)alert(map);
            var title=state instanceof SMap?(ChapterTitleCard)card.get(state):null;
            int number=title==null?0:chapter.getInt(title);
            int mode=state instanceof GameOver?-1:state instanceof Credits?-2:
                number>=1&&number<=4?number:0;
            if(active!=mode){if(active!=0)release();active=mode;}
            if(mode==0)return;
            var background=mode==-1?over.get(state):null;
            var credits=mode==-2?scroll.get(state):null;
            var ink=mode>0?solid.get(title):null;
            if(background==null&&credits==null&&ink==null){
                // Credits skips and Game Over reboots can reset the event bus
                // before we see the next state. Retire the GPU resources now.
                if(!textures.isEmpty())release();
                return;
            }
            var additive=mode>0?glow.get(title):null;
            var shadow=mode>0?(mode==1?plus:minus).get(title):null;
            int frame=mode>0?phase(mode):0;
            if(frame<0)return;
            visible.clear();
            var pool=((RenderBatch)batch.get(RENDERER)).orthoPool;
            for(int i=0;i<pool.size();i++){
                if(!(pool.get(i) instanceof QueuedModelStandard q)||textured.getBoolean(q))continue;
                var mesh=obj.get(q);
                if(mesh==null)continue;
                if(mesh==background){
                    var tex=load("6667");
                    obj.set(q,quad(640,240,false));
                    q.vertices(0,4).texture(tex);
                }else if(mesh==credits){
                    int v=first.getInt(q);
                    if(v<0||v>=357*4||v%4!=0)continue;
                    int slot=v/4;
                    // DRGN0/5720/mrg maps the 51st entry back to file 30.
                    String key="credits/"+(slot==50?30:slot);
                    visible.add(key);
                    var tex=load(key);
                    obj.set(q,quad(tex.width/8,tex.height/8,true));
                    q.vertices(0,4).texture(tex);
                }else if(mesh==ink||mesh==additive||mesh==shadow){
                    int v=first.getInt(q);
                    if(v!=0&&v!=4)continue;
                    int layer=mesh==shadow?1:mesh==additive&&frame==0?2:0;
                    String key="cards/"+(6669+mode)+"-"+(frame+(v==0?8:0))+"-"+layer;
                    var tex=load(key);
                    obj.set(q,quad(1,1,false));
                    q.vertices(0,4).texture(tex);
                    if(mesh==ink) q.useTextureAlpha().translucency(Translucency.HALF_B_PLUS_HALF_F);
                    else q.translucency(mesh==shadow&&mode!=1?Translucency.B_MINUS_F:Translucency.B_PLUS_F);
                }
            }
            if(mode==-2)textures.entrySet().removeIf(e->{
                if(visible.contains(e.getKey()))return false;
                e.getValue().delete();
                return true;
            });
        }catch(ReflectiveOperationException|RuntimeException|IOException ex){fallback(ex);}
    }
}
