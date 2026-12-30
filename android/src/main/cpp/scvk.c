// libscvk — a libvulkan facade for ANGLE's Vulkan backend.
//
// libGLESv2_angle.so ships with its "libvulkan.so"/"libvulkan.so.1" dlopen
// strings patched to "libscvk.so" (see bundleAngleLibs in build.gradle).
// When a custom driver (Mesa Turnip — an Android Vulkan HAL module) has
// been extracted under files/turnip/, every entry point forwards into a
// libadrenotools-poisoned private copy of the system loader: the real
// loader stays in the chain so VK_KHR_android_surface/swapchain still
// work. With no driver present this forwards to the stock libvulkan, so
// a patched ANGLE behaves exactly like an unpatched one.
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <dirent.h>
#include <android/log.h>
#include <vulkan/vulkan.h>
#include <adrenotools/driver.h>

#define TAG "SCVK"

static void *g_handle;      /* backend libvulkan (poisoned or stock) */
static int g_mode = -1;     /* -1 = unresolved, 0 = failed, 1 = stock, 2 = turnip */

static void pkg_name(char *out, size_t len) {
  out[0] = 0;
  FILE *f = fopen("/proc/self/cmdline", "rb");
  if(f) {
    const size_t n = fread(out, 1, len - 1, f);
    fclose(f);
    out[n] = 0;
  }
  char *colon = strchr(out, ':');   /* app:process */
  if(colon) *colon = 0;
}

/* First vulkan.*.so in dir, or NULL. */
static int find_driver(const char *dir, char *name, size_t len) {
  DIR *d = opendir(dir);
  if(!d)
    return 0;
  struct dirent *e;
  while((e = readdir(d)) != NULL) {
    if(strncmp(e->d_name, "vulkan.", 7) == 0 && strstr(e->d_name, ".so")) {
      snprintf(name, len, "%s", e->d_name);
      closedir(d);
      return 1;
    }
  }
  closedir(d);
  return 0;
}

static void *resolve(void) {
  if(g_mode >= 0)
    return g_handle;
  g_mode = 0;

  /* Hook libs must be real files: nativeLibraryDir = dir of this lib. */
  Dl_info info;
  char hookDir[512] = {0};
  if(dladdr((void *)&resolve, &info) && info.dli_fname) {
    snprintf(hookDir, sizeof hookDir, "%s", info.dli_fname);
    char *slash = strrchr(hookDir, '/');
    if(slash) *slash = 0;
  }

  /* Driver location: explicit env override, else files/turnip.
   * SC_TURNIP_NAME="system" forces the stock passthrough even when driver
   * files exist. */
  const char *envDir = getenv("SC_TURNIP_DIR");
  const char *envName = getenv("SC_TURNIP_NAME");
  char driverDir[512] = {0}, driverName[128] = {0};
  int found = 0;
  if(envName && (!strcmp(envName, "system") || !strcmp(envName, "none"))) {
    /* explicit stock pick */
  } else if(envDir && envName) {
    snprintf(driverDir, sizeof driverDir, "%s", envDir);
    snprintf(driverName, sizeof driverName, "%s", envName);
    found = 1;
  } else {
    char pkg[128];
    pkg_name(pkg, sizeof pkg);
    const char *fmt[] = {"/data/data/%s/files/turnip", "/data/user/0/%s/files/turnip"};
    for(size_t i = 0; i < 2 && !found; i++) {
      char cand[512];
      snprintf(cand, sizeof cand, fmt[i], pkg);
      if(find_driver(cand, driverName, sizeof driverName)) {
        snprintf(driverDir, sizeof driverDir, "%s/", cand);
        found = 1;
      }
    }
  }

  if(found) {
    __android_log_print(ANDROID_LOG_INFO, TAG,
      "turnip attempt: hookDir=%s driver=%s%s", hookDir, driverDir, driverName);
    g_handle = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM,
                                          NULL, hookDir, driverDir, driverName,
                                          NULL, NULL);
    if(g_handle) {
      g_mode = 2;
      __android_log_print(ANDROID_LOG_INFO, TAG, "turnip driver active");
      return g_handle;
    }
    __android_log_print(ANDROID_LOG_WARN, TAG, "adrenotools_open_libvulkan failed");
  }

  g_handle = dlopen("libvulkan.so", RTLD_NOW);
  g_mode = g_handle ? 1 : 0;
  __android_log_print(ANDROID_LOG_INFO, TAG, "stock libvulkan -> %p", g_handle);
  return g_handle;
}

