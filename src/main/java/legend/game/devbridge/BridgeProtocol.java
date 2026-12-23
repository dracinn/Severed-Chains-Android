package legend.game.devbridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.IntSupplier;

/**
 * Development bridge wire protocol, version 1 (Phase 11A, read-only). One UTF-8 JSON object per line ({@code \n}). The server never accepts a command that changes the game: the only request types are
 * {@code hello}, {@code snapshot}, {@code ping} and {@code bye}. Requests are bounded by {@link #MAX_REQUEST_BYTES}.
 *
 * <p>Uncertain values are written as {@code {"status": "ok|unknown|unavailable|unsupported", "value": ..., "reason": "..."}} so a reader can tell "the game does not know" from "this build cannot provide it" from
 * "not supported for this domain"; a value is never invented.
 */
public final class BridgeProtocol {
  /** Version 2 (Phase 11B) adds the controller role, the temporary correction preview and pose capture; observers keep the 11A behaviour. */
  public static final int VERSION = 2;
  public static final int MAX_REQUEST_BYTES = 8192;
  /** Largest request line a controller may send (a real full-body correction file is a few hundred KiB at most); observers stay at {@link #MAX_REQUEST_BYTES}. */
  public static final int MAX_PREVIEW_BYTES = 1048576;
  public static final int MAX_RESPONSE_BYTES = 262144;
  public static final String SERVER_NAME = "severed-chains-dev-bridge";
  public static final String CAP_SNAPSHOT = "snapshot";
  public static final String CAP_PING = "ping";
  public static final String CAP_BATTLE = "domain.battle";
  public static final String CAP_PREVIEW = "preview.battle";
  public static final String CAP_CAPTURE = "capture.pose";
  public static final String CAP_PAUSE = "control.pause";

  /** Error codes (stable, machine readable). */
  public static final String ERR_BAD_REQUEST = "bad_request";
  public static final String ERR_BAD_AUTH = "bad_auth";
  public static final String ERR_PROTOCOL = "protocol_mismatch";
  public static final String ERR_TOO_LARGE = "too_large";
  public static final String ERR_RATE = "rate_limited";
  public static final String ERR_UNSUPPORTED = "unsupported";
  public static final String ERR_BUSY = "busy";
  public static final String ERR_NOT_READY = "handshake_required";
  /** Phase 11B codes. A rejected request never changes the last valid preview. */
  public static final String ERR_NOT_CONTROLLER = "not_controller";
  public static final String ERR_CONTROLLER_BUSY = "controller_busy";
  public static final String ERR_UNKNOWN_INSTANCE = "unknown_instance";
  public static final String ERR_SESSION = "session_mismatch";
  public static final String ERR_CHARACTER = "character_mismatch";
  public static final String ERR_RIG = "rig_mismatch";
  public static final String ERR_NATIVE = "native_model_mismatch";
  public static final String ERR_CLIP = "clip_mismatch";
  public static final String ERR_STALE = "stale_revision";
  public static final String ERR_INVALID = "invalid_correction";
  public static final String ERR_CAPTURE = "capture_unavailable";
  public static final String ERR_LEASE = "lease_expired";

  /** Field status words. */
  public static final String OK = "ok";
  public static final String UNKNOWN = "unknown";
  public static final String UNAVAILABLE = "unavailable";
  public static final String UNSUPPORTED = "unsupported";

  private BridgeProtocol() { }

  public static JsonObject field(final String status, final JsonElement value, final String reason) {
    final JsonObject o = new JsonObject();
    o.addProperty("status", status);
    if(value != null) {
      o.add("value", value);
    }
    if(reason != null && !reason.isEmpty()) {
      o.addProperty("reason", reason);
    }
    return o;
  }

  public static JsonObject ok(final Number v) {
    return field(OK, new com.google.gson.JsonPrimitive(v), null);
  }

  public static JsonObject ok(final String v) {
    return field(OK, new com.google.gson.JsonPrimitive(v), null);
  }

  public static JsonObject ok(final boolean v) {
    return field(OK, new com.google.gson.JsonPrimitive(v), null);
  }

  public static JsonObject missing(final String status, final String reason) {
    return field(status, null, reason);
  }

  public static JsonObject error(final String code, final String message, final Integer id) {
    final JsonObject o = new JsonObject();
    o.addProperty("type", "error");
    o.addProperty("code", code);
    o.addProperty("message", message);
    if(id != null) {
      o.addProperty("id", id);
    }
    return o;
  }

  /** Result of reading one request line. */
  public record Line(String text, boolean tooLarge, boolean eof) { }

  /**
   * Reads one line, never holding more than {@link #MAX_REQUEST_BYTES} bytes. An oversized line is consumed up to its newline (or EOF) and reported as {@code tooLarge} so the caller can answer and close.
   */
  public static Line readLine(final InputStream in) throws IOException {
    return readLine(in, MAX_REQUEST_BYTES);
  }

  /** As {@link #readLine(InputStream)} with a per-connection limit (never more than {@code max} bytes are held; the buffer grows with the line, so a small request costs a small buffer). */
  public static Line readLine(final InputStream in, final int max) throws IOException {
    return readLine(in, () -> max);
  }

  /** Samples the line limit after the first byte arrives, including a claim made while waiting for that byte. */
  static Line readLine(final InputStream in, final IntSupplier limit) throws IOException {
    int b = in.read();
    final int max = limit.getAsInt();
    byte[] buf = new byte[512];
    int n = 0;
    boolean tooLarge = false;
    while(true) {
      if(b < 0) {
        return n == 0 && !tooLarge ? new Line("", false, true) : new Line(new String(buf, 0, Math.min(n, max), StandardCharsets.UTF_8), tooLarge, true);
      }
      if(b == '\n') {
        return new Line(new String(buf, 0, Math.min(n, max), StandardCharsets.UTF_8), tooLarge, false);
      }
      if(n < max) {
        if(n == buf.length) {
          buf = java.util.Arrays.copyOf(buf, Math.min(max, buf.length * 2));
        }
        buf[n] = (byte)b;
      } else {
        tooLarge = true;
      }
      n++;
      if(n > max * 4L) {
        return new Line("", true, false);   // stop reading a runaway line; the caller closes the connection
      }
      b = in.read();
    }
  }

  /** Parses a request object, or returns null (not JSON, not an object, or no string "type"). */
  public static JsonObject parseRequest(final String line) {
    try {
      final JsonElement e = JsonParser.parseString(line);
      if(!e.isJsonObject() || !e.getAsJsonObject().has("type") || !e.getAsJsonObject().get("type").isJsonPrimitive() || !e.getAsJsonObject().get("type").getAsJsonPrimitive().isString()) {
        return null;
      }
      return e.getAsJsonObject();
    } catch(final RuntimeException ex) {
      return null;
    }
  }

  public static String encode(final JsonObject o) {
    return o.toString() + "\n";
  }

  public static JsonArray stringArray(final String... values) {
    final JsonArray a = new JsonArray();
    for(final String v : values) {
      a.add(v);
    }
    return a;
  }
}
