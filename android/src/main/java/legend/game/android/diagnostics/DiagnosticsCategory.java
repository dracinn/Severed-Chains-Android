package legend.game.android.diagnostics;

import java.util.Locale;

/** Subsystem buckets for structured diagnostic events. */
public enum DiagnosticsCategory {
  ENGINE,
  GRAPHICS,
  AUDIO,
  INPUT,
  STORAGE,
  MODS,
  RUNTIME,
  JNI,
  PERFORMANCE,
  ANDROID,
  LIFECYCLE,
  NETWORK;

  /** Best-effort mapping from a log4j logger name to a subsystem. */
  public static DiagnosticsCategory forLogger(final String loggerName) {
    final String n = loggerName == null ? "" : loggerName.toLowerCase(Locale.US);

    if(n.contains("gles") || n.contains("opengl") || n.contains("shader") || n.contains("render")
      || n.contains("gpu") || n.contains("gl_jni") || n.contains("vulkan") || n.contains("angle")) {
      return GRAPHICS;
    }
    if(n.contains("audio") || n.contains("sound") || n.contains("opus") || n.contains("sequ")) {
      return AUDIO;
    }
    if(n.contains("input") || n.contains("touch") || n.contains("gamepad")) {
      return INPUT;
    }
    if(n.contains("memcard") || n.contains("save") || n.contains("iso") || n.contains("unpack")
      || n.contains("storage") || n.contains("migration")) {
      return STORAGE;
    }
    if(n.contains("mod")) {
      return MODS;
    }
    if(n.contains("perf")) {
      return PERFORMANCE;
    }
    if(n.contains("jni") || n.contains("native")) {
      return JNI;
    }
    if(n.contains("net") || n.contains("http") || n.contains("relay")) {
      return NETWORK;
    }
    if(n.contains("android") || n.contains("lifecycle") || n.contains("activity")
      || n.contains("launcher") || n.contains("window") || n.contains("platform")) {
      return ANDROID;
    }
    if(n.startsWith("jdk") || n.contains("joml") || n.contains("runtime")) {
      return RUNTIME;
    }
    return ENGINE;
  }
}
