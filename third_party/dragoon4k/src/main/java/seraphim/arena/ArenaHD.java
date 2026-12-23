package seraphim.arena;
import seraphim.pixel.Art;

import legend.core.gpu.Bpp;
import legend.core.gpu.Rect4i;
import legend.core.renderer.*;
import legend.game.combat.Battle;
import legend.game.combat.environment.BattleStage;
import legend.game.modding.events.RenderEvent;
import legend.game.tmd.Tmd;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.McqHeader;
import org.apache.logging.log4j.LogManager;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.io.*;
import java.lang.invoke.MethodHandles;
import seraphim.pixel.Art.Access;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.CRC32;

import static legend.core.GameEngine.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.Scus94491BpeSegment.battlePreloadedEntities_1f8003f4;

/** Overrides only the stage draws queued in Battle.tick. The stock TMD tables,
 * MCQ, VRAM and GPU command streams remain available to scripts and effects. */
@Mod(id="seraphim_arenas", version="^3.0.0")
public final class ArenaHD {
    static final org.apache.logging.log4j.Logger LOG = LogManager.getLogger(ArenaHD.class);
    static final boolean PROBE = Boolean.getBoolean("arena.probe");
    private final Path root = Art.ROOT.resolve("ArenaHD");
    private final Map<Long,Integer> skies = new HashMap<>();
    private Access batch, queued, mesh;
    private Tmd stage;
    private McqHeader sky;
    private Texture panorama;
    private Obj quad;
    private boolean disabled;

    public ArenaHD() {
        try(var in = new DataInputStream(resource("sky.bin"))) {
            for(int n = in.readInt(); n > 0; n--) skies.putIfAbsent(in.readInt() & 0xffffffffL, in.readInt());
            batch = access(RenderEngine.class,"mainBatch",RenderBatch.class);
            queued = access(QueuedModel.class,"obj",Obj.class);
            EVENTS.register(this);
        } catch(Exception ex) {
            LOG.error("Arena HD unavailable on this engine",ex);
        }
    }

    private static Access access(Class<?> owner, String field, Class<?> type) throws ReflectiveOperationException {
        return new Access(owner,field,type);
    }
    static InputStream resource(String name) throws IOException {
        var in = Art.open(ArenaHD.class,"ArenaHD",name);
        if(in == null) throw new FileNotFoundException(name);
        return in;
    }

    private Texture load(String kind, int id, int width, int height) {
        var path = root.resolve(kind).resolve(String.format(Locale.ROOT,"%03d.png",id));
        if(!Files.isRegularFile(path)) {
            LOG.warn("Arena HD missing {}, using retail",path);
            return null;
        }
        Texture texture = Texture.create("Arena " + kind + " " + id, b -> {
            try {Art.pixels(b, java.nio.ByteBuffer.wrap(Files.readAllBytes(path)));}catch(IOException e){throw new IllegalStateException(e);}
            b.minFilter(true);
            b.magFilter(true);
            b.wrapS(kind.equals("Sky"));
            b.wrapT(false);
        });
        if(texture.width != width || texture.height != height) {
            LOG.warn("Arena HD invalid dimensions {}x{} for {}, using retail",texture.width,texture.height,path);
            texture.delete();
            return null;
        }
        texture.persistent = true; // Released explicitly when an overlay/stage changes.
        return texture;
    }

    private void clearSky() {
        if(quad != null) quad.delete();
        if(panorama != null) panorama.delete();
        quad = null;
        panorama = null;
        sky = null;
    }

    private void bindSky(McqHeader next) {
        clearSky();
        sky = next;
        if(next == null || next.screenWidth_14 <= 16 || next.screenHeight_16 <= 16) return;
        // MCQ and model loads finish independently, sometimes in different frames.
        // Match the actual data instead of binding the next stage's art too early.
        var crc = new CRC32();
        crc.update(next.imageData.getBytes());
        Integer id = skies.get(crc.getValue());
        if(id == null) return;
        try {
            int w = next.screenWidth_14, h = next.screenHeight_16;
            panorama = load("Sky",id,w*10,h*10);
            if(panorama == null) return;
            boolean offset = next.magic_00 == McqHeader.MAGIC_2;
            quad = new QuadBuilder("Arena HD sky " + id)
                .pos(offset ? next.screenOffsetX_28 : 0, offset ? next.screenOffsetY_2a : 0, 0)
                .posSize(w,h).uvSize(1,1).bpp(Bpp.BITS_24).build();
            quad.persistent = true;
            LOG.info("Arena HD sky {} | {}x{}",id,panorama.width,panorama.height);
        } catch(RuntimeException ex) {
            LOG.error("Arena HD retained sky {}",id,ex);
        }
    }

    @EventListener public void render(RenderEvent event) {
        if(disabled) return;
        try {
            var loaded = battlePreloadedEntities_1f8003f4;
            if(!(currentEngineState_8004dd04 instanceof Battle) || loaded == null) {
                 clearSky();
                return;
            }
            var renderer = (RenderBatch)batch.get(RENDERER);
            if(loaded.skyboxObj != null) {
                if(sky != loaded.stageMcq_9cb0) bindSky(loaded.stageMcq_9cb0);
                if(quad != null) {
                    for(int i = 0; i < renderer.orthoPool.size(); i++) {
                        var entry = renderer.orthoPool.get(i);
                        if(queued.get(entry) == loaded.skyboxObj) {
                            queued.set(entry,quad);
                            entry.texture(panorama);
                        }
                    }
                }
            }
        } catch(RuntimeException ex) {
            disabled = true;
            clearSky(); 
            LOG.error("Arena HD disabled after unexpected engine state",ex);
        }
    }

}
