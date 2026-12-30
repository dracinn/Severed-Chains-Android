package legend.game.android.diagnostics.storage;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * File/MediaStore dual-mode storage for everything under
 * Documents/Severed Chains/logs/. Resolved once at boot from
 * {@code AndroidEnv.logsDir()}: a plain-file dir (public Documents with the
 * all-files grant, SD, or private filesDir/logs) or null → MediaStore on
 * API 29+. Subdirectories ("sessions/", "crashes/", "reports/") map to
 * RELATIVE_PATH segments under MediaStore and real dirs for plain files.
 *
 * {@link legend.game.android.GameLog} delegates its file mechanics here so
 * crash logs, verbose logs and diagnostics share one code path.
 */
public final class DiagnosticsStorage {
  private static final String TAG = "SC-DiagStorage";
  public static final String LOG_DIR = "Severed Chains/logs";
  private static final String BASE_REL_PATH = Environment.DIRECTORY_DOCUMENTS + "/" + LOG_DIR + "/";

  private static Context appContext;
  /** Resolved plain-file logs root, or null → MediaStore into Documents. */
  private static File fileDir;
  private static boolean useMediaStore;
  private static boolean ready;

  private DiagnosticsStorage() { }

  /** Call once from GameLog.init. Returns false if storage isn't writable. */
  public static boolean init(final Context context) {
    appContext = context.getApplicationContext();
    fileDir = legend.game.android.AndroidEnv.logsDir();
    useMediaStore = fileDir == null && Build.VERSION.SDK_INT >= 29;
    ready = writable();
    if(ready && fileDir != null) {
      //noinspection ResultOfMethodCallIgnored
      fileDir.mkdirs();
    }
    return ready;
  }

  public static boolean writable() {
    if(useMediaStore) {
      return true;
    }
    // Plain-file dir: private dirs are always writable; public dirs need
    // the legacy WRITE permission below API 29 (a write failure still
    // surfaces as IOException at create rather than being predicted here).
    return fileDir != null && (Build.VERSION.SDK_INT >= 29 || !legend.game.android.GameLog.needsPermission(appContext));
  }

  /** Whether init resolved a usable location. */
  public static boolean ready() {
    return ready;
  }

  /** Human-readable root for the diagnostics UI, e.g. "Documents/Severed Chains/logs". */
  public static String describeRoot() {
    if(useMediaStore) {
      return "Documents/" + LOG_DIR;
    }
    return fileDir != null ? fileDir.getAbsolutePath() : "(unavailable)";
  }

  /**
   * Opens an OutputStream for a new file under the logs root. {@code relName}
   * may contain one subdirectory segment ("sessions/x.log"). Caller closes it.
   */
  public static OutputStream create(final String relName) throws IOException {
    final int slash = relName.indexOf('/');
    final String subdir = slash >= 0 ? relName.substring(0, slash) : null;
    final String name = slash >= 0 ? relName.substring(slash + 1) : relName;

    if(useMediaStore) {
      final ContentValues values = new ContentValues();
      values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
      // No MIME_TYPE: "text/plain" makes MediaStore rewrite the display name
      // to *.log.txt; leaving it unset keeps extensions intact.
      values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath(subdir));
      final Uri uri = appContext.getContentResolver()
        .insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
      if(uri == null) {
        throw new IOException("MediaStore insert returned null");
      }
      final OutputStream out = appContext.getContentResolver().openOutputStream(uri);
      if(out == null) {
        throw new IOException("openOutputStream returned null for " + uri);
      }
      return out;
    }

