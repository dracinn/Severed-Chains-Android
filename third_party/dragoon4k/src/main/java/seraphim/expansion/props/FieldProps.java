package seraphim.expansion.props;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import legend.core.gpu.Gpu;
import legend.core.gpu.GpuCommandCopyVramToVram;
import legend.core.renderer.Texture;
import legend.core.renderer.TextureDataType;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.submap.SMap;
import legend.game.tmd.UvAdjustmentMetrics14;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import java.util.function.Consumer;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.DrgnFiles.drgnBinIndex_800bc058;
import legend.core.renderer.Obj;
import legend.core.renderer.TextureBuilder;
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

@Mod(id="field_props", version="^3.0.0")
public final class FieldProps {
    private static final Logger LOG = LogManager.getLogger(FieldProps.class);
    private static final boolean smoke = Boolean.getBoolean("props.smoke");
    private record Route(int slot, String atlas, int parts, long uv, long tim, int width, int height,
                         boolean smooth) {
        int scaled(int dimension) {
            return Math.round(2048f * dimension / Math.max(width, height));
        }
    }
    // A cut can load from a different bank after a story transition.
    private record Location(int disc, int cut) {}
    private static final Map<Location, List<Route>> routes = new HashMap<>();
    private final Map<TmdObjTable1c, Page> shared = new IdentityHashMap<>();
    private final List<Page> animated = new ArrayList<>();
    private RetailSubmap current;
    private boolean captured;
    private ByteBuffer scratch;
    private static Access overrides, queues, sx, sy, dx, dy, w, h;
    private static final Access mesh;
    private static final Access textures;

    static {
        Access obj = null, pxls = null;
        try (var in = Art.open(FieldProps.class,"FieldProps","routes.txt")) {
            if (in == null) throw new IOException("Missing prop routes");
            obj = new Access(TmdObjTable1c.class, "obj", Obj.class);
            pxls = new Access(RetailSubmap.class, "pxls", List.class);
            overrides = new Access(RetailSubmap.class, "sobjTextureOverrides", Int2ObjectMap.class);
            queues = new Access(Gpu.class, "zQueues", List[].class);
            var type = GpuCommandCopyVramToVram.class;
            
            sx = new Access(type, "sourceX", int.class);
            sy = new Access(type, "sourceY", int.class);
            dx = new Access(type, "destX", int.class);
            dy = new Access(type, "destY", int.class);
            w = new Access(type, "width", int.class);
            h = new Access(type, "height", int.class);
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
            LOG.error("Field props disabled. Keeping original textures.", ex);
        }
        mesh = obj;
        textures = pxls;
    }

