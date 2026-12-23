package seraphim.donau;
import seraphim.pixel.Art;
import legend.core.GameEngine;
import legend.core.renderer.Texture;
import legend.game.modding.events.submap.SubmapEnvironmentTextureEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;
import java.io.*;
import legend.game.modding.events.RenderEvent;
import legend.game.submap.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import java.util.*;

@Mod(id="donau_city",version="^3.0.0")
public final class DonauCity {
    private record Area(int id,int w,int h,int count) {}
    private final Map<Integer, Area> areas=new HashMap<>();
    public DonauCity() {
        try (Scanner in=new Scanner(Art.open(DonauCity.class,"DonauCity","/donau_bg/index.txt"))) {
            while (in.hasNextInt()) areas.put(in.nextInt(),new Area(in.nextInt(),in.nextInt(),in.nextInt(),in.nextInt()));
        }
        GameEngine.EVENTS.register(this);
    }
    private java.lang.ref.WeakReference<RetailSubmap> port;
    private int phase;
    private static final int[] breeze={13,14,15,16,15,14};
    @EventListener public void wind(RenderEvent event) {
        if(port==null || !(currentEngineState_8004dd04 instanceof SMap m) ||
           m.smapLoadingStage_800cb430!=SubmapState.RENDER_SUBMAP_12) return;
        RetailSubmap harbor=port.get();
        if(harbor==null || m.submap!=harbor) return;
        int pose=breeze[(phase/10)%breeze.length];
        if(phase%10==0) for(int i=13;i<=16;i++){
            int offset=i==pose?0:1024;
            harbor.setEnvForegroundPosition(offset,offset,i);
        }
        phase=(phase+1)%60;
    }
    @EventListener public void environment(SubmapEnvironmentTextureEvent e) {
        port=null;
        Area a=areas.get(e.submapCut);
        if(a==null || e.background!=null || e.foregrounds.length!=a.count || Arrays.stream(e.foregrounds).anyMatch(Objects::nonNull)) return;
        Texture[] stack=new Texture[a.count+1];
        try {
            for(int j=0;j<=a.count;j++) {
                String path="/donau_bg/"+a.id+"/"+(j==0?"bg":j<=10?"fg0"+(j-1):"fg"+(j-1))+".png";
                try(InputStream in=Art.open(DonauCity.class,"DonauCity",path)) {
                    byte[] png=in.readAllBytes();
                    var bytes=java.nio.ByteBuffer.allocate(png.length);
                    try {stack[j]=Art.png(path,bytes.put(png).flip());}
                    finally {}
                    if(stack[j].width!=a.w || stack[j].height!=a.h) throw new IOException(path);
                }
            }
        } catch(IOException|RuntimeException ex) {
            for(Texture t:stack) if(t!=null)t.delete();
            System.err.println("Donau fallback "+e.submapCut+" "+ex);
            return;
        }
        if(e.submapCut==242 && e.getSubmap() instanceof RetailSubmap p){
            port=new java.lang.ref.WeakReference<>(p);
            phase=0;
        }
        e.background=stack[0];
        System.arraycopy(stack,1,e.foregrounds,0,a.count);
        System.out.printf("DONAU_HD cut=%d %dx%d layers=%d%n",e.submapCut,a.w,a.h,a.count);
    }
}