    if(fileDir == null) {
      throw new IOException("Log storage unavailable");
    }
    final File dir = subdir != null ? new File(fileDir, subdir) : fileDir;
    if(!dir.isDirectory() && !dir.mkdirs()) {
      throw new IOException("Failed to create " + dir);
    }
    return new FileOutputStream(new File(dir, name));
  }

  /** A stored log file: {@code uri} is set under MediaStore, {@code file} for plain dirs. */
  public static final class Entry {
    public final String name;
    /** Subdir under the logs root ("" for top-level files). */
    public final String subdir;
    public final Uri uri;
    public final File file;
    public final long lastModified;
    public final long size;

    private Entry(final String name, final String subdir, final Uri uri, final File file,
                  final long lastModified, final long size) {
      this.name = name;
      this.subdir = subdir;
      this.uri = uri;
      this.file = file;
      this.lastModified = lastModified;
      this.size = size;
    }

    /** "sessions/x.log", or just "x.log" at the root. */
    public String relName() {
      return this.subdir.isEmpty() ? this.name : this.subdir + "/" + this.name;
    }
  }

  /**
   * All files in {@code subdir} ("" → the logs root, non-recursive),
   * oldest first.
   */
  public static List<Entry> list(final String subdir) {
    final List<Entry> out = new ArrayList<>();
    if(!ready || appContext == null) {
      return out;
    }

    if(useMediaStore) {
      final ContentResolver res = appContext.getContentResolver();
      final Uri files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
      try(final Cursor c = res.query(files,
        new String[] {
          MediaStore.MediaColumns._ID,
          MediaStore.MediaColumns.DISPLAY_NAME,
          MediaStore.MediaColumns.DATE_MODIFIED,
          MediaStore.MediaColumns.SIZE,
        },
        MediaStore.MediaColumns.RELATIVE_PATH + "=?",
        new String[] {relPath(subdir)}, MediaStore.MediaColumns.DATE_MODIFIED)) {
        if(c == null) {
          return out;
        }
        while(c.moveToNext()) {
          out.add(new Entry(c.getString(1), subdir,
            Uri.withAppendedPath(files, String.valueOf(c.getLong(0))), null,
            c.getLong(2) * 1000L, c.getLong(3)));
        }
      } catch(final RuntimeException e) {
        Log.e(TAG, "Failed to list logs", e);
      }
    } else {
      final File dir = subdir.isEmpty() ? fileDir : new File(fileDir, subdir);
      final File[] files = dir != null ? dir.listFiles(File::isFile) : null;
      if(files == null) {
        return out;
      }
      Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
      for(final File f : files) {
        out.add(new Entry(f.getName(), subdir, null, f, f.lastModified(), f.length()));
      }
    }
    return out;
  }

  public static InputStream open(final Entry entry) throws IOException {
    final InputStream in = entry.uri != null
      ? appContext.getContentResolver().openInputStream(entry.uri)
      : new FileInputStream(entry.file);
    if(in == null) {
      throw new IOException("openInputStream returned null for " + entry.relName());
    }
    return in;
  }

  /** Reads the whole entry as UTF-8 text. */
  public static String readText(final Entry entry) throws IOException {
    try(final InputStream in = open(entry)) {
      final java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
      in.transferTo(buf);
      return buf.toString(java.nio.charset.StandardCharsets.UTF_8.name());
    }
  }

  public static void delete(final Entry entry) {
    try {
      if(entry.uri != null) {
        appContext.getContentResolver().delete(entry.uri, null, null);
      } else {
        //noinspection ResultOfMethodCallIgnored
        entry.file.delete();
      }
    } catch(final RuntimeException e) {
      Log.w(TAG, "Failed to delete " + entry.relName(), e);
    }
  }

  /** Renames in place (same subdir). Returns the new name on success, else null. */
  public static String rename(final Entry entry, final String newName) {
    try {
      if(entry.uri != null) {
        final ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, newName);
        appContext.getContentResolver().update(entry.uri, values, null, null);
      } else {
        if(!entry.file.renameTo(new File(entry.file.getParentFile(), newName))) {
          return null;
        }
      }
      return newName;
    } catch(final RuntimeException e) {
      Log.w(TAG, "Failed to rename " + entry.relName(), e);
      return null;
    }
  }

  private static String relPath(final String subdir) {
    return subdir == null || subdir.isEmpty() ? BASE_REL_PATH : BASE_REL_PATH + subdir + "/";
  }
}
