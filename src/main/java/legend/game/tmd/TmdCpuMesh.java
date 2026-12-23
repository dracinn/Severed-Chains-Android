package legend.game.tmd;

import legend.core.MathHelper;
import legend.core.gpu.Bpp;
import legend.core.renderer.Translucency;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;

/** Native primitive expansion before any graphics API allocation. */
public final class TmdCpuMesh {
  public static final int POS_SIZE = 4;
  public static final int NORM_SIZE = 3;
  public static final int UV_SIZE = 2;
  public static final int COLOUR_SIZE = 4;
  //TODO this isn't great, clut/tpage is only set per face, but we're uploading it per vertex
  public static final int TPAGE_SIZE = 1;
  public static final int CLUT_SIZE = 1;
  public static final int FLAGS_SIZE = 1;

  public static final int VERTEX_SIZE = POS_SIZE + NORM_SIZE + UV_SIZE + TPAGE_SIZE + CLUT_SIZE + COLOUR_SIZE + FLAGS_SIZE;

  public static final int LIT_FLAG = 0x1;
  public static final int TEXTURED_FLAG = 0x2;
  public static final int COLOURED_FLAG = 0x4;
  public static final int TRANSLUCENT_FLAG = 0x8;
  /** Used for culling quads that are too close to the screen */
  public static final int QUAD_FLAG = 0x10;

  private TmdCpuMesh() { }

  public record Part(TmdObjLoaderMeshes meshes, boolean backfaceCulling) { }

