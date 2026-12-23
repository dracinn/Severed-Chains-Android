package seraphim.later;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.core.renderer.Texture;
import legend.game.modding.events.submap.SubmapEnvironmentTextureEvent;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.ZipFile;

@Mod(id="later_scenery", version="^3.0.0")
public final class LaterScenery {
    private record Area(String folder, int width, int height, int count) {}
    private final Map<Integer, Area> areas = new HashMap<>();
    private static final Path root = Art.ROOT.resolve("Discs2-4-4K");

    public LaterScenery() {
        try (var index = new Scanner(Art.open(LaterScenery.class,"Discs2-4Scenery","/later_scenery/index.txt"))) {
            while (index.hasNextInt()) {
                int disk = index.nextInt();
                int cut = index.nextInt();
                areas.put(disk * 1024 + cut, new Area(index.next(), index.nextInt(), index.nextInt(), index.nextInt()));
            }
        }
        GameEngine.EVENTS.register(this);
    }

    @EventListener
    public void environment(SubmapEnvironmentTextureEvent event) {
        // RetailSubmap reports the active DRGN bank, including when a cut is revisited.
        if (event.disk < 2 || event.disk > 4 || event.submapCut < 0 || event.submapCut >= 1024) return;
        Area area = areas.get(event.disk * 1024 + event.submapCut);
        if (area == null || event.background != null || Arrays.stream(event.foregrounds).anyMatch(Objects::nonNull)) return;
        if (event.foregrounds.length != area.count) {
            System.err.printf("LATER_FALLBACK disc=%d cut=%d unexpected foreground count %d%n", event.disk, event.submapCut, event.foregrounds.length);
            return;
        }

        // Commit only after loading every slot so failed replacements leave the retail scene intact.
        var stack = new Texture[1 + area.count];
        try (var zip = new ZipFile(root.resolve(area.folder + ".zip").toFile())) {
            for (int i = 0; i < stack.length; i++) {
                String file = i == 0 ? "bg.png" : String.format(Locale.ROOT, "fg%02d.png", i - 1);
                var entry = zip.getEntry(file);
                if (entry == null) throw new IOException("Missing " + file);
                try (var input = zip.getInputStream(entry)) {
                    byte[] png = input.readAllBytes();
                    var bytes = java.nio.ByteBuffer.allocate(png.length);
                    try {
                        stack[i] = Art.png("later/" + area.folder + "/" + file, bytes.put(png).flip());
                    } finally {
                        
                    }
                }
                if (stack[i].width != area.width || stack[i].height != area.height) {
                    throw new IOException("Unexpected canvas for " + file);
                }
            }
        } catch (IOException | RuntimeException failure) {
            for (var texture : stack) if (texture != null) texture.delete();
            System.err.printf("LATER_FALLBACK disc=%d cut=%d %s%n", event.disk, event.submapCut, failure);
            return;
        }
        android.util.Log.i("Dragoon4K","Loaded cut "+event.submapCut+" at "+stack[0].width+"x"+stack[0].height);
        event.background = stack[0];
        System.arraycopy(stack, 1, event.foregrounds, 0, area.count);
        System.out.printf("LATER_HD disc=%d cut=%d source=%s %dx%d foregrounds=%d%n",
                          event.disk, event.submapCut, area.folder, area.width, area.height, area.count);
    }
}