static void *sym(const char *name) {
  void *h = resolve();
  return h ? dlsym(h, name) : NULL;
}

/* Some Turnip builds advertise a Vulkan 1.0 device (KIMCHI caps apiVersion
 * for legacy-loader compat) while supporting 1.x internally — ANGLE rejects
 * any device below its 1.1 minimum. Bump the reported version to the
 * loader's advertised instance version (>= 1.1); everything ANGLE uses
 * beyond that is extension-gated anyway. */
static uint32_t g_bump_version = VK_API_VERSION_1_1;
static int g_bumped = 0;

static void bump_api_version(VkPhysicalDeviceProperties *props) {
  if(props && props->apiVersion < g_bump_version) {
    if(!g_bumped) {
      g_bumped = 1;
      __android_log_print(ANDROID_LOG_INFO, TAG, "device apiVersion %u.%u.%u -> %u.%u.%u",
        VK_VERSION_MAJOR(props->apiVersion), VK_VERSION_MINOR(props->apiVersion),
        VK_VERSION_PATCH(props->apiVersion),
        VK_VERSION_MAJOR(g_bump_version), VK_VERSION_MINOR(g_bump_version),
        VK_VERSION_PATCH(g_bump_version));
    }
    props->apiVersion = g_bump_version;
  }
}

static void VKAPI_CALL
wrap_GetPhysicalDeviceProperties(VkPhysicalDevice dev, VkPhysicalDeviceProperties *props) {
  PFN_vkGetPhysicalDeviceProperties fn =
    (PFN_vkGetPhysicalDeviceProperties)sym("vkGetPhysicalDeviceProperties");
  if(fn) {
    fn(dev, props);
    bump_api_version(props);
  }
}

