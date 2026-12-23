package legend.game.tmd;

import legend.core.gte.ModelPart10;
import legend.core.renderer.BufferUsage;
import legend.core.renderer.Mesh;
import legend.core.renderer.MeshObj;
import legend.core.renderer.Obj;
import legend.core.renderer.VertexOrder;
import legend.game.types.Model124;

import java.util.Arrays;

import static legend.core.GameEngine.RENDERER;

public final class TmdObjLoader {
  private TmdObjLoader() { }

  public static final int POS_SIZE = TmdCpuMesh.POS_SIZE;
  public static final int NORM_SIZE = TmdCpuMesh.NORM_SIZE;
  public static final int UV_SIZE = TmdCpuMesh.UV_SIZE;
  public static final int COLOUR_SIZE = TmdCpuMesh.COLOUR_SIZE;
  //TODO this isn't great, clut/tpage is only set per face, but we're uploading it per vertex
  public static final int TPAGE_SIZE = TmdCpuMesh.TPAGE_SIZE;
  public static final int CLUT_SIZE = TmdCpuMesh.CLUT_SIZE;
  public static final int FLAGS_SIZE = TmdCpuMesh.FLAGS_SIZE;

  public static final int VERTEX_SIZE = TmdCpuMesh.VERTEX_SIZE;

  public static final int LIT_FLAG = TmdCpuMesh.LIT_FLAG;
  public static final int TEXTURED_FLAG = TmdCpuMesh.TEXTURED_FLAG;
  public static final int COLOURED_FLAG = TmdCpuMesh.COLOURED_FLAG;
  public static final int TRANSLUCENT_FLAG = TmdCpuMesh.TRANSLUCENT_FLAG;
  /** Used for culling quads that are too close to the screen */
  public static final int QUAD_FLAG = TmdCpuMesh.QUAD_FLAG;

  public static Obj[] fromTmd(final String name, final Tmd tmd) {
    return fromTmd(name, tmd, 0);
  }

  public static Obj[] fromTmd(final String name, final Tmd tmd, final int specialFlags) {
    final Obj[] objs = new Obj[tmd.objTable.length];

    for(int objIndex = 0; objIndex < tmd.objTable.length; objIndex++) {
      objs[objIndex] = fromObjTable(name, tmd.objTable[objIndex], specialFlags);
    }

    return objs;
  }

  public static void fromModel(final String name, final Model124 model) {
    fromModel(name, model, 0, 0);
  }

  public static void fromModel(final String name, final Model124 model, final int textureWidth, final int textureHeight) {
    for(int i = 0; i < model.modelParts_00.length; i++) {
      final ModelPart10 part = model.modelParts_00[i];

      if(part.tmd_08.obj != null) {
        part.tmd_08.obj.delete();
      }

      part.tmd_08.obj = TmdObjLoader.fromObjTable(name + " part " + i, part.tmd_08, 0, textureWidth, textureHeight);
    }
  }

  public static MeshObj fromObjTable(final String name, final TmdObjTable1c objTable) {
    return fromObjTable(name, objTable, 0);
  }

  public static MeshObj fromObjTable(final String name, final TmdObjTable1c objTable, final int specialFlags) {
    return fromObjTable(name, objTable, specialFlags, 0, 0);
  }

  public static MeshObj fromObjTable(final String name, final TmdObjTable1c objTable, final int specialFlags, final int textureWidth, final int textureHeight) {
    final TmdCpuMesh.Part decoded = TmdCpuMesh.decode(objTable, specialFlags, textureWidth, textureHeight);
    final TmdObjLoaderMeshes tmdMeshes = decoded.meshes();
    final Mesh[] meshes = new Mesh[tmdMeshes.meshCount()];
    int meshIndex = 0;

    if(tmdMeshes.opaque != null) {
      meshes[meshIndex++] = createMesh(name + " (opaque)", tmdMeshes.opaque);
    }

    if(tmdMeshes.untexturedTranslucent != null) {
      meshes[meshIndex++] = createMesh(name + " (untextured translucent)", tmdMeshes.untexturedTranslucent);
    }

    for(int i = 0; i < tmdMeshes.translucent.length; i++) {
      meshes[meshIndex++] = createMesh(name + " (" + tmdMeshes.translucent[i].translucency + ')', tmdMeshes.translucent[i]);
    }

    final Mesh[] reversed = new Mesh[meshes.length];
    Arrays.setAll(reversed, i -> meshes[meshes.length - i - 1]);
    return new TmdMeshObj(name, reversed, decoded.backfaceCulling());
  }

  private static Mesh createMesh(final String name, final TmdObjLoaderMesh tmdMesh) {
    final Mesh mesh = RENDERER.api().makeMesh(name, VertexOrder.TRIANGLES_ADJACENCY, tmdMesh.vertices, tmdMesh.indices, tmdMesh.textured, tmdMesh.translucent, tmdMesh.translucency, BufferUsage.STATIC);

    mesh.attribute(0, 0L, POS_SIZE, VERTEX_SIZE);

    int meshIndex = 1;
    int meshOffset = POS_SIZE;

    mesh.attribute(meshIndex, meshOffset, NORM_SIZE, VERTEX_SIZE);
    meshIndex++;
    meshOffset += NORM_SIZE;

    mesh.attribute(meshIndex, meshOffset, UV_SIZE, VERTEX_SIZE);
    meshIndex++;
    meshOffset += UV_SIZE;

    mesh.attribute(meshIndex, meshOffset, TPAGE_SIZE, VERTEX_SIZE);
    meshIndex++;
    meshOffset += TPAGE_SIZE;

    mesh.attribute(meshIndex, meshOffset, CLUT_SIZE, VERTEX_SIZE);
    meshIndex++;
    meshOffset += CLUT_SIZE;

    mesh.attribute(meshIndex, meshOffset, COLOUR_SIZE, VERTEX_SIZE);
    meshIndex++;
    meshOffset += COLOUR_SIZE;

    mesh.attribute(meshIndex, meshOffset, FLAGS_SIZE, VERTEX_SIZE);
    return mesh;
  }
}
