package legend.game.combat.rose;

import com.google.gson.JsonParser;
import legend.core.gpu.Rect4i;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Model124;
import org.joml.Matrix4f;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import static legend.core.GameEngine.RENDERER;

/** Rose-only prepared asset owner; does not alter Dart's loader or rig. */
public final class RoseBattleModel {
  public static final String GLB_SHA="ce5a01dd70124aa0ec459bca245ae484ad43fec1009e61beee909067ccae99f0";
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final RoseSkin skin;
  private final MV root=new MV();
  private final Matrix4f world=new Matrix4f();
  public long queuedFrames;
  private static final boolean PROFILE=Boolean.getBoolean("rose.profile");
  public static volatile long lastSkinNanos,lastUploadNanos;
  public static String hash(Path path) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
  public static TrellisMeshData verifiedData(Path folder) throws Exception {
    var j=JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    if(j.get("character_id").getAsInt()!=3 || !"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(j.get("baseline_commit").getAsString())
      || !GLB_SHA.equals(j.get("source_glb_sha256").getAsString())
      || !GLB_SHA.equals(hash(Path.of("../../AI_Models/Rose/Source/Rose Smart Mesh.glb")))
      || !j.get("double_sided").getAsBoolean())throw new IOException("Wrong supplied Rose source/baseline/material");
    if(!hash(folder.resolve("mesh.trls")).equals(j.get("mesh_sha256").getAsString()) || !hash(folder.resolve("basecolor.png")).equals(j.get("texture_sha256").getAsString()))throw new IOException("Rose derivative hash mismatch");
    var data=TrellisMeshData.read(folder.resolve("mesh.trls"));
    if(data.vertices().length/16!=59545 || data.indices().length/3!=47903)throw new IOException("Unexpected Rose geometry");
    // Prepared glTF UVs already match the top-first PNG uploader; no FBX flip.
    return data;
  }
  public RoseBattleModel(Path folder) throws Exception {
    var data=verifiedData(folder);skin=new RoseSkin(data.vertices(),folder);
    // Honor the audited diffuse factor while retaining the current unlit
    // texture path; this does not claim PBR lighting equivalence.
    var manifest=JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    var diffuse=manifest.getAsJsonArray("diffuse_factor");
    for(int o=0;o<data.vertices().length;o+=16)for(int c=11;c<14;c++)data.vertices()[o+c]=diffuse.get(c-11).getAsFloat();
    Texture createdTexture=null;Mesh createdMesh=null;
    try {
      createdTexture=Texture.filteredPng("Rose base color",folder.resolve("basecolor.png"));
      createdMesh=RENDERER.api().makeMesh("Rose HD",VertexOrder.TRIANGLES,legend.game.combat.trellis.HdLighting.vertices(data),data.indices(),true,false,null,BufferUsage.DYNAMIC);
      int offset=0;int[] sizes={4,3,2,1,1,4,1};
      for(int i=0;i<sizes.length;i++){createdMesh.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
      this.mesh=createdMesh;this.texture=createdTexture;this.object=new MeshObj("Rose HD",new Mesh[]{mesh},false); // Audited doubleSided=true.
    } catch(Throwable t) {if(createdMesh!=null)createdMesh.delete();if(createdTexture!=null)createdTexture.delete();throw t;}
  }
  public void queue(Model124 model,boolean useScissor,Rect4i scissor) {
    long start=PROFILE?System.nanoTime():0;skin.apply(model,mesh.vertices());long skinned=PROFILE?System.nanoTime():0;mesh.update();
    if(PROFILE){lastSkinNanos=skinned-start;lastUploadNanos=System.nanoTime()-skinned;}
    legend.game.Graphics.GsGetLw(model.coord2_14,root);world.set(root).setTranslation(root.transfer);
    var queued=legend.game.combat.trellis.HdLighting.queueStandard(RENDERER,object,world,root).texture(texture,0).depthOffset(HdRenderContext.depthOffset(model));
    if(useScissor)queued.scissor(scissor);queuedFrames++;
  }
  public void delete(){object.delete();texture.delete();}
}
