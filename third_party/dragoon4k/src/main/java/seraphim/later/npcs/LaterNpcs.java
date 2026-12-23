package seraphim.later.npcs;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.core.renderer.Obj;
import legend.core.renderer.TextureBuilder;
import legend.game.modding.events.submap.SubmapObjectTextureEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SubmapObject210;
import legend.game.tim.Tim;
import legend.game.tmd.TmdObjLoader;
import legend.game.tmd.TmdObjTable1c;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import seraphim.pixel.Art.Access;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.CRC32;

@Mod(id="later_npcs", version="^3.0.0")
public final class LaterNpcs {
    private static final Logger LOG = LogManager.getLogger(LaterNpcs.class);
    private static final boolean smoke = Boolean.getBoolean("later.smoke");
    private record Route(int slot, String atlas, int parts, long uv, long tim, int width, int height,
                         boolean smooth) {
        int scaled(int dimension) {
            return Math.round(2048f * dimension / Math.max(width, height));
        }
    }
    // A cut can load from a different bank after a story transition.
    private record Location(int disc, int cut) {}
    private static final Map<Location, List<Route>> routes = new HashMap<>();
    private static final Map<TmdObjTable1c, Route> shared = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Access mesh;
    private static final Access textures;

    static {
        Access obj = null, pxls = null;
        try (var in = Art.open(LaterNpcs.class,"Discs2-4NPCs","routes.txt")) {
            if (in == null) throw new IOException("Missing NPC routes");
            obj = new Access(TmdObjTable1c.class, "obj", Obj.class);
            pxls = new Access(RetailSubmap.class, "pxls", List.class);
            for (String line : new String(in.readAllBytes(), StandardCharsets.US_ASCII).replace("\r","").split("\n")) {
                var f = line.split(" ");
                var location = new Location(Integer.parseInt(f[0]), Integer.parseInt(f[1]));
                var r = new Route(Integer.parseInt(f[2]), f[3], Integer.parseInt(f[4]),
                        Long.parseLong(f[5]), Long.parseLong(f[6]), Integer.parseInt(f[7]),
                        Integer.parseInt(f[8]), f[9].equals("1"));
                routes.computeIfAbsent(location, ignored -> new ArrayList<>()).add(r);
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException ex) {
            routes.clear();
            LOG.error("Discs 2-4 NPCs disabled. Keeping original textures.", ex);
        }
        mesh = obj;
        textures = pxls;
    }

    public LaterNpcs() {
        if (!routes.isEmpty()) GameEngine.EVENTS.register(this);
    }

    private static long uv(TmdObjTable1c[] parts) {
        var crc = new CRC32();
        for (var part : parts) for (var group : part.primitives_10) {
            if ((group.header() & 0x4000000) == 0) continue;
            int vertices = (group.header() & 0x8000000) == 0 ? 3 : 4;
            for (var data : group.data()) for (int i = 0; i < vertices; i++) {
                crc.update(data[4*i]);
                crc.update(data[4*i+1]);
            }
        }
        return crc.getValue();
    }

    private static boolean matches(Route r, RetailSubmap map, List<Tim> originals) {
        if (r.slot >= map.objects.size() || r.slot >= originals.size()) { LOG.warn("route slot {} bounds objects={} originals={}", r.slot, map.objects.size(), originals.size()); return false; }
        var model = map.objects.get(r.slot).model;
        var tim = originals.get(r.slot);
        if (model == null || tim == null) { LOG.warn("route slot {} null model={} tim={}", r.slot, model, tim); return false; }
        if (tim.getImageRect().h != r.height || tim.getImageRect().w * tim.getBpp().widthDivisor != r.width) {
            LOG.warn("route slot {} tim dims {}x{} expected {}x{}", r.slot, tim.getImageRect().w*tim.getBpp().widthDivisor, tim.getImageRect().h, r.width, r.height); return false; }
        var parts = model.tmdPtr_00.tmd.objTable;
        if (parts.length != r.parts) { LOG.warn("route slot {} parts actual {} expected {}", r.slot, parts.length, r.parts); return false; }
        long uvActual = uv(parts);
        if (uvActual != r.uv) { LOG.warn("route slot {} uv expected {} actual {}", r.slot, r.uv, uvActual); return false; }
        var crc = new CRC32();
        crc.update(tim.getData().getBytes());
        long actual = crc.getValue();
        if (actual != r.tim) LOG.warn("TIM CRC slot {} atlas {} expected {} actual {}", r.slot, r.atlas, r.tim, actual);
        return actual == r.tim;
    }

    private static byte[] load(Route r) throws IOException {
        try (var in = Art.open(LaterNpcs.class,"Discs2-4NPCs",r.atlas + ".png")) {
            if (in == null) throw new IOException("Missing atlas " + r.atlas);
            byte[] bytes = in.readAllBytes();
            ByteBuffer header = ByteBuffer.wrap(bytes);
            if (bytes.length < 26 || header.getLong() != 0x89504e470d0a1a0aL ||
                    !Art.sameAspect(header.getInt(16), header.getInt(20), r.width, r.height) ||
                    header.get(24) != 8 || header.get(25) != 6) {
                throw new IOException("Incorrect dimensions or format for atlas " + r.atlas);
            }
            return bytes;
        }
    }

    private static void upload(TextureBuilder builder, byte[] png, boolean smooth) {
        var buffer = java.nio.ByteBuffer.allocate(png.length);
        try {
            Art.pixels(builder,buffer.put(png).flip());
            builder.minFilter(smooth);
            builder.magFilter(smooth);
            builder.wrapS(false);
            builder.wrapT(false);
        } finally {
            
        }
    }

    @EventListener
    @SuppressWarnings("unchecked")
    public void bind(SubmapObjectTextureEvent event) {
        if (event.disk < 2 || event.disk > 4 || !(event.getSubmap() instanceof RetailSubmap map)) return;
        int disc = event.disk, cut = event.submapCut;
        var entries = routes.get(new Location(disc, cut));
        if (entries == null) return;
        var originals = (List<Tim>)textures.get(map);
        // Retail texture aliases share one VRAM adjustment. Bind the complete group or none.
        Set<Long> skip = new HashSet<>();
        for (var r : entries) {
            if (event.textures.containsKey(r.slot)) { LOG.warn("route slot {} already overridden", r.slot); skip.add(r.tim); }
            else if (!matches(r, map, originals)) skip.add(r.tim);
        }
        // Only the current cut retains encoded PNG bytes. Decode one upload at a time.
        Map<String, byte[]> images = new HashMap<>();
        for (var r : entries) {
            if (skip.contains(r.tim) || images.containsKey(r.atlas)) continue;
            try {
                images.put(r.atlas, load(r));
            } catch (IOException ex) {
                skip.add(r.tim);
                LOG.error("Discs 2-4 NPCs failed to read " + r.atlas, ex);
            }
        }
        int count = 0;
        for (var r : entries) {
            if (skip.contains(r.tim)) continue;
            var png = images.get(r.atlas);
            event.textures.put(r.slot, builder -> {
                upload(builder, png, r.smooth);
                if (smoke) LOG.info("Disc {} NPCs cut {} decoded slot {} {} {}x{}",
                        disc, cut, r.slot, r.atlas, r.scaled(r.width), r.scaled(r.height));
            });
            var first = map.objects.get(r.slot).model.tmdPtr_00.tmd.objTable[0];
            shared.put(first, r);
            count++;
        }
        if (!skip.isEmpty()) LOG.warn("Disc {} NPCs cut {} skipped changed or overridden TIM CRCs {}", disc, cut, skip);
        LOG.info("Disc {} NPCs cut {} bound {}/{} slots ({} atlases)", disc, cut, count, entries.size(), images.size());
    }

    // A scripted model swap can invalidate a mesh still used by another actor.
    // Restore it with the original UV dimensions before the retail lazy loader runs.
    @EventListener
    public void beforeRender(ScriptLifecycleEvent event) {
        if (event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK) return;
        var state = GameEngine.SCRIPTS.getState(event.scriptIndex);
        if (state == null || !(state.innerStruct_00 instanceof SubmapObject210 actor) ||
                actor.hidden_128 || actor.texture == null) return;
        var parts = actor.model_00.modelParts_00;
        if (parts == null || parts.length == 0 || parts[0].tmd_08 == null) return;
        var first = parts[0].tmd_08;
        if (mesh.get(first) != null) return;
        var r = shared.get(first);
        if (r != null) TmdObjLoader.fromModel("Discs 2-4 NPC " + actor.sobjIndex_12e, actor.model_00, r.width, r.height);
    }
}
