package legend.game.combat.trellis;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Strict reader for the losslessly prepared approved master. No graphics context required. */
public record TrellisMeshData(float[] vertices, int[] indices, float minY, float maxY) {
  /** Existing bundled Assimp importer, following the Legend of Tides loading pattern.
   * Restricted to the audited identity-node, single-material approved master.
   */
  public static TrellisMeshData importApprovedGlb(final Path file) throws IOException {
    return importGlb(file, 210730, 291528);
  }

  /** Counts must come from a separately hash-verified derivative manifest. */
  static TrellisMeshData importGlb(final Path file, final int expectedVertices, final int expectedFaces) throws IOException {
    final var scene=org.lwjgl.assimp.Assimp.aiImportFile(file.toAbsolutePath().toString(),0);
    if(scene==null) throw new IOException(org.lwjgl.assimp.Assimp.aiGetErrorString());
    try {
      if(scene.mNumMeshes()!=1) throw new IOException("Expected approved single mesh");
      final var mesh=org.lwjgl.assimp.AIMesh.create(scene.mMeshes().get(0));
      if(mesh.mNumVertices()!=expectedVertices || mesh.mNumFaces()!=expectedFaces || mesh.mNumBones()!=0
        || mesh.mNormals()==null || mesh.mTextureCoords(0)==null) throw new IOException("Unexpected approved mesh structure");
      float[] vertices=new float[mesh.mNumVertices()*16];
      int[] indices=new int[mesh.mNumFaces()*3];
      float minY=Float.POSITIVE_INFINITY,maxY=Float.NEGATIVE_INFINITY;
      for(int i=0;i<mesh.mNumVertices();i++) {
        var p=mesh.mVertices().get(i);var n=mesh.mNormals().get(i);var uv=mesh.mTextureCoords(0).get(i);
        int o=i*16;
        vertices[o]=finite(p.x());vertices[o+1]=finite(p.y());vertices[o+2]=finite(p.z());
        vertices[o+4]=finite(n.x());vertices[o+5]=finite(n.y());vertices[o+6]=finite(n.z());
        // Assimp's glTF importer flips V. Restore glTF's image convention, as Tides does.
        vertices[o+7]=finite(uv.x());vertices[o+8]=finite(1.0f-uv.y());
        vertices[o+9]=3<<7;
        for(int c=11;c<15;c++) vertices[o+c]=1;
        vertices[o+15]=2;
        minY=Math.min(minY,p.y());maxY=Math.max(maxY,p.y());
      }
      for(int i=0;i<mesh.mNumFaces();i++) {
        var face=mesh.mFaces().get(i);
        if(face.mNumIndices()!=3) throw new IOException("Nontriangle in approved mesh");
        for(int j=0;j<3;j++) indices[i*3+j]=face.mIndices().get(j);
      }
      return new TrellisMeshData(vertices,indices,minY,maxY);
    } finally { org.lwjgl.assimp.Assimp.aiReleaseImport(scene); }
  }

  public static TrellisMeshData read(final Path file) throws IOException {
    return decode(Files.readAllBytes(file));
  }

  public static TrellisMeshData decode(final byte[] bytes) throws IOException {
    final ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    if(bytes.length < 16 || b.getInt() != 0x534c5254 || b.getInt() != 1) {
      throw new IOException("Invalid TRLS header");
    }
    final int count = b.getInt();
    final int indexCount = b.getInt();
    if(count <= 0 || count > 2_000_000 || indexCount <= 0 || indexCount % 3 != 0
      || 16L + count * 32L + indexCount * 4L != bytes.length) {
      throw new IOException("Invalid TRLS counts/length");
    }
    final float[] vertices = new float[count * 16];
    float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
    for(int i = 0; i < count; i++) {
      for(int c = 0; c < 3; c++) vertices[i * 16 + c] = finite(b.getFloat());
      minY = Math.min(minY, vertices[i * 16 + 1]);
      maxY = Math.max(maxY, vertices[i * 16 + 1]);
    }
    for(int i = 0; i < count; i++) {
      for(int c = 0; c < 3; c++) vertices[i * 16 + 4 + c] = finite(b.getFloat());
    }
    for(int i = 0; i < count; i++) {
      vertices[i * 16 + 7] = finite(b.getFloat());
      vertices[i * 16 + 8] = finite(b.getFloat());
      vertices[i * 16 + 9] = 3 << 7; // Existing direct RGB texture path, not VRAM/CLUT.
      for(int c = 11; c < 15; c++) vertices[i * 16 + c] = 1.0f;
      vertices[i * 16 + 15] = 2; // Textured, unlit color diagnostic. No false PBR claim.
    }
    if(maxY <= minY) throw new IOException("Zero-height mesh");
    final int[] indices = new int[indexCount];
    for(int i = 0; i < indexCount; i++) {
      indices[i] = b.getInt();
      if(indices[i] < 0 || indices[i] >= count) throw new IOException("Index outside vertex array");
    }
    return new TrellisMeshData(vertices, indices, minY, maxY);
  }

  private static float finite(final float f) throws IOException {
    if(!Float.isFinite(f)) throw new IOException("Nonfinite mesh component");
    return f;
  }
}
