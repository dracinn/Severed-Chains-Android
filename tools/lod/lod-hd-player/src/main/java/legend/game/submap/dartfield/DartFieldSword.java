package legend.game.submap.dartfield;

import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static legend.core.GameEngine.*;
import static legend.game.Graphics.*;

/** Canonical Seles sword only. Never retains the native hand or owns its texture. */
public final class DartFieldSword {
  public static final String NATIVE_SHA="bc8f23c5162ac5c0980a0ad732fbf2e7c1d51387c07f4d7b264973207c8a3c98";
  public static final int[] FACE_IDS={6,7,8,9,14,15,16,17,18,19};
  private final TmdObjTable1c table;
  private final Obj object;
  private final MV world=new MV();
  public long queuedFrames;

  /** Build an independently owned decoder input; source bytes and scene tables stay immutable. */
  public static TmdObjTable1c swordTable(byte[] source) throws Exception {
    if(!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source)).equals(NATIVE_SHA))throw new IOException("Wrong Dart sword source");
    var b=ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN);
    int base=b.getInt(0)+12,entry=base+6*28,offset=base+b.getInt(entry+16);
    if(b.getInt(base-4)!=15||b.getInt(entry+4)!=22||b.getInt(entry+20)!=20)throw new IOException("Wrong Dart sword layout");
    var selected=new ByteArrayOutputStream();int faces=0,triangles=0;
    for(int face=0;face<20;face++) {
      int header=b.getInt(offset),size=((header>>>8)&255)*4,pid=header>>>24;
      int count=(pid&8)!=0?4:3,cursor=offset+4;
      boolean lit=(pid&1)==0,gouraud=(pid&16)!=0,textured=(pid&4)!=0;
      if(textured)cursor+=count*4;
      if((header&0x40000)!=0||!lit)cursor+=count*4;else if(!textured)cursor+=4;
      boolean sword=true,hand=true;
      for(int v=0;v<count;v++) {
        if(lit&&(gouraud||v==0))cursor+=2;
        int index=Short.toUnsignedInt(b.getShort(cursor));cursor+=2;
        sword&=index>=12&&index<22;hand&=index<12;
      }
      boolean expected=Arrays.binarySearch(FACE_IDS,face)>=0;
      if(!sword&&!hand||sword!=expected)throw new IOException("Unexpected mixed hand/sword face");
      if(sword){selected.write(source,offset,4+size);faces++;triangles+=count-2;}
      offset+=4+size;
    }
    if(faces!=10||triangles!=18)throw new IOException("Incomplete sword subset");
    byte[] packets=selected.toByteArray(),copy=Arrays.copyOf(source,source.length+packets.length);
    System.arraycopy(packets,0,copy,source.length,packets.length);
    var patched=ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN);
    patched.putInt(entry+16,source.length-base);patched.putInt(entry+20,faces);
    return new CContainer("Dart field sword",new FileData(copy)).tmdPtr_00.tmd.objTable[6];
  }
  private DartFieldSwordProp prop;
  public DartFieldSword(Path nativeFile)throws Exception {
    table=swordTable(Files.readAllBytes(nativeFile));object=table.getObj();
    var dir=System.getProperty("dartfield.swordProp");
    if(dir!=null){try{prop=new DartFieldSwordProp(Path.of(dir),NATIVE_SHA);}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(DartFieldSword.class).warn("Sword prop unavailable; native sword: {}",e.toString());}}
  }
  public void queue(Model124 model,Texture nativeTexture) {queue(model,nativeTexture,null);}
  public void queue(Model124 model,Texture nativeTexture,DartFieldSkin.HandDelta delta) {
    // HD body skips native part draws; do not consume a stale paused child cache.
    if(prop!=null){prop.queue(model,delta);queuedFrames++;return;} // HD sword replaces the native sword subset
    DartFieldMod.invalidateNativeCoordinates(model);GsGetLw(model.modelParts_00[6].coord2_04,world);
    var queue=HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object,world,QueuedModelTmd.class),model)
      .tmdTranslucency(model.tpage_108>>>5&3)
      .translucentDepthComparator(DepthComparator.LESS);
    if(nativeTexture!=null)queue.texture(nativeTexture);
    queuedFrames++;
  }
  /** The handle's centre line in native part 6, or null for the native sword, which stays on the native hand. */
  org.joml.Vector2f gripCentre(){return prop==null?null:prop.centre();}
  /** Model-frame shift that brings the handle's centre line through {@code grip}, without sliding along the blade. */
  static DartFieldSkin.HandDelta gripDelta(Model124 model,org.joml.Vector2f centre,org.joml.Vector3f grip) {
    var part=model.modelParts_00[6].coord2_04.coord;
    var handle=part.transform(new org.joml.Vector3f(centre.x,centre.y,0)).add(part.transfer);
    var blade=part.transform(new org.joml.Vector3f(0,0,1)).normalize();
    var shift=new org.joml.Vector3f(grip).sub(handle);
    shift.sub(new org.joml.Vector3f(blade).mul(shift.dot(blade)));
    return new DartFieldSkin.HandDelta(new org.joml.Matrix3f(),shift);
  }
  public void delete(){table.delete();if(prop!=null)prop.delete();}
}
