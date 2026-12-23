package legend.game.submap.plos;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static legend.core.GameEngine.*;
import static legend.game.Graphics.GsGetLw;

/** Per-instance field mesh; native root/shadow remain owned by the submap. */
public final class PlosFieldModel {
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final PlosSkin skin;
  private final MV root=new MV();
  public long queuedFrames,lastSkinNanos,lastUploadNanos;
  public static String hash(Path p) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));}
  public static TrellisMeshData verifiedData(Path folder,Path master,boolean wounded) throws Exception {
    var manifest=JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    if(!PlosSkin.SOURCE_SHA.equals(hash(master))||!PlosSkin.SOURCE_SHA.equals(manifest.get("source_sha256").getAsString())
      ||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(manifest.get("baseline_commit").getAsString())||manifest.get("version").getAsInt()!=2)throw new IOException("Wrong approved source/baseline/version");
    for(var entry:manifest.getAsJsonObject("files").entrySet()) {
      var path=folder.resolve(entry.getKey()).toAbsolutePath().normalize();
      if(!path.getParent().equals(folder.toAbsolutePath().normalize())||!entry.getValue().getAsString().equals(hash(path)))throw new IOException("Prepared Plos hash mismatch: "+entry.getKey());
    }
    for(var value:manifest.getAsJsonArray("textures")) {
      var item=value.getAsJsonObject();
      if(!item.get("sha256").getAsString().equals(hash(folder.resolve(item.get("file").getAsString()))))throw new IOException("Plos texture mismatch");
    }
    if(wounded) {
      var upper=JsonParser.parseString(Files.readString(folder.resolve("wounded/manifest.json"))).getAsJsonObject();
      if(!PlosSkin.SOURCE_SHA.equals(upper.get("source_sha256").getAsString())||!"..".equals(upper.get("geometry_weights_texture_folder").getAsString())
        ||!hash(folder.resolve("manifest.json")).equals(upper.get("full_body_manifest_sha256").getAsString())
        ||!hash(folder.resolve("wounded/bind.json")).equals(upper.get("bind_sha256").getAsString()))throw new IOException("Wounded descriptor mismatch");
    }
    var data=TrellisMeshData.read(folder.resolve("mesh.trls"));
    if(data.vertices().length!=33358*16||data.indices().length!=58183*3)throw new IOException("Plos source density mismatch");
    return data;
  }
  public PlosFieldModel(Path folder,Path master,boolean wounded) throws Exception {
    var data=verifiedData(folder,master,wounded);skin=new PlosSkin(data.vertices(),folder,wounded);
    Texture loaded=null;Mesh made=null;
    try {
      loaded=Texture.filteredPng("Plos approved base color",folder.resolve("basecolor.png"));
      // Existing field geometry shader consumes triangles_adjacency. Duplicate
      // each corner only in the submission EBO; primary corners 0/2/4 retain
      // original order and the source vertex/triangle data remain unchanged.
      int[] adjacency=new int[data.indices().length*2];
      for(int i=0;i<data.indices().length;i++){adjacency[i*2]=data.indices()[i];adjacency[i*2+1]=data.indices()[i];}
      made=RENDERER.api().makeMesh("Plos field mesh",VertexOrder.TRIANGLES_ADJACENCY,data.vertices(),adjacency,true,false,null,BufferUsage.DYNAMIC);
      int offset=0;int[] sizes={4,3,2,1,1,4,1};
      for(int i=0;i<sizes.length;i++){made.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
      object=new MeshObj("Plos field mesh",new Mesh[]{made},true);texture=loaded;mesh=made;
    } catch(Throwable e) {if(made!=null)made.delete();if(loaded!=null)loaded.delete();throw e;}
  }
  public void update(Model124 model) {
    long start=System.nanoTime();skin.apply(model,mesh.vertices());lastSkinNanos=System.nanoTime()-start;
    start=System.nanoTime();mesh.update();lastUploadNanos=System.nanoTime()-start;
  }
  public void queue(Model124 model) {
    GsGetLw(model.coord2_14,root);
    // The existing TMD shader supports direct RGB textures and field depth.
    // Vertex flag 2 selects unlit base color; no PBR/lighting equivalence claim.
    RENDERER.queueModel(object,root,QueuedModelTmd.class).texture(texture,0)
      .screenspaceOffset(GPU.getOffsetX()+GTE.getScreenOffsetX()-184,GPU.getOffsetY()+GTE.getScreenOffsetY()-120)
      .depthOffset(model.zOffset_a0*4).usePs1Depth(model.usePs1Depth);
    queuedFrames++;
  }
  public void delete(){object.delete();texture.delete();}
}
