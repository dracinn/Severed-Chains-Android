package legend.game.submap.feyrbrand;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.release.ReleaseRuntime;
import legend.game.types.Model124;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/** Dedicated field draw using the existing shader/index/depth contract. */
public final class FeyrbrandFieldModel {
  private final Mesh mesh;private final MeshObj object;private final Texture texture;private final FeyrbrandSkin skin;private final MV root=new MV();
  public static long liveObjects,liveTextures,liveMeshes;
  public long skinNanos,uploadNanos;
  public static String hash(Path p)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));}
  public static TrellisMeshData verifiedData(Path assets,Path master)throws Exception {
    var j=JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    final boolean sourceMatches = ReleaseRuntime.enabled()
      ? ReleaseRuntime.matchesLineage(assets, FeyrbrandSkin.SOURCE_SHA)
      : master != null && FeyrbrandSkin.SOURCE_SHA.equals(hash(master));
    if(!sourceMatches||!FeyrbrandSkin.SOURCE_SHA.equals(j.get("source_sha256").getAsString())||!FeyrbrandSkin.NATIVE_SHA.equals(j.get("native_sha256").getAsString())||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(j.get("baseline_commit").getAsString())||j.get("version").getAsInt()!=1)throw new IOException("Feyrbrand source/baseline mismatch");
    for(var e:j.getAsJsonObject("files").entrySet()){
      var p=assets.resolve(e.getKey()).toAbsolutePath().normalize();if(!p.getParent().equals(assets.toAbsolutePath().normalize())||!hash(p).equals(e.getValue().getAsString()))throw new IOException("Feyrbrand prepared file mismatch: "+e.getKey());
    }
    var data=TrellisMeshData.read(assets.resolve("mesh.trls"));if(data.vertices().length!=54882*16||data.indices().length!=43005*3)throw new IOException("Feyrbrand density mismatch");return data;
  }
  public FeyrbrandFieldModel(Path assets,Path master)throws Exception {
    var data=verifiedData(assets,master);skin=new FeyrbrandSkin(data.vertices(),assets);Texture loaded=null;Mesh made=null;
    try{
      loaded=Texture.filteredPng("Feyrbrand source base color",assets.resolve("basecolor.png"));int[] adjacency=new int[data.indices().length*2];for(int i=0;i<data.indices().length;i++){adjacency[i*2]=data.indices()[i];adjacency[i*2+1]=data.indices()[i];}
      made=RENDERER.api().makeMesh("Feyrbrand HD field",VertexOrder.TRIANGLES_ADJACENCY,legend.game.combat.trellis.HdLighting.vertices(data),adjacency,true,false,null,BufferUsage.DYNAMIC);int offset=0;for(int i=0;i<7;i++){int size=new int[]{4,3,2,1,1,4,1}[i];made.attribute(i,offset,size,16);offset+=size;}
      object=new MeshObj("Feyrbrand HD field",new Mesh[]{made},false);texture=loaded;mesh=made;liveObjects++;liveTextures++;liveMeshes++;
    }catch(Throwable e){if(made!=null)made.delete();if(loaded!=null)loaded.delete();throw e;}
  }
  public void update(Model124 model){long start=System.nanoTime();skin.apply(model,mesh.vertices());skinNanos=System.nanoTime()-start;start=System.nanoTime();mesh.update();uploadNanos=System.nanoTime()-start;}
  public void queue(Model124 model){GsGetLw(model.coord2_14,root);HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object,root,QueuedModelTmd.class).texture(texture,0),model);}
  private boolean deleted;
  public void delete(){if(deleted)return;deleted=true;object.delete();texture.delete();liveObjects--;liveTextures--;liveMeshes--;}
}
