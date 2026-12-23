package seraphim.fletz;
import seraphim.pixel.Art;
import legend.core.GameEngine;
import legend.core.renderer.Texture;
import legend.game.modding.events.submap.SubmapEnvironmentTextureEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;
import java.io.*;
import java.util.*;

@Mod(id="fletz_city",version="^3.0.0")
public final class FletzCity {
    private record Area(int id,int w,int h,int count) {}
    private final Map<Integer, Area> areas=new HashMap<>();
    public FletzCity() {
        try (Scanner in=new Scanner(Art.open(FletzCity.class,"FletzCity","/city/index.txt"))) {
            while (in.hasNextInt()) areas.put(in.nextInt(),new Area(in.nextInt(),in.nextInt(),in.nextInt(),in.nextInt()));
        }
        GameEngine.EVENTS.register(this);
    }
    @EventListener public void environment(SubmapEnvironmentTextureEvent e) {
        Area a=areas.get(e.submapCut);
        if(a==null || e.background!=null || e.foregrounds.length!=a.count || Arrays.stream(e.foregrounds).anyMatch(Objects::nonNull)) return;
        Texture[] stack=new Texture[a.count+1];
        try {
            for(int j=0;j<=a.count;j++) {
                String path="/city/"+a.id+"/"+(j==0?"bg":j<=10?"fg0"+(j-1):"fg"+(j-1))+".png";
                try(InputStream in=Art.open(FletzCity.class,"FletzCity",path)) {
                    byte[] png=in.readAllBytes();
                    var bytes=java.nio.ByteBuffer.allocate(png.length);
                    try {stack[j]=Art.png(path,bytes.put(png).flip());}
                    finally {}
                    if(stack[j].width!=a.w || stack[j].height!=a.h) throw new IOException(path);
                }
            }
        } catch(IOException|RuntimeException ex) {
            for(Texture t:stack) if(t!=null)t.delete();
            System.err.println("Fletz fallback "+e.submapCut+" "+ex);
            return;
        }
        e.background=stack[0];
        System.arraycopy(stack,1,e.foregrounds,0,a.count);
        System.out.printf("FLETZ_HD cut=%d %dx%d layers=%d%n",e.submapCut,a.w,a.h,a.count);
    }
}