  public static Part decode(final TmdPart objTable, final int specialFlags, final int textureWidth, final int textureHeight) {
    final TmdObjLoaderMeshes tmdMeshes = getTranslucencySizes(objTable, specialFlags);

    // Backface culling is on by default for opaque primitives. LOD sets some untextured primitives to translucent
    // even though the translucency settings can only come from textures in order to disable backface culling
    boolean backfaceCulling = true;

    for(int primitiveIndex = 0; primitiveIndex < objTable.primitives_10.length; primitiveIndex++) {
      final TmdObjTable1c.Primitive primitive = objTable.primitives_10[primitiveIndex];

      // Read type info from command ---
      final int command = (primitive.header() | specialFlags) & 0xff04_0000;
      final int primitiveId = command >>> 24;
      if((primitiveId >>> 5 & 0b11) != 1) {
        throw new RuntimeException("Unsupported primitive type");
      }

      //TODO more uses for ctmd and uniformLit (battle lighting)
      final boolean uniformLit = (specialFlags & 0x10) != 0;
      final boolean shaded = (command & 0x4_0000) != 0;
      final boolean gourad = (primitiveId & 0b1_0000) != 0;
      final boolean quad = (primitiveId & 0b1000) != 0;
      final boolean textured = (primitiveId & 0b100) != 0;
      final boolean translucent = ((primitiveId | specialFlags) & 0b10) != 0;
      final boolean lit = (primitiveId & 0b1) == 0;

      if(textured && shaded) {
        throw new RuntimeException("Invalid primitive type");
      }

      if(!textured && !lit) {
        throw new RuntimeException("Invalid primitive type");
      }

      final int vertexCount = quad ? 4 : 3;
      // ---

      final boolean coloured = shaded || !lit || !textured;

      final Polygon poly = new Polygon(vertexCount);

      for(final byte[] data : primitive.data()) {
        TmdObjLoaderMesh mesh = tmdMeshes.opaque;

        // Read data from TMD ---
        int primitivesOffset = 0;

        // NOTE: If translucent and untextured, LOD falls back to using tmdGp0Tpage_1f8003ec to determine translucency at runtime
        if(textured) {
          for(int tmdVertexIndex = 0; tmdVertexIndex < vertexCount; tmdVertexIndex++) {
            poly.vertices[tmdVertexIndex].u = readUByte(data, primitivesOffset++);
            poly.vertices[tmdVertexIndex].v = readUByte(data, primitivesOffset++);

            if(tmdVertexIndex == 0) {
              poly.clut = readUShort(data, primitivesOffset);
            } else if(tmdVertexIndex == 1) {
              poly.tpage = readUShort(data, primitivesOffset);

              if(translucent) {
                final Translucency translucency = Translucency.of(poly.tpage >>> 5 & 0b11);
                for(int i = 0; i < tmdMeshes.translucent.length; i++) {
                  if(tmdMeshes.translucent[i].translucency == translucency) {
                    mesh = tmdMeshes.translucent[i];
                  }
                }
              }
            }

            primitivesOffset += 2;
          }
        } else if(translucent) {
          mesh = tmdMeshes.untexturedTranslucent;
        }

        if(shaded || !lit) {
          for(int tmdVertexIndex = 0; tmdVertexIndex < vertexCount; tmdVertexIndex++) {
            poly.vertices[tmdVertexIndex].colour = readInt(data, primitivesOffset);
            primitivesOffset += 4;
          }
        } else if(!textured) {
          final int colour = readInt(data, primitivesOffset);
          primitivesOffset += 4;

          for(int tmdVertexIndex = 0; tmdVertexIndex < vertexCount; tmdVertexIndex++) {
            poly.vertices[tmdVertexIndex].colour = colour;
          }
        }

        for(int tmdVertexIndex = 0; tmdVertexIndex < vertexCount; tmdVertexIndex++) {
          if(lit) {
            if(gourad || tmdVertexIndex == 0) {
              poly.vertices[tmdVertexIndex].normalIndex = readUShort(data, primitivesOffset);
              primitivesOffset += 2;
            } else {
              poly.vertices[tmdVertexIndex].normalIndex = poly.vertices[0].normalIndex;
            }
          }

          poly.vertices[tmdVertexIndex].vertexIndex = readUShort(data, primitivesOffset);
          primitivesOffset += 2;
        }
        // ---

        // Near-face culling is complicated. LOD culls the entire face if any vertex causes the GTE to error. In
        // order to access the 4th vertex for faces that were quads, we use GL_TRIANGLES_ADJACENCY, and pass the
        // fourth vertex as the adjacent vertex. We pass it for every adjacency even though it's only actually
        // adjacent to one side of the triangle to simplify the geometry shader that does the culling (it doesn't
        // have to care about which adjacency to check).
        final int adjacent1 = mesh.vertexIndex + 3;
        final int adjacent2 = mesh.vertexIndex;

        mesh.indices[mesh.indexOffset++] = mesh.vertexIndex + 2;
        mesh.indices[mesh.indexOffset++] = adjacent1;
        mesh.indices[mesh.indexOffset++] = mesh.vertexIndex + 1;
        mesh.indices[mesh.indexOffset++] = adjacent1;
        mesh.indices[mesh.indexOffset++] = mesh.vertexIndex;
        mesh.indices[mesh.indexOffset++] = adjacent1;

        if(quad) {
          mesh.indices[mesh.indexOffset++] = mesh.vertexIndex + 1;
          mesh.indices[mesh.indexOffset++] = adjacent2;
          mesh.indices[mesh.indexOffset++] = mesh.vertexIndex + 2;
          mesh.indices[mesh.indexOffset++] = adjacent2;
          mesh.indices[mesh.indexOffset++] = mesh.vertexIndex + 3;
          mesh.indices[mesh.indexOffset++] = adjacent2;
        }

        for(final Vertex vertex : poly.vertices) {
          final Vector3f pos = objTable.vert_top_00[vertex.vertexIndex];
          mesh.vertices[mesh.vertexOffset++] = pos.x;
          mesh.vertices[mesh.vertexOffset++] = pos.y;
          mesh.vertices[mesh.vertexOffset++] = pos.z;
          mesh.vertices[mesh.vertexOffset++] = vertex.vertexIndex;

          if(lit) {
            final Vector3f normal;

            if(vertex.normalIndex >= objTable.normal_top_08.length) {
              normal = new Vector3f();
            } else {
              normal = objTable.normal_top_08[vertex.normalIndex];
            }

            mesh.vertices[mesh.vertexOffset++] = normal.x;
            mesh.vertices[mesh.vertexOffset++] = normal.y;
            mesh.vertices[mesh.vertexOffset++] = normal.z;
          } else {
            mesh.vertexOffset += NORM_SIZE;
          }

          if(textured) {
            final Bpp bpp = Bpp.of(poly.tpage >>> 7 & 0b11);

            // 24bpp textures use normalized coordinates
            if(bpp == Bpp.BITS_24) {
              if((textureWidth | textureHeight) == 0) {
                throw new RuntimeException("24bpp textures must have texture width/height specified");
              }

              mesh.vertices[mesh.vertexOffset++] = (float)vertex.u / textureWidth;
              mesh.vertices[mesh.vertexOffset++] = (float)vertex.v / textureHeight;
            } else {
              mesh.vertices[mesh.vertexOffset++] = vertex.u;
              mesh.vertices[mesh.vertexOffset++] = vertex.v;
            }

            mesh.vertices[mesh.vertexOffset++] = poly.tpage;
            mesh.vertices[mesh.vertexOffset++] = poly.clut;
          } else {
            mesh.vertexOffset += UV_SIZE + TPAGE_SIZE + CLUT_SIZE;
          }

          if(coloured) {
            MathHelper.colourToFloat(vertex.colour, mesh.vertices, mesh.vertexOffset);

            // Textures recolours use a range of 0..2 instead of 0..1, so 0xff is actually 2x bright
            if(textured) {
              mesh.vertices[mesh.vertexOffset    ] *= 2.0f;
              mesh.vertices[mesh.vertexOffset + 1] *= 2.0f;
              mesh.vertices[mesh.vertexOffset + 2] *= 2.0f;
              mesh.vertices[mesh.vertexOffset + 3] *= 2.0f;
            }

            mesh.vertexOffset += COLOUR_SIZE;
          } else {
            mesh.vertices[mesh.vertexOffset++] = 1.0f;
            mesh.vertices[mesh.vertexOffset++] = 1.0f;
            mesh.vertices[mesh.vertexOffset++] = 1.0f;
            mesh.vertices[mesh.vertexOffset++] = 1.0f;
          }

          int flags = 0;

          if(lit) {
            flags |= LIT_FLAG;
          }

          if(textured) {
            flags |= TEXTURED_FLAG;
          }

          if(coloured) {
            flags |= COLOURED_FLAG;
          }

          if(translucent) {
            flags |= TRANSLUCENT_FLAG;
            if(!textured || uniformLit) {
              backfaceCulling = false;
            }
          }

          if(quad) {
            flags |= QUAD_FLAG;
          }

          mesh.vertices[mesh.vertexOffset++] = flags;
        }

        mesh.vertexIndex += vertexCount;
      }
    }

    return new Part(tmdMeshes, backfaceCulling);
  }

