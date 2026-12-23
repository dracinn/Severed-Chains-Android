package seraphim.title;
import seraphim.pixel.Art;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import legend.core.GameEngine;
import legend.core.renderer.Texture;
import legend.game.EngineStates;
import legend.game.modding.events.RenderEvent;
import legend.game.title.Ttle;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

@Mod(id = "title_background_4k", version = "^3.0.0")
public final class TitleBackground {
    private static final Logger LOG = LogManager.getLogger(TitleBackground.class);
    private Field stage;
    private Field slot;
    private boolean attempted;

    public TitleBackground() {
        // This engine build has no public title texture event.
        try {
            stage = Ttle.class.getDeclaredField("loadingStage");
            slot = Ttle.class.getDeclaredField("backgroundTex");
            if (stage.getType() != int.class || slot.getType() != Texture.class
                    || !Art.accessible(stage) || !Art.accessible(slot)) {
                LOG.warn("Unsupported title fields. Leaving the game background unchanged.");
                return;
            }
        } catch (ReflectiveOperationException | SecurityException e) {
            LOG.warn("Title fields unavailable. Leaving the game background unchanged.", e);
            return;
        }
        GameEngine.EVENTS.register(this);
    }

    @EventListener
    public void onRender(RenderEvent event) {
        if (!(EngineStates.currentEngineState_8004dd04 instanceof Ttle title)) return;
        try {
            // Stage 2 follows loadTextures() and precedes the first draw.
            if (stage.getInt(title) != 2) {
                attempted = false;
                return;
            }
            if (attempted) return;
            attempted = true;

            Texture original = (Texture) slot.get(title);
            if (original == null || !"Background".equals(original.name)
                    || original.width != 384 || original.height != 424) {
                LOG.warn("Unexpected title background or another replacement. Skipping.");
                return;
            }
            Texture restored = readTexture();
            try {
                if (restored.width != 3840 || restored.height != 4240) {
                    throw new IOException("Incorrect title texture dimensions");
                }
                slot.set(title, restored);
            } catch (IOException | IllegalAccessException | RuntimeException e) {
                restored.delete();
                throw e;
            }
            // The engine now owns the new texture and deletes it in Ttle.deallocate().
            original.delete();
            android.util.Log.i("Dragoon4K","Loaded title 3840x4240");
            LOG.info("Title Background 4K v01 installed 3840x4240 before the first scroll frame.");
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            LOG.warn("Could not replace the title background. Keeping the existing art.", e);
        }
    }

    private static Texture readTexture() throws IOException {
        try (InputStream in = Art.open(TitleBackground.class,"TitleBackground-4K","title.png")) {
            if (in == null) throw new IOException("Missing title.png");
            byte[] png = in.readAllBytes();
            ByteBuffer bytes = java.nio.ByteBuffer.allocate(png.length);
            try {
                bytes.put(png).flip();
                return Texture.create("Title Background 4K", builder -> {
                    builder.minFilter(true);
                    builder.magFilter(true);
                    builder.wrapS(false);
                    builder.wrapT(false);
                    Art.pixels(builder,bytes);
                });
            } finally {
                
            }
        }
    }
}
