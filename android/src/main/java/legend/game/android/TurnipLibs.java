package legend.game.android;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages the Mesa Turnip driver pool (Android Vulkan HAL modules named
 * vulkan.*.so) in the app-private files dir so the libscvk shim can dlopen
 * them via libadrenotools. Drivers come from two sources:
 *  - bundled APK assets under assets/turnip/ (extracted here; assets are
 *    used so the vulkan.* names can't shadow real libraries during soname
 *    resolution)
 *  - user-dropped builds under Documents/Severed Chains/drivers/ — shared
 *    storage is mounted noexec, so they're copied in rather than loaded
 *    in place. This is how drivers for other Adreno SoCs arrive on-device.
 * The shim passes straight through to the stock libvulkan when no driver
 * is selected/present.
 */
public final class TurnipLibs {
  private static final String TAG = "TurnipLibs";

  private TurnipLibs() { }

  /** files/turnip — the dir the shim scans/dlopens from. */
  public static File dir() {
    return new File(AndroidEnv.context().getFilesDir(), "turnip");
  }

  /** vulkan.*.so names currently in the private driver dir (unsorted —
   *  directory order). */
  public static List<String> drivers() {
    final List<String> names = new ArrayList<>();
    final File dir = dir();
    final String[] entries = dir.isDirectory() ? dir.list() : null;
    if(entries != null) {
      for(final String name : entries) {
        if(name.startsWith("vulkan.") && name.endsWith(".so")) {
          names.add(name);
        }
      }
    }
    return names;
  }

  /** True when the driver name ships in the APK's assets/turnip —
   *  drives the launcher's Bundled/Imported badge. */
  public static boolean isBundled(final String name) {
    try {
      final String[] assets = AndroidEnv.context().getAssets().list("turnip");
      if(assets != null) {
        for(final String asset : assets) {
          if(asset.equals(name)) {
            return true;
          }
        }
      }
    } catch(final IOException ignored) { }
    return false;
  }

  /** files/turnip once drivers are synced; null if nothing is available. */
  public static File sync() {
    final Context context = AndroidEnv.context();
    final File dir = dir();

    final List<String> names = new ArrayList<>();
    try {
      final String[] assets = context.getAssets().list("turnip");
      if(assets != null) {
        for(final String name : assets) {
          if(name.startsWith("vulkan.") && name.endsWith(".so")) {
            names.add(name);
          }
        }
      }
    } catch(final IOException e) {
      // assets/turnip absent — user-dropped drivers may still exist
    }

    // Version stamp: re-extract when the bundled driver changes (the APK
    // version covers Turnip bump updates shipped in new releases) or a
    // bundled name went missing from the dir.
    final File stamp = new File(dir, ".version");
    if(!names.isEmpty() && !(stamp.isFile() && stamp.length() > 0 && allPresent(dir, names))) {
      if(!dir.isDirectory() && !dir.mkdirs()) {
        return null;
      }
      for(final String name : names) {
        final File out = new File(dir, name);
        try(final InputStream in = context.getAssets().open("turnip/" + name);
            final FileOutputStream fos = new FileOutputStream(out)) {
          in.transferTo(fos);
          //noinspection ResultOfMethodCallIgnored
          out.setExecutable(true, true);
        } catch(final IOException e) {
          Log.w(TAG, "failed to extract " + name, e);
          //noinspection ResultOfMethodCallIgnored
          out.delete();
          return null;
        }
      }
      try(final FileOutputStream fos = new FileOutputStream(stamp)) {
        fos.write('1');
      } catch(final IOException e) {
        Log.w(TAG, "failed to stamp driver dir", e);
      }
      Log.i(TAG, "extracted " + names.size() + " bundled turnip driver(s)");
    }

    importUserDrivers(dir);
    pruneStaleDrivers(dir, names);
    return dir.isDirectory() ? dir : null;
  }

  /** Removes private-dir drivers that are neither bundled assets nor
   *  backed by a file in the public drivers dir — retires drivers dropped
   *  from the APK and user files deleted from Documents. */
  private static void pruneStaleDrivers(final File dir, final List<String> bundledNames) {
    for(final String name : drivers()) {
      if(bundledNames.contains(name)) {
        continue;
      }
      boolean backed = false;
      for(final File dropIn : AndroidEnv.driversDirs()) {
        if(new File(dropIn, name).isFile()) {
          backed = true;
          break;
        }
      }
      if(backed) {
        continue;
      }
      //noinspection ResultOfMethodCallIgnored
      new File(dir, name).delete();
      Log.i(TAG, "removed stale driver " + name);
    }
  }

