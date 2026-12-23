package legend.game.posestudio;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.util.HashSet;
import java.util.List;

/** Read-only actor discovery, independent of the released correction target schema. */
final class NativeActors {
  static final String CAPABILITY = "native_actors.v1";
  static final String FIELD = "native_actors";
  private static final Gson GSON = new Gson();

  record Source(String path, String sha256) { }
  record Asset(String namespace, String domain, Source model, Source texture, String variant, String partLayout, int parts) { }
  record Scene(String domain, int disc, int chapter, int cut, int spawn, int encounter, int stage) { }
  record Animation(int slot, String source, String fingerprint, int keys, int frames, float keyPosition) { }
  record Key(String session, long sceneGeneration, long lifetime, long modelGeneration) { }
  record Actor(long lifetime, long modelGeneration, int scriptSlot, int actorSlot, int loadedModelIndex, int nativeId,
               String category, String name, boolean loaded, boolean hidden, boolean inactive,
               boolean nativeSubmitted, boolean hdSubmitted, Asset asset, String unavailableReason, Animation animation,
               float scaleX, float scaleY, float scaleZ, legend.game.npc.NpcTargetSnapshot npcTarget) {
    boolean rendered() {
      return this.nativeSubmitted || this.hdSubmitted;
    }
  }

  record Snapshot(int version, long sceneGeneration, Scene scene, List<Actor> actors) {
    static final Snapshot UNAVAILABLE = new Snapshot(0, 0, null, List.of());

    Snapshot {
      actors = actors == null ? List.of() : List.copyOf(actors);
    }

    Key key(final String session, final Actor actor) {
      return new Key(session, this.sceneGeneration, actor.lifetime, actor.modelGeneration);
    }

    Actor find(final String session, final Key key) {
      if(key == null || !session.equals(key.session) || this.sceneGeneration != key.sceneGeneration) {
        return null;
      }
      for(final Actor actor : this.actors) {
        if(actor.lifetime == key.lifetime && actor.modelGeneration == key.modelGeneration && !actor.inactive) {
          return actor;
        }
      }
      return null;
    }
  }

  private NativeActors() { }

  static Snapshot parse(final JsonObject snapshot) {
    if(!snapshot.has(FIELD) || !snapshot.get(FIELD).isJsonObject()) {
      return Snapshot.UNAVAILABLE;
    }
    try {
      final Snapshot actors = GSON.fromJson(snapshot.get(FIELD), Snapshot.class);
      if(actors.version != 1 || actors.sceneGeneration < 0 || actors.scene == null && !actors.actors.isEmpty()) {
        return Snapshot.UNAVAILABLE;
      }
      final var lifetimes = new HashSet<Long>();
      for(final Actor actor : actors.actors) {
        if(actor.lifetime <= 0 || actor.modelGeneration <= 0 || !lifetimes.add(actor.lifetime)) {
          return Snapshot.UNAVAILABLE;
        }
      }
      return actors;
    } catch(final JsonParseException | NullPointerException ex) {
      return Snapshot.UNAVAILABLE;
    }
  }
}
