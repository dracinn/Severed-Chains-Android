package com.scprobe;

import android.app.Activity;
import android.os.Bundle;
import android.text.method.ScrollingMovementMethod;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

public class ProbeActivity extends Activity {
  private static native String probe(String hookLibDir, String driverDir, String driverName);
  private static native String probeWsi(String hookLibDir, String driverDir, String driverName, android.view.Surface surface);

  @Override
  protected void onCreate(final Bundle state) {
    super.onCreate(state);
    final TextView text = new TextView(this);
    text.setTypeface(android.graphics.Typeface.MONOSPACE);
    text.setTextIsSelectable(true);
    text.setMovementMethod(new ScrollingMovementMethod());
    text.setPadding(24, 24, 24, 24);
    final ScrollView scroll = new ScrollView(this);
    scroll.addView(text);
    setContentView(scroll);
    text.setText("Probing…");

    new Thread(() -> {
      String out;
      try {
        final File dir = new File(getFilesDir(), "driver");
        dir.mkdirs();
        final File so = new File(dir, "vulkan.ad07xx.so");
        try(InputStream in = getAssets().open("vulkan.ad07xx.so");
            OutputStream fos = new FileOutputStream(so)) {
          final byte[] buf = new byte[1 << 16];
          for(int n; (n = in.read(buf)) != -1;)
            fos.write(buf, 0, n);
        }
        so.setExecutable(true);
        System.loadLibrary("probe");
        final String driverDir = dir.getAbsolutePath() + "/";
        if("wsi".equals(getIntent().getStringExtra("mode"))) {
          final android.graphics.SurfaceTexture st = new android.graphics.SurfaceTexture(0);
          st.setDefaultBufferSize(64, 64);
          final android.view.Surface surf = new android.view.Surface(st);
          out = probeWsi(getApplicationInfo().nativeLibraryDir, driverDir, "vulkan.ad07xx.so", surf);
        } else {
          out = probe(getApplicationInfo().nativeLibraryDir, driverDir, "vulkan.ad07xx.so");
        }
      } catch(final Throwable t) {
        out = "probe failed:\n" + android.util.Log.getStackTraceString(t);
      }
      final String result = out;
      runOnUiThread(() -> text.setText(result));
    }).start();
  }
}
