package legend.game.combat.hd;

import com.google.gson.JsonParser;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static legend.game.combat.hd.UserBattleReplacement.requirePlain;

/** Immutable Studio import, independently selected for a normal battle form. */
public final class UserWeaponReplacement {
  private UserWeaponReplacement() {}

  public record StringData(float x, float z, float low, float high, byte[] weights, boolean turn) {}
  public record Verified(String name, String sha, byte[] mesh, byte[] png, Vector3f axis, StringData string) {}

  private static String hash(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch(NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static byte[] read(Path path, int limit) throws IOException {
    requirePlain(path, false);
    if(Files.size(path) > limit) throw new IOException("Oversize " + path);
    return Files.readAllBytes(path);
  }

  private static Path selection(Path root, BattleCharacters.Entry c) throws IOException {
    if(c == null || !c.equals(BattleCharacters.byId(c.id())) || c.weaponProperty() == null)
      throw new IOException("Choose a playable battle form with a weapon.");
    return root.resolve(c.id() + "-weapon-v1.txt");
  }

  public static void disable(Path state, BattleCharacters.Entry c) throws IOException {
    Path file = selection(UserBattleReplacement.root(state), c);
    if(!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      requirePlain(file, false);
      Files.delete(file);
    }
  }

  public static Verified selected(Path state, BattleCharacters.Entry c) throws IOException {
    Path root = UserBattleReplacement.root(state);
    Path file = selection(root, c);
    if(Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
    String[] fields = new String(read(file, 256), java.nio.charset.StandardCharsets.US_ASCII).strip().split(" ");
    if(fields.length != 4 || !fields[0].equals(c.nativeModelSha256()) || !fields[1].equals(Integer.toString(c.propPart()))
        || !fields[2].matches("[0-9a-f]{64}") || !fields[3].matches("auto|rigid"))
      throw new IOException("Invalid battle weapon selection");
    return verify(root.resolve("weapon-" + fields[2]), c, fields[2], fields[3].equals("auto"));
  }

  public static Verified install(Path state, BattleCharacters.Entry c, Path source, String sha, boolean pull) throws IOException {
    Path root = UserBattleReplacement.root(state);
    Path file = selection(root, c);
    Verified input = verify(source.toAbsolutePath().normalize(), c, sha, pull);
    Files.createDirectories(root);
    requirePlain(root, true);
    Path dir = root.resolve("weapon-" + sha);
    Path stage = null, temp = null;
    try {
      if(Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
        stage = Files.createTempDirectory(root, ".weapon-");
        Files.write(stage.resolve("mesh.trls"), input.mesh());
        Files.write(stage.resolve("basecolor.png"), input.png());
        for(String name : new String[]{"attach.json", "manifest.json"})
          Files.write(stage.resolve(name), read(source.toAbsolutePath().normalize().resolve(name), 65536));
        verify(stage, c, sha, pull);
        Files.move(stage, dir, StandardCopyOption.ATOMIC_MOVE);
      }
      Verified result = verify(dir, c, sha, pull);
      if(!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) requirePlain(file, false);
      temp = Files.createTempFile(root, ".weapon-", ".tmp");
      Files.writeString(temp, c.nativeModelSha256() + " " + c.propPart() + " " + sha + (pull ? " auto" : " rigid"));
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      return result;
    } finally {
      discard(stage);
      discard(temp);
    }
  }

  /** Removes an aborted staging file or flat staging directory; a path already moved into place no longer exists. */
  private static void discard(Path path) {
    if(path == null) return;
    try {
      if(Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
        try(var children = Files.newDirectoryStream(path)) {
          for(Path child : children) Files.deleteIfExists(child);
        }
      }
      Files.deleteIfExists(path);
    } catch(IOException | RuntimeException ignored) {
      // Best effort: the ".weapon-" prefix marks it as safe to remove by hand.
    }
  }

  private static Verified verify(Path dir, BattleCharacters.Entry c, String sha, boolean pull) throws IOException {
    requirePlain(dir, true);
    byte[] manifest = read(dir.resolve("manifest.json"), 65536);
    if(!hash(manifest).equals(sha)) throw new IOException("Save the current placement before installing.");
    byte[] attach = read(dir.resolve("attach.json"), 65536);
    byte[] mesh = read(dir.resolve("mesh.trls"), 128 << 20);
    byte[] png = read(dir.resolve("basecolor.png"), 64 << 20);
    try {
      var m = JsonParser.parseString(new String(manifest, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
      var f = m.getAsJsonObject("files");
      var a = JsonParser.parseString(new String(attach, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
      String name = m.get("asset").getAsString();
      if(!hash(mesh).equals(f.get("mesh.trls").getAsString()) || !hash(png).equals(f.get("basecolor.png").getAsString())
          || !hash(attach).equals(f.get("attach.json").getAsString()) || !name.equals(a.get("prop").getAsString())
          || !name.equals(a.get("import_id").getAsString()) || !a.get("imported").getAsBoolean()
          || !m.get("imported").getAsBoolean() || !c.id().equalsIgnoreCase(a.get("preview_character").getAsString())
          || a.get("mesh_units_per_metre").getAsFloat() != 1000 || !a.get("mode").getAsString().equals("rigid_part"))
        throw new IOException("Weapon identity, character or payload mismatch.");
      var v = a.getAsJsonArray("shaft_axis_local");
      Vector3f axis = new Vector3f(v.get(0).getAsFloat(), v.get(1).getAsFloat(), v.get(2).getAsFloat());
      if(!axis.isFinite() || Math.abs(axis.length()-1) > .001f) throw new IOException("Invalid shaft direction");
      ByteBuffer image = ByteBuffer.wrap(png);
      if(image.getLong() != 0x89504e470d0a1a0aL || image.getInt(16) <= 0 || image.getInt(20) <= 0
          || image.getInt(16) > 8192 || image.getInt(20) > 8192) throw new IOException("Invalid weapon PNG");
      ByteBuffer b = ByteBuffer.wrap(mesh).order(ByteOrder.LITTLE_ENDIAN);
      int n = m.get("vertices").getAsInt(), t = m.get("triangles").getAsInt();
      if(n < 3 || n > 1500000 || t < 1 || 16L+32L*n+12L*t != mesh.length || b.getInt()!=0x534c5254
          || b.getInt()!=1 || b.getInt()!=n || b.getInt()!=3*t) throw new IOException("Invalid weapon mesh");
      for(int i=0;i<8*n;i++) if(!Float.isFinite(b.getFloat())) throw new IOException("Nonfinite vertex");
      while(b.hasRemaining()) if(Integer.compareUnsigned(b.getInt(), n)>=0) throw new IOException("Invalid mesh index");
      return new Verified(name, sha, mesh, png, axis.normalize(), c.isBow() && pull ? chord(b,n,axis) : null);
    } catch(RuntimeException malformed) {
      throw new IOException("Malformed weapon package", malformed);
    }
  }

  /**
   * A continuous narrow chord behind the grip, sampled on both sides of the centre. The engine expects the string on the -X side of
   * the axis-aligned bow. If the author oriented the bow the other way round, the string is looked for at +X as well and the result
   * is marked {@code turn}: the engine then adds a half turn about the bow axis, so the string always faces the archer.
   *
   * <p>The vertices that move with the string are the ones on the chord, plus every other vertex of a connected piece of the mesh that
   * is mostly chord and stays close to it. A rope is thicker than the chord radius; moving only its core would drag a web of stretched
   * triangles across the bow.
   */
  private static StringData chord(ByteBuffer b, int count, Vector3f axis) {
    Quaternionf q = new Quaternionf().rotationTo(axis, new Vector3f(0,1,0));
    Vector3f p = new Vector3f();
    float lo=0, hi=0;
    b.position(16);
    for(int i=0;i<count;i++) {
      q.transform(p.set(b.getFloat(),b.getFloat(),b.getFloat()));
      lo=Math.min(lo,p.y);
      hi=Math.max(hi,p.y);
    }
    float span=hi-lo;
    if(lo > -.25f*span || hi < .25f*span || span < 1) return null;
    for(int turn=0;turn<2;turn++) {
      float sign = turn == 0 ? 1 : -1;
      float x=0, z=0;
      b.position(16);
      for(int i=0;i<count;i++) {
        q.transform(p.set(b.getFloat(),b.getFloat(),b.getFloat()));
        if(p.x*sign<x) { x=p.x*sign; z=p.z*sign; }
      }
      if(x > -.04f*span) continue;
      boolean[] seed=new boolean[count];
      float[] radius=new float[count];
      int bins=0;
      b.position(16);
      for(int i=0;i<count;i++) {
        q.transform(p.set(b.getFloat(),b.getFloat(),b.getFloat()));
        radius[i]=(float)Math.hypot(p.x*sign-x,p.z*sign-z);
        seed[i]=radius[i]<span*.012;
        if(seed[i]) bins |= 1 << Math.min(7,(int)((p.y-lo)*8/span));
      }
      if(bins!=255) continue;
      boolean[] moves=pieces(b,count,seed,radius,span);
      ByteBuffer out=ByteBuffer.allocate(16+4*count).order(ByteOrder.LITTLE_ENDIAN);
      out.putInt(0x57525453).putInt(1).putInt(count).putInt(0);
      for(int i=0;i<count;i++) out.putFloat(moves[i] ? 1 : 0);
      return new StringData(x,z,lo,hi,out.array(),turn == 1);
    }
    return null;
  }

  /**
   * Marks the chord vertices, and widens them to whole connected pieces that are at least a tenth chord and never stray more than
   * 5% of the bow length from it. A piece that does not qualify (a limb, a grip wrap) keeps only its chord vertices.
   */
  private static boolean[] pieces(ByteBuffer b, int count, boolean[] seed, float[] radius, float span) {
    int[] parent=new int[count];
    for(int i=0;i<count;i++) parent[i]=i;
    int indexStart=16+32*count;
    int indices=(b.limit()-indexStart)/4;
    for(int t=0;t+2<indices;t+=3) {
      int a=root(parent,b.getInt(indexStart+4*t));
      int c=root(parent,b.getInt(indexStart+4*(t+1)));
      int d=root(parent,b.getInt(indexStart+4*(t+2)));
      parent[c]=a;
      parent[root(parent,d)]=a;
    }
    int[] size=new int[count], seeds=new int[count];
    float[] reach=new float[count];
    for(int i=0;i<count;i++) {
      int r=root(parent,i);
      size[r]++;
      if(seed[i]) seeds[r]++;
      reach[r]=Math.max(reach[r],radius[i]);
    }
    boolean[] moves=new boolean[count];
    for(int i=0;i<count;i++) {
      int r=root(parent,i);
      moves[i]=seed[i] || (seeds[r]*10 >= size[r] && reach[r] <= .05f*span);
    }
    return moves;
  }

  private static int root(int[] parent, int i) {
    while(parent[i]!=i) {
      parent[i]=parent[parent[i]];
      i=parent[i];
    }
    return i;
  }
}