    public FieldProps() {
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
        try (var in = Art.open(FieldProps.class,"FieldProps",r.atlas + ".png")) {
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
        var buffer = MemoryUtil.memAlloc(png.length);
        try {
            Art.pixels(builder,buffer.put(png).flip());
            builder.minFilter(smooth);
            builder.magFilter(smooth);
            builder.wrapS(false);
            builder.wrapT(false);
        } finally {
            
        }
    }

    // Keep the stock VRAM page, addresses and scripts. Only the polygon's
    // sampler changes. UvAdjustmentMetrics14.PNG by itself uses VRAM (0,0).
    private static final class PngPage extends UvAdjustmentMetrics14 {
        PngPage(UvAdjustmentMetrics14 original) {
            super(original.index, original.clutX, original.clutY, original.tpageX, original.tpageY);
        }
        @Override public void apply(TmdObjTable1c.Primitive p) { PNG.apply(p); }
    }

    private record Box(int x, int y, int width, int height) {}

    // Each animated region is either a non-overlapping frame copy or a cyclic
    // vertical shift. Source and destination coordinates are in retail texels.
    private static final class Region {
        final Box dest;
        int x, y, shift;
        int nextX, nextY, nextShift;
        int revision;
        final Map<Texture, Integer> presented = new WeakHashMap<>();

        Region(Box dest) {
            this.dest = dest;
            x = nextX = dest.x;
            y = nextY = dest.y;
        }

        void commit() {
            if (x != nextX || y != nextY || shift != nextShift) {
                x = nextX;
                y = nextY;
                shift = nextShift;
                revision++;
            }
        }
    }

    private static final class Page {
        final Route r;
        final byte[] png;
        final int left, top;
        final Map<Box, Region> regions = new HashMap<>();
        byte[] source;
        boolean traced;
        Page(Route r, byte[] png, UvAdjustmentMetrics14 uv) {
            this.r = r;
            this.png = png;
            left = uv.tpageX;
            top = uv.tpageY;
        }

        // Decode the source once, on the first visible frame change. Keep
        // transparent RGB and STP alpha as independent, unpremultiplied bytes.
        void decode() {
            if (source != null) return;
            ByteBuffer input = MemoryUtil.memAlloc(png.length);
            try (var stack = MemoryStack.stackPush()) {
                var data = STBImage.stbi_load_from_memory(input.put(png).flip(),
                        stack.mallocInt(1), stack.mallocInt(1), stack.mallocInt(1), 4);
                if (data == null) throw new IllegalStateException("Decode failed " + r.atlas);
                try {
                    source = new byte[data.remaining()];
                    data.duplicate().get(source); // Leave STB positioned at its allocation base for stbi_image_free.
                } finally { STBImage.stbi_image_free(data); }
            } finally {  }
        }

        // Copy commands are in reverse execution order. Scrolling uses two
        // strips through the retail scratch page at 960,256. Keep an exact
        // texel phase so a full turn returns to the original HD rows.
        void capture(List<?> queue) {
            int scratchX = -1, scratchY = -1;
            for (int i = queue.size() - 1; i >= 0; i--) {
                if (!(queue.get(i) instanceof GpuCommandCopyVramToVram copy)) continue;
                int fromX = (int)sx.get(copy), fromY = (int)sy.get(copy);
                int toX = (int)dx.get(copy), toY = (int)dy.get(copy);
                if (toX == 960 && toY == 256) {
                    scratchX = fromX;
                    scratchY = fromY;
                    continue;
                }
                int x = (toX - left)*4, y = toY - top;
                if (x < 0 || y < 0 || x >= r.width || y >= r.height) continue;
                var box = new Box(x, y, (int)w.get(copy)*4, (int)h.get(copy));
                var area = regions.get(box);
                if (area == null) continue;
                if (fromX == 960 && fromY == 256) {
                    if (scratchX != toX || scratchY < toY || scratchY >= toY + box.height) continue;
                    area.nextShift = (area.nextShift + scratchY - toY) % box.height;
                } else {
                    int x0 = (fromX - left)*4, y0 = fromY - top;
                    if (x0 < 0 || y0 < 0 || x0 + box.width > r.width || y0 + box.height > r.height) continue;
                    if (x0 == x && y0 == y) continue; // A retail self-copy holds the last frame.
                    area.nextX = x0;
                    area.nextY = y0;
                }
            }
        }
    }

    // Defer until the retail pages have been allocated and uploaded. This keeps
    // other SubmapObjectTextureEvent bindings intact and gives the animation
    // mirror the exact live VRAM coordinates, including on wide sheets.
    @EventListener
    @SuppressWarnings("unchecked")
    public void bind(SubmapLoadEvent event) {
        reset();
        if (!(event.getSubmap() instanceof RetailSubmap map)) return;
        int disc = drgnBinIndex_800bc058, cut = map.cut;
        var entries = routes.get(new Location(disc, cut));
        if (entries == null) return;
        current = map;
        var originals = (List<Tim>) textures.get(map);
        var bindings = (Int2ObjectMap<Consumer<TextureBuilder>>) overrides.get(map);
        var skip = new HashSet<Long>();
        var images = new HashMap<String, byte[]>();
        for (var r : entries) {
            if (bindings.containsKey(r.slot)) { LOG.warn("route slot {} already overridden", r.slot); skip.add(r.tim); }
            else if (r.slot >= map.uvAdjustments.size()) { LOG.warn("route slot {} no uvAdjustments ({})", r.slot, map.uvAdjustments.size()); skip.add(r.tim); }
            else if (!matches(r, map, originals)) skip.add(r.tim);
        }
        for (var r : entries) {
            if (skip.contains(r.tim) || images.containsKey(r.atlas)) continue;
            try {
                images.put(r.atlas, load(r));
            } catch (IOException ex) {
                skip.add(r.tim);
                LOG.error("Field props failed to read " + r.atlas, ex);
            }
        }
        int count = 0;
        for (var r : entries) {
            if (skip.contains(r.tim)) continue;
            var model = map.objects.get(r.slot).model;
            var first = model.tmdPtr_00.tmd.objTable[0];
            var png = images.get(r.atlas);
            if (!shared.containsKey(first)) {
                var uv = map.uvAdjustments.get(r.slot);
                // Every alias (including overlay slot 16) follows its primary
                // TIM. Only the owner gets adjusted by the retail init loop.
                if (uv.index == 0 || r.slot == 16) {
                    skip.add(r.tim);
                    continue;
                }
                var page = new Page(r, png, uv);
                if (model.ptr_08 != null) {
                    for (var a : model.ptr_08._00) {
                        if (a == null || a.length < 7) continue;
                        var box = new Box(4*a[1], a[2], a[3], a[4]);
                        page.regions.computeIfAbsent(box, Region::new);
                    }
                    if (!page.regions.isEmpty()) animated.add(page);
                }
                map.uvAdjustments.set(r.slot, new PngPage(uv));
                shared.put(first, page);
            }
            bindings.put(r.slot, builder -> {
                upload(builder, png, r.smooth);
                if (smoke) LOG.info("Disc {} props cut {} decoded slot {} {} {}x{}",
                        disc, cut, r.slot, r.atlas, r.scaled(r.width), r.scaled(r.height));
            });
            count++;
        }
        if (!skip.isEmpty()) LOG.warn("Disc {} props cut {} skipped changed or overridden TIM CRCs {}", disc, cut, skip);
        if (smoke) LOG.info("Disc {} props cut {} bound {}/{} slots ({} atlases, {} animated pages)",
                disc, cut, count, entries.size(), images.size(), animated.size());
    }

    private void reset() {
        current = null;
        shared.clear();
        animated.clear();
        captured = false;
    }

    @EventListener
    public void frame(RenderEvent event) {
        if (current == null) return;
        if (!(currentEngineState_8004dd04 instanceof SMap smap) || smap.submap != current) {
            reset();
            return;
        }
        // The GPU exposes the previous tick's copies at startFrame().
        captured = false;
        for (var page : animated) for (var area : page.regions.values()) area.commit();
    }

    // The bake tests visibility at each HD pixel centre. Round half-texel
    // boundaries down, independently for X and Y (1170/64 differs from 2048/112).
    private static int edge(int texel, int resolution, int units) {
        return (2 * texel * resolution + units - 1) / (2 * units);
    }

    private void update(Page page, Region area, Texture texture) {
        if (area.revision == area.presented.getOrDefault(texture, 0)) return;
        var r = page.r;
        var b = area.dest;
        int tw = texture.width, th = texture.height;
        int x = edge(b.x, tw, r.width), y = edge(b.y, th, r.height);
        int width = edge(b.x + b.width, tw, r.width) - x;
        int height = edge(b.y + b.height, th, r.height) - y;
        int length = width * height * 4;
        if (scratch == null || scratch.capacity() < length) scratch = ByteBuffer.allocateDirect(length);
        scratch.clear();
        page.decode();
        int srcX = edge(area.x, tw, r.width);
        boolean aligned = ((area.x - b.x) * tw) % r.width == 0;
        for (int v = 0; v < b.height; v++) {
            int dstRow = edge(b.y + v, th, r.height);
            int dstRows = edge(b.y + v + 1, th, r.height) - dstRow;
            int src = area.y + (v + area.shift) % b.height;
            int srcRow = edge(src, th, r.height);
            int srcRows = edge(src + 1, th, r.height) - srcRow;
            for (int i = 0; i < dstRows; i++) {
                int row = (srcRow + Math.min(i, srcRows - 1)) * tw;
                if (aligned) {
                    scratch.put(page.source, (row + srcX) * 4, width * 4);
                    continue;
                }
                // A logical texel can span 18 or 19 HD samples. Clamp the
                // extra sample inside that texel, keeping its exact STP bit.
                for (int u = 0; u < b.width; u++) {
                    int start = edge(area.x + u, tw, r.width);
                    int count = edge(area.x + u + 1, tw, r.width) - start;
                    int needed = edge(b.x + u + 1, tw, r.width) - edge(b.x + u, tw, r.width);
                    scratch.put(page.source, (row + start) * 4, Math.min(count, needed) * 4);
                    if (needed > count) scratch.put(page.source, (row + start + count - 1) * 4, 4);
                }
            }
        }
        texture.data(x, y, width, height, TextureDataType.UBYTE, scratch.flip());
        area.presented.put(texture, area.revision);
        if (smoke && !page.traced) {
            LOG.info("Props animation {} dst={} src={},{} shift={}", r.atlas, b, area.x, area.y, area.shift);
            page.traced = true;
        }
    }

    @EventListener
    public void beforeRender(ScriptLifecycleEvent event) {
        if (current == null || event.getLifecycle() != ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK) return;
        // All tick callbacks have now queued their transfers, including tracks
        // that scripts started or stopped this frame. Never alter the queue.
        if (!captured && !animated.isEmpty()) {
            captured = true;
            var queue = ((List<?>[])queues.get(GameEngine.GPU))[1];
            if (!queue.isEmpty()) for (var page : animated) page.capture(queue);
        }
        var state = GameEngine.SCRIPTS.getState(event.scriptIndex);
        if (state == null || !(state.innerStruct_00 instanceof SubmapObject210 actor)
                || actor.hidden_128 || actor.texture == null) return;
        var parts = actor.model_00.modelParts_00;
        if (parts == null || parts.length == 0 || parts[0].tmd_08 == null) return;
        var first = parts[0].tmd_08;
        var page = shared.get(first);
        if (page == null) return;
        var r = page.r;
        // An actor swap may invalidate a mesh still used by another slot.
        if (mesh.get(first) == null) {
            TmdObjLoader.fromModel("Field prop " + actor.sobjIndex_12e, actor.model_00, r.width, r.height);
        }
        if (page.regions.isEmpty() || !Art.sameAspect(actor.texture.width, actor.texture.height, r.width, r.height)) return;
        for (var area : page.regions.values()) update(page, area, actor.texture);
    }
}

