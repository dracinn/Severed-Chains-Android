package seraphim.fletz;
import seraphim.pixel.Art;

import legend.core.GameEngine;
import legend.core.renderer.Texture;
import legend.game.modding.events.submap.SubmapEnvironmentTextureEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

@Mod(id = "fletz_canal_bridge", version = "^3.0.0")
public final class FletzCanalBridge {
    private static final Logger LOG = LogManager.getLogger(FletzCanalBridge.class);
    private static final int LAYER_COUNT = 20;

    public FletzCanalBridge() {
        GameEngine.EVENTS.register(this);
    }

    @EventListener
    public void environment(SubmapEnvironmentTextureEvent event) {
        if (event.submapCut != 202) return;
        if (event.foregrounds.length != LAYER_COUNT || event.background != null) {
            LOG.warn("Leaving the existing environment in place for Fletz 202 (layout or texture conflict)");
            return;
        }
        for (Texture layer : event.foregrounds) {
            if (layer != null) {
                LOG.warn("A different mod already supplies Fletz foregrounds. Leaving them in place.");
                return;
            }
        }

        // Commit the complete stack together. RetailSubmap owns and disposes it on unload.
        Texture[] stack = new Texture[LAYER_COUNT + 1];
        try {
            stack[0] = read("background");
            for (int i = 0; i < LAYER_COUNT; ++i) {
                stack[i+1] = read("fg" + (i < 10 ? "0" : "") + i);
            }
        } catch (IOException | RuntimeException e) {
            for (Texture t : stack) if (t != null) t.delete();
            LOG.error("Could not load Fletz canal bridge, falling back to retail textures", e);
            return;
        }
        android.util.Log.i("Dragoon4K","Loaded cut "+event.submapCut+" at "+stack[0].width+"x"+stack[0].height);
        event.background = stack[0];
        System.arraycopy(stack, 1, event.foregrounds, 0, LAYER_COUNT);
        LOG.info("Fletz 202 Canal Bridge v01 loaded 2880x3840 background and 20 foregrounds (disk {})", event.disk);
    }

    private static Texture read(String name) throws IOException {
        String path = "/seraphim/fletz/cut202/" + name + ".png";
        try (InputStream stream = Art.open(FletzCanalBridge.class,"FletzCanalBridge",path)) {
            if (stream == null) throw new IOException("Missing " + path);
            byte[] compressed = stream.readAllBytes();
            ByteBuffer bytes = java.nio.ByteBuffer.allocate(compressed.length);
            try {
                bytes.put(compressed).flip();
                // The standard submap shader discards exactly 0,0,0,0. Keep nearest sampling.
                Texture texture = Art.png("Fletz Canal Bridge " + name, bytes);
                if (texture.width != 2880 || texture.height != 3840) {
                    texture.delete();
                    throw new IOException("Unexpected dimensions for " + name);
                }
                return texture;
            } finally {
                
            }
        }
    }
}


