package seraphim.donau.residents;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.SubmapObject210;
import legend.game.tmd.TmdObjLoader;
import legend.core.renderer.Obj;
import java.lang.invoke.MethodHandles;
import seraphim.pixel.Art.Access;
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

@Mod(id="donau_residents",version="^3.0.0")
public final class Residents {
  private static final Logger LOG=LogManager.getLogger(Residents.class);
  private record Entry(int slot,String name,int count,long signature,int width){}
  private static final Map<Integer,List<Entry>> routes=new HashMap<>();
  static {
    try(var stream=Art.open(Residents.class,"DonauResidents","routes.txt")){
      if(stream==null) throw new IOException("Missing texture map");
      for(var line:new String(stream.readAllBytes(),StandardCharsets.US_ASCII).replace("\r","").split("\n")){
        if(line.isBlank())continue;
        var a=line.split(" ");
        var entry=new Entry(Integer.parseInt(a[1]),a[2],Integer.parseInt(a[3]),Long.parseLong(a[4]),Integer.parseInt(a[5]));
        routes.computeIfAbsent(Integer.parseInt(a[0]),k->new ArrayList<>()).add(entry);
      }
    }catch(IOException | RuntimeException ex){routes.clear();LOG.error("Donau texture map unavailable",ex);}
  }
  public Residents(){GameEngine.EVENTS.register(this);}
  // Different actors can switch to the same TMD. When one switches away,
  // Model124.deleteModelParts() also clears the survivor's mesh cache.
  // The retail lazy loader lacks dimensions for a PNG, so restore that cache
  // through the normal dimension-aware loader before the survivor draws.
  private static final Map<TmdObjTable1c,Integer> widths=Collections.synchronizedMap(new WeakHashMap<>());
  private static final Access mesh=meshHandle();
  private static Access meshHandle(){
    try{
      return new Access(TmdObjTable1c.class,"obj",Obj.class);
    }catch(ReflectiveOperationException ex){
      LOG.error("Donau NPC cache field unavailable, reverting to retail",ex);
      return null;
    }
  }

  @EventListener
  public void beforeRender(ScriptLifecycleEvent event){
    if(event.getLifecycle()!=ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK || mesh==null)return;
    var state=GameEngine.SCRIPTS.getState(event.scriptIndex);
    if(state==null || !(state.innerStruct_00 instanceof SubmapObject210 actor) ||
       actor.hidden_128 || actor.texture==null)return;
    var parts=actor.model_00.modelParts_00;
    if(parts==null || parts.length==0 || parts[0].tmd_08==null)return;
    var first=parts[0].tmd_08;
    if(mesh.get(first)!=null)return;
    Integer width=widths.get(first);
    if(width==null)return;
    TmdObjLoader.fromModel("Donau shared actor "+actor.sobjIndex_12e,actor.model_00,width,112);
    LOG.info("Donau restored shared NPC mesh for slot {}",actor.sobjIndex_12e);
  }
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
    if(mesh==null || entries==null || !(event.getSubmap() instanceof RetailSubmap map))return;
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
      try(var in=Art.open(Residents.class,"DonauResidents",entry.name+".png")){
        if(in==null)throw new IOException("Missing "+entry.name);
        byte[] bytes=in.readAllBytes();ByteBuffer header=ByteBuffer.wrap(bytes);
        boolean wide=entry.width==128;
        if(bytes.length<24||header.getLong()!=0x89504e470d0a1a0aL||header.getInt(16)!=(wide?2048:1170)||header.getInt(20)!=(wide?1792:2048))throw new IOException("Bad texture "+entry.name);
        images.put(entry.name,bytes);
      }catch(IOException e){skip.add(entry.name);LOG.error("Donau texture fallback",e);}
    }
    int bound=0;
    for(var entry:entries){
      if(skip.contains(entry.name))continue;
      byte[] image=images.get(entry.name);
      event.textures.put(entry.slot,builder->{
        ByteBuffer bytes=java.nio.ByteBuffer.allocate(image.length);
        try{
          Art.pixels(builder,bytes.put(image).flip());
          boolean smooth=!entry.name.startsWith("Gathering-");
          builder.minFilter(smooth);
          builder.magFilter(smooth);
          builder.wrapS(false);
          builder.wrapT(false);
        }finally{}
      });
      var parts=map.objects.get(entry.slot).model.tmdPtr_00.tmd.objTable;
      if(parts.length>0)widths.put(parts[0],entry.width);
      ++bound;
    }
    if(!skip.isEmpty())LOG.warn("Donau texture conflicts or changed layouts on cut {}. Skipping {}",event.submapCut,skip);
    LOG.info("Donau Residents v01 cut {} bound {}/{} texture slots",event.submapCut,bound,entries.size());
  }
}

