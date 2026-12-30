package legend.game.android.diagnostics;

/**
 * Feature-level access policy. PLAYER is always on; DEVELOPER unlocks the
 * live viewer, full stack traces and renderer/performance diagnostics.
 * This is UI gating, not a security boundary — the log files themselves
 * stay user-accessible in Documents/Severed Chains/logs/.
 */
public enum DiagnosticsAccess {
  PLAYER,
  DEVELOPER
}
