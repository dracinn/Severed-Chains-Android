package seraphim.seles.character;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.game.modding.events.submap.SubmapObjectTextureEvent;
import legend.game.submap.RetailSubmap;
import legend.game.tmd.TmdObjTable1c;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

@Mod(id="seles_dart",version="^3.0.0")
public final class SelesDart {
  private static final Logger LOG=LogManager.getLogger(SelesDart.class);
  private static final int DART=0;
  public SelesDart(){ GameEngine.EVENTS.register(this); }

  @EventListener
  public void onTextures(SubmapObjectTextureEvent event) {
    if(event.submapCut!=12 || !(event.getSubmap() instanceof RetailSubmap map)
        || event.textures.containsKey(DART) || map.objects.isEmpty()) return;
    var actor=map.objects.get(DART).model;
    if(actor==null) return;
    var parts=actor.tmdPtr_00.tmd.objTable;
    // Check three markers on the original model before selecting this UV layout.
    if(parts.length!=15 || !firstUv(parts[0],34,56) || !firstUv(parts[2],16,41)
        || !firstUv(parts[7],50,1)) {
      LOG.warn("Skipping Seles Dart because the field model has a different UV layout");
      return;
    }
    try(InputStream in=Art.open(SelesDart.class,"SelesDart","Dart-012-2K.png")) {
      if(in==null) throw new IOException("No packed texture");
      byte[] image=in.readAllBytes();
      ByteBuffer header=ByteBuffer.wrap(image);
      if(image.length<24 || header.getLong()!=0x89504e470d0a1a0aL || header.getInt(16)!=1170 || header.getInt(20)!=2048)
        throw new IOException("Unexpected texture format");
      event.textures.put(DART, builder -> {
        ByteBuffer data=java.nio.ByteBuffer.allocate(image.length);
        try {
          Art.pixels(builder,data.put(image).flip());
          builder.minFilter(true);
          builder.magFilter(true);
          builder.wrapS(false);
          builder.wrapT(false);
        } finally {  }
      });
      LOG.info("Seles Dart v01 | cut 012 | object 0 | 1170x2048 | disk {}",event.disk);
    } catch(IOException ex) {
      LOG.error("Leaving the original Dart texture in place",ex);
    }
  }
  private static boolean firstUv(TmdObjTable1c part,int u,int v){
    for(var group:part.primitives_10) {
      if((group.header()&0x04000000)!=0 && group.data().length!=0) {
        byte[] data=group.data()[0];
        return data.length>=2 && (data[0]&255)==u && (data[1]&255)==v;
      }
    }
    return false;
  }
}
