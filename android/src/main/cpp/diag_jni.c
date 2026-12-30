// Best-effort native crash tombstone for the diagnostics subsystem.
//
// A fatal signal (SIGSEGV/SIGABRT/SIGBUS/SIGILL/SIGFPE/SIGTRAP) writes a
// small marker file with the signal and fault address using only
// async-signal-safe calls, then re-raises through the previous handler so
// the platform still produces its own tombstone. No allocation, no Java —
// a crash inside the handler must never mask the original fault.
// On next boot Java consumes the marker into a normal crash-<ts>.log.
#include <jni.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <stdint.h>

static char g_marker_path[1024];
static struct sigaction g_prev[NSIG];

static const char* sig_name(const int sig) {
  switch(sig) {
    case SIGSEGV: return "SIGSEGV";
    case SIGABRT: return "SIGABRT";
    case SIGBUS:  return "SIGBUS";
    case SIGILL:  return "SIGILL";
    case SIGFPE:  return "SIGFPE";
    case SIGTRAP: return "SIGTRAP";
    default:      return "signal";
  }
}

static void crash_handler(const int sig, siginfo_t* const info, void* const ucontext) {
  (void)ucontext;

  if(g_marker_path[0] != '\0') {
    char buf[256];
    // snprintf is not guaranteed async-signal-safe; hand-roll the line.
    int n = 0;
    const char* name = sig_name(sig);
    memcpy(buf + n, "native crash: ", 14); n += 14;
    const size_t nl = strlen(name);
    memcpy(buf + n, name, nl); n += nl;
    memcpy(buf + n, " (", 2); n += 2;
    buf[n++] = (char)('0' + sig / 10 % 10);
    buf[n++] = (char)('0' + sig % 10);
    memcpy(buf + n, ")\nfault address: 0x", 20); n += 20;
    const uintptr_t addr = (uintptr_t)(info != NULL ? info->si_addr : NULL);
    for(int shift = (int)(sizeof(uintptr_t) * 8) - 4; shift >= 0; shift -= 4) {
      const int digit = (int)(addr >> shift & 0xf);
      buf[n++] = (char)(digit < 10 ? '0' + digit : 'a' + digit - 10);
    }
    buf[n++] = '\n';
    memcpy(buf + n, "pid: ", 5); n += 5;
    pid_t pid = getpid();
    char digits[12];
    int dn = 0;
    while(pid > 0 && dn < (int)sizeof(digits)) {
      digits[dn++] = (char)('0' + pid % 10);
      pid /= 10;
    }
    while(dn > 0) {
      buf[n++] = digits[--dn];
    }
    buf[n++] = '\n';

    const int fd = open(g_marker_path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if(fd >= 0) {
      ssize_t unused = write(fd, buf, (size_t)n);
      (void)unused;
      close(fd);
    }
  }

  // Chain to whatever handled the signal before us (usually the default
  // debuggerd action — the platform tombstone still gets written).
  if(sig >= 0 && sig < NSIG && (g_prev[sig].sa_flags & SA_SIGINFO) != 0 && g_prev[sig].sa_sigaction != NULL) {
    g_prev[sig].sa_sigaction(sig, info, ucontext);
  } else if(sig >= 0 && sig < NSIG && g_prev[sig].sa_handler != NULL
      && g_prev[sig].sa_handler != SIG_DFL && g_prev[sig].sa_handler != SIG_IGN) {
    g_prev[sig].sa_handler(sig);
  } else {
    signal(sig, SIG_DFL);
    raise(sig);
  }
  _exit(128 + sig); // unreachable for fatal signals, safety net otherwise
}

JNIEXPORT void JNICALL Java_legend_game_android_diagnostics_capture_NativeDiagnostics_nativeInstall(
    JNIEnv* env, const jclass cls, const jstring markerPath) {
  (void)cls;

  const char* path = (*env)->GetStringUTFChars(env, markerPath, NULL);
  if(path == NULL) {
    return;
  }
  strncpy(g_marker_path, path, sizeof(g_marker_path) - 1);
  g_marker_path[sizeof(g_marker_path) - 1] = '\0';
  (*env)->ReleaseStringUTFChars(env, markerPath, path);

  static const int signals[] = {SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE, SIGTRAP};
  struct sigaction sa;
  memset(&sa, 0, sizeof(sa));
  sa.sa_sigaction = crash_handler;
  sa.sa_flags = SA_SIGINFO | SA_RESETHAND | SA_ONSTACK;
  sigemptyset(&sa.sa_mask);
  for(size_t i = 0; i < sizeof(signals) / sizeof(signals[0]); i++) {
    sigaction(signals[i], &sa, &g_prev[signals[i]]);
  }
}
