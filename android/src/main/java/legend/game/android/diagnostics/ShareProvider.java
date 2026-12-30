package legend.game.android.diagnostics;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import legend.game.android.diagnostics.storage.DiagnosticsStorage;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Minimal file-share provider (no androidx in this project). Serves staged
 * copies under cacheDir/share/ so share targets always see a content:// URI
 * whose last segment is the real filename — MediaStore URIs leak the numeric
 * row id to receivers that don't resolve DISPLAY_NAME (e.g. Quick Share).
 */
public class ShareProvider extends ContentProvider {
  public static final String AUTHORITY_SUFFIX = ".diagshare";

  public static String authority(final Context context) {
    return context.getPackageName() + AUTHORITY_SUFFIX;
  }

  public static File shareDir(final Context context) {
    return new File(context.getCacheDir(), "share");
  }

  /**
   * Copies a storage entry into the share dir and returns its provider URI.
   * Stale staged files (>1h) are pruned each call. Runs the copy on the
   * caller's thread.
   */
  public static Uri stagedUri(final Context context, final DiagnosticsStorage.Entry entry) throws IOException {
    final File dir = shareDir(context);
    if(!dir.isDirectory() && !dir.mkdirs()) {
      throw new IOException("can't create share dir");
    }
    final long cutoff = System.currentTimeMillis() - 3_600_000;
    final File[] stale = dir.listFiles();
    if(stale != null) {
      for(final File f : stale) {
        if(f.lastModified() < cutoff) {
          f.delete();
        }
      }
    }

    final File staged = new File(dir, entry.name.replace('/', '_'));
    try(final InputStream in = DiagnosticsStorage.open(entry);
        final OutputStream out = new FileOutputStream(staged)) {
      in.transferTo(out);
    }
    return new Uri.Builder()
      .scheme("content")
      .authority(authority(context))
      .appendPath(staged.getName())
      .build();
  }

  private File resolve(final Uri uri) throws FileNotFoundException {
    final File dir = shareDir(this.getContext());
    final File file = new File(dir, uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment());
    try {
      if(!file.getCanonicalPath().startsWith(dir.getCanonicalPath() + File.separator) || !file.isFile()) {
        throw new FileNotFoundException(uri.toString());
      }
    } catch(final IOException e) {
      throw new FileNotFoundException(uri.toString());
    }
    return file;
  }

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public String getType(final Uri uri) {
    final String name = uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment();
    if(name.endsWith(".zip")) {
      return "application/zip";
    }
    if(name.endsWith(".json")) {
      return "application/json";
    }
    return "text/plain";
  }

  @Override
  public Cursor query(final Uri uri, final String[] projection, final String selection,
                      final String[] selectionArgs, final String sortOrder) {
    final MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
    try {
      final File file = this.resolve(uri);
      cursor.addRow(new Object[] {file.getName(), file.length()});
    } catch(final FileNotFoundException ignored) { }
    return cursor;
  }

  @Override
  public ParcelFileDescriptor openFile(final Uri uri, final String mode) throws FileNotFoundException {
    if(mode != null && !mode.startsWith("r")) {
      throw new FileNotFoundException("read-only");
    }
    return ParcelFileDescriptor.open(this.resolve(uri), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override
  public Uri insert(final Uri uri, final ContentValues values) {
    return null;
  }

  @Override
  public int delete(final Uri uri, final String selection, final String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(final Uri uri, final ContentValues values, final String selection, final String[] selectionArgs) {
    return 0;
  }
}