  private static TmdObjLoaderMeshes getTranslucencySizes(final TmdPart objTable, final int specialFlags) {
    int opaqueVertexSize = 0;
    int opaqueIndexSize = 0;
    int untexturedTranslucentVertexSize = 0;
    int untexturedTranslucentIndexSize = 0;
    final int[] translucentVertexSizes = new int[Translucency.values().length];
    final int[] translucentIndexSizes = new int[Translucency.values().length];
    boolean anyTextured = false;

    for(int primitiveIndex = 0; primitiveIndex < objTable.primitives_10.length; primitiveIndex++) {
      final TmdObjTable1c.Primitive primitive = objTable.primitives_10[primitiveIndex];

      final int command = (primitive.header() | specialFlags) & 0xff04_0000;
      final int primitiveId = command >>> 24;

      final boolean quad = (primitiveId & 0b1000) != 0;
      final boolean textured = (primitiveId & 0b100) != 0;
      final boolean translucent = ((primitiveId | specialFlags) & 0b10) != 0;

      if(textured) {
        anyTextured = true;
      }

      final int vertexCount = quad ? 4 : 3;
      final int indexCount = quad ? 6 : 3;

      int vertexSize = POS_SIZE;
      vertexSize += NORM_SIZE;
      vertexSize += UV_SIZE + TPAGE_SIZE + CLUT_SIZE;
      vertexSize += COLOUR_SIZE;
      vertexSize += FLAGS_SIZE;

      for(final byte[] data : primitive.data()) {
        if(translucent && textured) {
          final int tpage = readUShort(data, 6);
          final Translucency translucency = Translucency.of(tpage >>> 5 & 0b11);
          translucentVertexSizes[translucency.ordinal()] += vertexSize * vertexCount;
          translucentIndexSizes[translucency.ordinal()] += indexCount;
        } else if(translucent) {
          untexturedTranslucentVertexSize += vertexSize * vertexCount;
          untexturedTranslucentIndexSize += indexCount;
        } else {
          opaqueVertexSize += vertexSize * vertexCount;
          opaqueIndexSize += indexCount;
        }
      }
    }

    final TmdObjLoaderMeshes meshes = new TmdObjLoaderMeshes();

    if(opaqueVertexSize != 0) {
      meshes.opaque = new TmdObjLoaderMesh(opaqueVertexSize, opaqueIndexSize, anyTextured, false, null);
    }

    if(untexturedTranslucentVertexSize != 0) {
      meshes.untexturedTranslucent = new TmdObjLoaderMesh(untexturedTranslucentVertexSize, untexturedTranslucentIndexSize, false, true, null);
    }

    final List<TmdObjLoaderMesh> translucent = new ArrayList<>();
    for(int i = 0; i < translucentVertexSizes.length; i++) {
      if(translucentVertexSizes[i] != 0) {
        translucent.add(new TmdObjLoaderMesh(translucentVertexSizes[i], translucentIndexSizes[i], anyTextured, true, Translucency.values()[i]));
      }
    }
    meshes.translucent = translucent.toArray(TmdObjLoaderMesh[]::new);

    return meshes;
  }

  private static int readUByte(final byte[] data, final int offset) {
    return data[offset] & 0xff;
  }

  private static int readUShort(final byte[] data, final int offset) {
    return (int)MathHelper.get(data, offset, Short.BYTES);
  }

  private static int readInt(final byte[] data, final int offset) {
    return (int)MathHelper.get(data, offset, Integer.BYTES);
  }
}
