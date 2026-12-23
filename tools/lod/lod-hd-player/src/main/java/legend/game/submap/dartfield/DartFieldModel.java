package legend.game.submap.dartfield;

import legend.game.unpacker.DevelopmentAssetSource;
import legend.game.release.ReleaseRuntime;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.io.IOException;
import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/** Per-owner Dart field candidate. Native scripts/root/shadow remain engine owned. */
public final class DartFieldModel {
 public static final String NATIVE_SHA="0e4d55fa11640f416ff5d5ec339ce906bd0d67613f887d902f7dac86945d7cf8";
 public static final String AX_SHA="5e33ea058925838de846b0697d4c696a7e788dd2035c8fd6cf13cd8389fd822f";
 public static final String CUT12_SHA="157d382c2dd94b355cde1a376d4d7db95fed1e90e55a15892095fb4533cedfae";
 public static final String LOW_DETAIL_SHA="16de3822068af6a80eddb2b3565ff9b41d77def60fcef3e0061b9b4bdc30f72f";
 public static final String DETAILED_SHA="c98e332eba70ca91eaf5b3d8ee09dd97b04f365d40182e2feb6f07bbed404d1d";
 public static final String CUT227_SHA="929210c6d150f7293de030e675094fd9b9d64a5ab0538ecba32db9ad6dbe05a3";
 public static final String CUT112_SHA="3a5fb7e527c0223149b2c3dfff1cd523654776acb85f2570f8f22e60959753cf";
 public static final String CUT460_SHA="ca77a44159a5d2afc3f8a30b45f009d3ca72b8308f3d4099beb6b9054b01e5ae";
 private final DartFieldSword sword;
 private final Mesh mesh;private final MeshObj object;private final Texture texture;private final DartFieldSkin skin;private final MV root=new MV();
 public long queuedFrames,lastSkinNanos,lastUploadNanos;
 public static String hash(Path p)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));}
 public static TrellisMeshData verifiedData(Path assets,Path master)throws Exception {
  return verifiedData(assets,master,NATIVE_SHA);
 }
 public static TrellisMeshData verifiedData(Path assets,Path master,String expectedNativeSha)throws Exception {
  if(!AX_SHA.equals(expectedNativeSha)&&!NATIVE_SHA.equals(expectedNativeSha)&&!CUT12_SHA.equals(expectedNativeSha)&&!LOW_DETAIL_SHA.equals(expectedNativeSha)&&!DETAILED_SHA.equals(expectedNativeSha)&&!CUT227_SHA.equals(expectedNativeSha)&&!CUT112_SHA.equals(expectedNativeSha)&&!CUT460_SHA.equals(expectedNativeSha))throw new IOException("Unsupported Dart native variant");
  var manifest=JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
  boolean sourceMatches=ReleaseRuntime.enabled()?ReleaseRuntime.matchesLineage(assets,DartFieldSkin.SOURCE_SHA):DartFieldSkin.SOURCE_SHA.equals(hash(master));
  if(!sourceMatches||!DartFieldSkin.SOURCE_SHA.equals(manifest.get("source_sha256").getAsString())||!expectedNativeSha.equals(manifest.get("native_sha256").getAsString())||manifest.get("version").getAsInt()!=1||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(manifest.get("baseline_commit").getAsString()))throw new IOException("Dart field source/baseline/variant mismatch");
  var base=assets.toAbsolutePath().normalize();
  for(var e:manifest.getAsJsonObject("files").entrySet()){var p=base.resolve(e.getKey()).normalize();if(!base.equals(p.getParent())||!hash(p).equals(e.getValue().getAsString()))throw new IOException("Dart field derivative hash mismatch");}
  for(var v:manifest.getAsJsonArray("textures")){var item=v.getAsJsonObject();var p=base.resolve(item.get("file").getAsString()).normalize();if(!base.equals(p.getParent())||!hash(p).equals(item.get("sha256").getAsString()))throw new IOException("Dart field texture mismatch");}
  var bind=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
  if(!expectedNativeSha.equals(bind.get("native_sha256").getAsString()))throw new IOException("Dart bind/native variant mismatch");
  var data=TrellisMeshData.read(assets.resolve("mesh.trls"));if(data.vertices().length!=22106*16||data.indices().length!=17485*3)throw new IOException("Dart field density mismatch");return data;
 }
 public DartFieldModel(Path assets,Path master)throws Exception {
  this(assets,master,false);
 }
 public DartFieldModel(Path assets,Path master,boolean withSword)throws Exception {
  this(assets,master,withSword,NATIVE_SHA);
 }
 public DartFieldModel(Path assets,Path master,boolean withSword,String expectedNativeSha)throws Exception {
  if(withSword&&!NATIVE_SHA.equals(expectedNativeSha)&&!CUT112_SHA.equals(expectedNativeSha))throw new IOException("Sword unsupported for this Dart variant"); // the cut 112 variant carries the same sword part (native part 6, identical geometry) as the sword form
  var data=verifiedData(assets,master,expectedNativeSha);skin=new DartFieldSkin(data.vertices(),assets);skin.setPoseIdentity(withSword&&NATIVE_SHA.equals(expectedNativeSha)?"dartsword":"dart",withSword&&NATIVE_SHA.equals(expectedNativeSha)?DartFieldSword.NATIVE_SHA:expectedNativeSha);Texture loaded=null;Mesh made=null;DartFieldSword madeSword=null;
  try{
   if(withSword)madeSword=new DartFieldSword(DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/725/66"));
   loaded=Texture.filteredPng("Dart field base color",assets.resolve("basecolor.png"));int[] adjacency=new int[data.indices().length*2];for(int i=0;i<data.indices().length;i++)adjacency[i*2]=adjacency[i*2+1]=data.indices()[i];
   made=RENDERER.api().makeMesh("Dart field mesh",VertexOrder.TRIANGLES_ADJACENCY,legend.game.combat.trellis.HdLighting.vertices(data),adjacency,true,false,null,BufferUsage.DYNAMIC);
   int offset=0;int[] sizes={4,3,2,1,1,4,1};for(int i=0;i<sizes.length;i++){made.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
   object=new MeshObj("Dart field mesh",new Mesh[]{made},false);texture=loaded;mesh=made;sword=madeSword;
  }catch(Throwable e){if(madeSword!=null)madeSword.delete();if(made!=null)made.delete();if(loaded!=null)loaded.delete();throw e;}
 }
 public void update(Model124 model){update(model,-1);}
 public void update(Model124 model,int animation){long start=System.nanoTime();skin.apply(model,mesh.vertices(),animation);lastSkinNanos=System.nanoTime()-start;start=System.nanoTime();mesh.update();lastUploadNanos=System.nanoTime()-start;}
 public void queue(Model124 model,Texture nativeTexture){if(sword!=null)sword.queue(model,nativeTexture,skin.deltaForPart(6));GsGetLw(model.coord2_14,root);HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object,root,QueuedModelTmd.class).texture(texture,0),model);queuedFrames++;}
 public long swordQueuedFrames(){return sword==null?0:sword.queuedFrames;}
 public void delete(){if(sword!=null)sword.delete();object.delete();texture.delete();}
}
