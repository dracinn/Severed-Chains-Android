package seraphim.seles.residents;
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

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

@Mod(id="seles_residents",version="^3.0.0")
public final class Residents {
  private static final Logger LOG=LogManager.getLogger(Residents.class);
  private record Entry(int slot,String name,int count,long signature){}
  private static final Map<Integer,List<Entry>> routes=new HashMap<>();
  static {
    try(var stream=Art.open(Residents.class,"SelesResidents","bindings.txt")){
      if(stream==null) throw new IOException("Missing texture map");
      for(var line:new String(stream.readAllBytes(),StandardCharsets.US_ASCII).replace("\r","").split("\n")){
        if(line.isBlank())continue;
        var a=line.split(" ");
        var entry=new Entry(Integer.parseInt(a[1]),a[2],Integer.parseInt(a[3]),Long.parseLong(a[4]));
        routes.computeIfAbsent(Integer.parseInt(a[0]),k->new ArrayList<>()).add(entry);
      }
    }catch(IOException | RuntimeException ex){routes.clear();LOG.error("Seles texture map unavailable",ex);}
  }
  public Residents(){GameEngine.EVENTS.register(this);}
  private static long uv(TmdObjTable1c[] parts){
    var signature=new CRC32();
    for(var part:parts)for(var group:part.primitives_10){
      if((group.header()&0x4000000)==0)continue;
      int n=(group.header()&0x8000000)==0?3:4;
      for(var data:group.data())for(int k=0;k<n;k++){
        signature.update(data[k*4]);
        signature.update(data[k*4+1]);
      }
    }
    return signature.getValue();
  }

  @EventListener
  public void textures(SubmapObjectTextureEvent event) {
    var entries=routes.get(event.submapCut);
    if(entries==null || !(event.getSubmap() instanceof RetailSubmap map))return;
    Set<String> skip=new HashSet<>();
    for(var entry:entries){
      if(entry.slot>=map.objects.size()||event.textures.containsKey(entry.slot)){
        skip.add(entry.name);continue;
      }
      var actor=map.objects.get(entry.slot).model;
      if(actor==null || actor.tmdPtr_00.tmd.objTable.length!=entry.count ||
        uv(actor.tmdPtr_00.tmd.objTable)!=entry.signature) skip.add(entry.name);
    }
    // Identical texture aliases share their source. Avoid partially changing a pair.
    Map<String,byte[]> images=new HashMap<>();
    for(var entry:entries){
      if(skip.contains(entry.name)||images.containsKey(entry.name))continue;
      try(var in=Art.open(Residents.class,"SelesResidents",entry.name+".png")){
        if(in==null)throw new IOException("Missing "+entry.name);
        byte[] bytes=in.readAllBytes();ByteBuffer header=ByteBuffer.wrap(bytes);
        boolean wide=entry.name.equals("DartWide");
        if(bytes.length<24||header.getLong()!=0x89504e470d0a1a0aL||header.getInt(16)!=(wide?2048:1170)||header.getInt(20)!=(wide?1792:2048))throw new IOException("Bad texture "+entry.name);
        images.put(entry.name,bytes);
      }catch(IOException e){skip.add(entry.name);LOG.error("Seles texture fallback",e);}
    }
    int bound=0;
    for(var entry:entries){
      if(skip.contains(entry.name))continue;
      // The 057 field head shares this exact UV layout with cuts 009-011.
      // Keep the cheek join inside the skin tiles, away from the adjacent dark trim.
      if(entry.name.equals("DartWide")){
        var head=map.objects.get(entry.slot).model.tmdPtr_00.tmd.objTable[7];
        for(var group:head.primitives_10){
          if((group.header()&0x4000000)==0) continue;
          int vertices=(group.header()&0x8000000)==0?3:4;
          for(var packet:group.data())for(int i=0;i<vertices;i++){
            int v=i*4+1;
            if(packet[v]==64)packet[v]=65;
            if(packet[v]==95)packet[v]=94;
          }
        }
      }
      byte[] image=images.get(entry.name);
      event.textures.put(entry.slot,builder->{
        ByteBuffer bytes=java.nio.ByteBuffer.allocate(image.length);
        try{
          Art.pixels(builder,bytes.put(image).flip());
          boolean smooth=!entry.name.endsWith("Sprite");
          builder.minFilter(smooth);
          builder.magFilter(smooth);
          builder.wrapS(false);
          builder.wrapT(false);
        }finally{}
      });
      ++bound;
    }
    if(!skip.isEmpty())LOG.warn("Seles texture conflicts or changed layouts on cut {}. Skipping {}",event.submapCut,skip);
    LOG.info("Seles Residents v02 cut {} bound {}/{} texture slots",event.submapCut,bound,entries.size());
  }
}