static void VKAPI_CALL
wrap_GetPhysicalDeviceProperties2(VkPhysicalDevice dev, VkPhysicalDeviceProperties2 *props) {
  PFN_vkGetPhysicalDeviceProperties2 fn =
    (PFN_vkGetPhysicalDeviceProperties2)sym("vkGetPhysicalDeviceProperties2");
  if(fn) {
    fn(dev, props);
    bump_api_version(&props->properties);
  }
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetDeviceProcAddr(VkDevice dev, const char *name);

static PFN_vkVoidFunction wrap(const char *name, PFN_vkVoidFunction fn) {
  if(!fn)
    return NULL;
  if(g_mode == 2) {   /* only worth interposing on the custom driver */
    /* The loader returns its own vkGetDeviceProcAddr here — substitute ours
     * so device-level resolution still passes through wrap(). */
    if(strcmp(name, "vkGetDeviceProcAddr") == 0)
      return (PFN_vkVoidFunction)vkGetDeviceProcAddr;
    if(strcmp(name, "vkGetPhysicalDeviceProperties") == 0)
      return (PFN_vkVoidFunction)wrap_GetPhysicalDeviceProperties;
    if(strcmp(name, "vkGetPhysicalDeviceProperties2") == 0 ||
       strcmp(name, "vkGetPhysicalDeviceProperties2KHR") == 0)
      return (PFN_vkVoidFunction)wrap_GetPhysicalDeviceProperties2;
  }
  return fn;
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetInstanceProcAddr(VkInstance inst, const char *name) {
  PFN_vkGetInstanceProcAddr fn = (PFN_vkGetInstanceProcAddr)sym("vkGetInstanceProcAddr");
  PFN_vkVoidFunction r = fn ? fn(inst, name) : NULL;
  return wrap(name, r);
}

VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL
vkGetDeviceProcAddr(VkDevice dev, const char *name) {
  PFN_vkGetDeviceProcAddr fn = (PFN_vkGetDeviceProcAddr)sym("vkGetDeviceProcAddr");
  PFN_vkVoidFunction r = fn ? fn(dev, name) : NULL;
  return wrap(name, r);
}

VKAPI_ATTR VkResult VKAPI_CALL
vkCreateInstance(const VkInstanceCreateInfo *ci, const VkAllocationCallbacks *ac, VkInstance *out) {
  PFN_vkCreateInstance fn = (PFN_vkCreateInstance)sym("vkCreateInstance");
  return fn ? fn(ci, ac, out) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceVersion(uint32_t *ver) {
  PFN_vkEnumerateInstanceVersion fn = (PFN_vkEnumerateInstanceVersion)sym("vkEnumerateInstanceVersion");
  return fn ? fn(ver) : VK_ERROR_EXTENSION_NOT_PRESENT;
}

VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceExtensionProperties(const char *layer, uint32_t *count, VkExtensionProperties *props) {
  PFN_vkEnumerateInstanceExtensionProperties fn =
    (PFN_vkEnumerateInstanceExtensionProperties)sym("vkEnumerateInstanceExtensionProperties");
  return fn ? fn(layer, count, props) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateInstanceLayerProperties(uint32_t *count, VkLayerProperties *props) {
  PFN_vkEnumerateInstanceLayerProperties fn =
    (PFN_vkEnumerateInstanceLayerProperties)sym("vkEnumerateInstanceLayerProperties");
  return fn ? fn(count, props) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR void VKAPI_CALL
vkDestroyInstance(VkInstance inst, const VkAllocationCallbacks *ac) {
  PFN_vkDestroyInstance fn = (PFN_vkDestroyInstance)sym("vkDestroyInstance");
  if(fn) fn(inst, ac);
}

/* A few physical-device functions ANGLE may resolve by name directly. */
VKAPI_ATTR VkResult VKAPI_CALL
vkEnumeratePhysicalDevices(VkInstance inst, uint32_t *count, VkPhysicalDevice *devs) {
  PFN_vkEnumeratePhysicalDevices fn = (PFN_vkEnumeratePhysicalDevices)sym("vkEnumeratePhysicalDevices");
  return fn ? fn(inst, count, devs) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceProperties(VkPhysicalDevice dev, VkPhysicalDeviceProperties *props) {
  wrap_GetPhysicalDeviceProperties(dev, props);
}

VKAPI_ATTR void VKAPI_CALL
vkGetPhysicalDeviceFeatures(VkPhysicalDevice dev, VkPhysicalDeviceFeatures *feat) {
  PFN_vkGetPhysicalDeviceFeatures fn = (PFN_vkGetPhysicalDeviceFeatures)sym("vkGetPhysicalDeviceFeatures");
  if(fn) fn(dev, feat);
}

VKAPI_ATTR VkResult VKAPI_CALL
vkEnumerateDeviceExtensionProperties(VkPhysicalDevice dev, const char *layer, uint32_t *count, VkExtensionProperties *props) {
  PFN_vkEnumerateDeviceExtensionProperties fn =
    (PFN_vkEnumerateDeviceExtensionProperties)sym("vkEnumerateDeviceExtensionProperties");
  return fn ? fn(dev, layer, count, props) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR VkResult VKAPI_CALL
vkCreateDevice(VkPhysicalDevice pdev, const VkDeviceCreateInfo *ci, const VkAllocationCallbacks *ac, VkDevice *out) {
  PFN_vkCreateDevice fn = (PFN_vkCreateDevice)sym("vkCreateDevice");
  return fn ? fn(pdev, ci, ac, out) : VK_ERROR_INITIALIZATION_FAILED;
}

VKAPI_ATTR void VKAPI_CALL
vkDestroyDevice(VkDevice dev, const VkAllocationCallbacks *ac) {
  PFN_vkDestroyDevice fn = (PFN_vkDestroyDevice)sym("vkDestroyDevice");
  if(fn) fn(dev, ac);
}

VKAPI_ATTR void VKAPI_CALL
vkGetDeviceQueue(VkDevice dev, uint32_t family, uint32_t idx, VkQueue *queue) {
  PFN_vkGetDeviceQueue fn = (PFN_vkGetDeviceQueue)sym("vkGetDeviceQueue");
  if(fn) fn(dev, family, idx, queue);
}
