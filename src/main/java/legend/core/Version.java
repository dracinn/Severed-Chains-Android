package legend.core;

import legend.game.release.ReleaseRuntime;

import java.time.ZonedDateTime;
import java.util.Locale;

public final class Version {
  private Version() { }

  public static final String MAJOR = "3";
  public static final String MINOR = "0";
  public static final String REVISION = "0";
  public static final String BUILD = "SNAPSHOT";
  public static final String HASH = "COMMIT";
  public static final String CHANNEL = "CHANNEL";
  public static final String VERSION = MAJOR + '.' + MINOR + '.' + REVISION;
  public static final String FULL_VERSION = VERSION + '-' + BUILD + '-' + CHANNEL;
  public static final ZonedDateTime TIMESTAMP = null;

  public static String runtimeName() {
    return ReleaseRuntime.enabled() ? ReleaseRuntime.LABEL : "Severed Chains";
  }

  public static boolean upstreamUpdatesAllowed() {
    return !ReleaseRuntime.enabled();
  }

  public static String runtimeCommit() {
    final String packaged = Version.class.getPackage().getImplementationVersion();
    return ReleaseRuntime.enabled() && packaged != null ? packaged : HASH;
  }

  public static boolean isMac() {
    final String os = System.getProperty("os.name").toLowerCase(Locale.US);
    return os.contains("mac os x") || os.contains("darwin") || os.contains("osx");
  }

  public static boolean isRelease() {
    //noinspection ConstantValue,MismatchedStringCase
    return "release".equals(CHANNEL);
  }
}