  /** Resolve a pref value ("auto"/"system"/filename) to an actual driver
   *  filename in the private dir, or "system" when nothing should load.
   *  Auto picks the name matching the SoC's Adreno generation (e.g.
   *  ad07xx for an Adreno 7xx part), else the first driver present. */
  public static String resolve(final String pref) {
    if(pref == null || "auto".equals(pref)) {
      return autoPick();
    }
    if("system".equals(pref)) {
      return "system";
    }
    return new File(dir(), pref).isFile() ? pref : autoPick();
  }

  private static String autoPick() {
    final List<String> names = drivers();
    if(names.isEmpty()) {
      return "system";
    }
    final String gen = adrenoGeneration();
    if(gen != null) {
      for(final String name : names) {
        if(name.contains(gen)) {
          return name;
        }
      }
    }
    return names.get(0);
  }

  /** Display name for the device's GPU ("Adreno-610" etc.) or null. */
  public static String gpuName() {
    try {
      final String model = new String(java.nio.file.Files.readAllBytes(
        new File("/sys/class/kgsl/kgsl-3d0/gpu_model").toPath())).trim();
      // "Adreno-610"/"Adreno610v2"/"Adreno (TM) 740" → "Adreno 610v2" etc.
      return model.isEmpty() ? null
        : model.replaceAll("(?i)adreno\\s*[-_]?\\s*", "Adreno ").replace("(TM)", " ");
    } catch(final IOException ignored) {
      return null;
    }
  }

  /** "ad06xx"/"ad07xx"/"ad08xx" style token for this SoC's Adreno part,
   *  from sysfs kgsl gpu_model (e.g. "Adreno-610" -> "ad06xx"), or null. */
  private static String adrenoGeneration() {
    try {
      final String model = new String(java.nio.file.Files.readAllBytes(
        new File("/sys/class/kgsl/kgsl-3d0/gpu_model").toPath())).trim();
      // Adreno-610 / Adreno (TM) 740 / Adreno_830 etc.
      final java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{3})").matcher(model);
      if(m.find()) {
        return "ad0" + m.group(1).charAt(0) + "xx";
      }
    } catch(final IOException ignored) { }
    return null;
  }

  private static boolean allPresent(final File dir, final List<String> names) {
    for(final String name : names) {
      if(!new File(dir, name).isFile()) {
        return false;
      }
    }
    return true;
  }

  /** Copies vulkan.*.so from the user-facing drivers dirs (Documents
   *  and/or SD card, whichever is accessible) into the private dir —
   *  shared storage is noexec so dlopen needs an app-private copy. */
  private static void importUserDrivers(final File dir) {
    for(final File pub : AndroidEnv.driversDirs()) {
      // Always create the drop-in dir so users can find where drivers go
      //noinspection ResultOfMethodCallIgnored
      pub.mkdirs();
      importUserDriversFrom(dir, pub);
    }
  }

  private static void importUserDriversFrom(final File dir, final File pub) {
    final File[] files = pub.listFiles();
    if(files == null) {
      return;
    }
    for(final File f : files) {
      final String name = f.getName();
      if(!f.isFile() || !name.startsWith("vulkan.") || !name.endsWith(".so")) {
        continue;
      }
      final File out = new File(dir, name);
      if(out.isFile() && out.length() == f.length()) {
        continue; // already imported (size match — cheap staleness check)
      }
      if(!dir.isDirectory() && !dir.mkdirs()) {
        return;
      }
      try(final InputStream in = new java.io.FileInputStream(f);
          final FileOutputStream fos = new FileOutputStream(out)) {
        in.transferTo(fos);
        //noinspection ResultOfMethodCallIgnored
        out.setExecutable(true, true);
        Log.i(TAG, "imported user driver " + name);
      } catch(final IOException e) {
        Log.w(TAG, "failed to import " + name, e);
        //noinspection ResultOfMethodCallIgnored
        out.delete();
      }
    }
  }
}
