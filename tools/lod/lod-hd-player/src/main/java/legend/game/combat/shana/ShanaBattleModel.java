package legend.game.combat.shana;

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

/** Shana-only prepared asset owner; does not alter Dart's loader or rig. */
public final class ShanaBattleModel {
  public static final String SOURCE_SHA="795895c1c3576322e12bc36fece5f7cf8141a93d6b620efd6e517601ee2f0560";
  public static final String JPEG_SHA="0180ca37a838eaf07bc0cff6052c579f9eab2184b82de38f58b731079d79eeea";
  public static final String GLB_SHA="96a0e5ebcf8595aba0ca78ed2c88afd0b5fa9b21c21b3e116449149bb50169b6";
  private final Mesh mesh;
  private final MeshObj object;
  private final Texture texture;
  private final ShanaSkin skin;
  private final MV root=new MV();
  private final Matrix4f world=new Matrix4f();
  public long queuedFrames;
  private static final boolean PROFILE=Boolean.getBoolean("shana.profile");
  public static volatile long lastSkinNanos,lastUploadNanos;
  public static String hash(Path path) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));}
  public static TrellisMeshData verifiedData(Path folder) throws Exception {
    var j=JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    var source=Path.of("../../AI_Models/Shana/Extracted");
    boolean glb=j.has("source_glb_sha256");
    boolean validSource=glb?GLB_SHA.equals(j.get("source_glb_sha256").getAsString())&&GLB_SHA.equals(hash(Path.of("../../AI_Models/Shana/Source/Shana.glb"))):SOURCE_SHA.equals(hash(source.resolve("Shana.fbx")))&&JPEG_SHA.equals(hash(source.resolve("Shana.fbm/Shana_basecolor.jpg")));
    if(j.get("character_id").getAsInt()!=2 || !"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(j.get("baseline_commit").getAsString())
      || !validSource)throw new IOException("Wrong approved Shana source/baseline");
    if(!hash(folder.resolve("mesh.trls")).equals(j.get("mesh_sha256").getAsString()) || !hash(folder.resolve("basecolor.png")).equals(j.get("texture_sha256").getAsString()))throw new IOException("Shana derivative hash mismatch");
    var data=TrellisMeshData.read(folder.resolve("mesh.trls"));
    if(data.vertices().length/16!=j.get("vertices").getAsInt() || data.indices().length/3!=(glb?57440:10114))throw new IOException("Unexpected Shana geometry");
    // Generic TRLS decoding is reused, not Dart's guarded GLB importer. Assimp
    // FBX uses bottom-origin UVs; the existing PNG uploader keeps top-first rows.
    // Convert only the in-memory image convention, preserving prepared source UVs.
    if(!glb)for(int o=0;o<data.vertices().length;o+=16)data.vertices()[o+8]=1-data.vertices()[o+8];
    return data;
  }
  public ShanaBattleModel(Path folder) throws Exception {
    var data=verifiedData(folder);skin=new ShanaSkin(data.vertices(),folder);
    // Honor the audited Phong diffuse factor while retaining the current unlit
    // texture path; this does not claim Phong/PBR lighting equivalence.
    var manifest=JsonParser.parseString(Files.readString(folder.resolve("manifest.json"))).getAsJsonObject();
    var diffuse=manifest.getAsJsonArray("diffuse_factor");
    for(int o=0;o<data.vertices().length;o+=16)for(int c=11;c<14;c++)data.vertices()[o+c]=diffuse.get(c-11).getAsFloat();
    Texture createdTexture=null;Mesh createdMesh=null;
    try {
      createdTexture=Texture.filteredPng("Shana base color",folder.resolve("basecolor.png"));
      createdMesh=RENDERER.api().makeMesh("Shana HD",VertexOrder.TRIANGLES,legend.game.combat.trellis.HdLighting.vertices(data),data.indices(),true,false,null,BufferUsage.DYNAMIC);
      int offset=0;int[] sizes={4,3,2,1,1,4,1};
      for(int i=0;i<sizes.length;i++){createdMesh.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
      this.mesh=createdMesh;this.texture=createdTexture;this.object=new MeshObj("Shana HD",new Mesh[]{mesh},false); // FBX CullingOff.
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
