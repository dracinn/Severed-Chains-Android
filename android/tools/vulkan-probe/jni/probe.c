// Vulkan driver probe: loads a custom Adreno driver (Turnip) via
// libadrenotools' poisoned-libvulkan namespace trick and dumps device
// properties, features and extensions alongside the stock driver.
#include <jni.h>
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <stdarg.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#define VK_USE_PLATFORM_ANDROID_KHR 1
#include <vulkan/vulkan.h>
#include <adrenotools/driver.h>

#define TAG "SCProbe"

/* VK_EXT_swapchain_maintenance1 — NDK header predates it. */
#define VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SWAPCHAIN_MAINTENANCE_1_FEATURES_EXT_SC 1000275000
typedef struct VkPhysicalDeviceSwapchainMaintenance1FeaturesEXT_SC {
  VkStructureType sType;
  void *pNext;
  VkBool32 swapchainMaintenance1;
} VkPhysicalDeviceSwapchainMaintenance1FeaturesEXT_SC;

static char g_buf[512 * 1024];
static size_t g_off;

static void pl(const char *fmt, ...) {
  va_list ap;
  va_start(ap, fmt);
  char line[1024];
  const int n = vsnprintf(line, sizeof line, fmt, ap);
  va_end(ap);
  if(n <= 0)
    return;
  __android_log_write(ANDROID_LOG_INFO, TAG, line);
  const size_t left = sizeof g_buf - g_off;
  if((size_t)n < left) {
    memcpy(g_buf + g_off, line, (size_t)n);
    g_off += (size_t)n;
    g_buf[g_off++] = '\n';
  }
}

// Extensions ANGLE's Vulkan backend reaches for (subset that matters).
static const char *const WANTED_EXTS[] = {
  "VK_KHR_swapchain",
  "VK_EXT_transform_feedback",
  "VK_ANDROID_external_memory_android_hardware_buffer",
  "VK_EXT_queue_family_foreign",
  "VK_KHR_external_memory_fd",
  "VK_KHR_external_semaphore_fd",
  "VK_KHR_external_fence_fd",
  "VK_EXT_external_memory_dma_buf",
  "VK_EXT_custom_border_color",
  "VK_KHR_synchronization2",
  "VK_KHR_dynamic_rendering",
  "VK_KHR_format_feature_flags2",
  "VK_EXT_image_robustness",
  "VK_EXT_robustness2",
  "VK_KHR_driver_properties",
  "VK_EXT_provoking_vertex",
  "VK_EXT_depth_clip_control",
  "VK_EXT_graphics_pipeline_library",
  "VK_KHR_maintenance5",
  "VK_EXT_swapchain_maintenance1",
};

static void dump_vulkan(void *h, const char *name) {
  pl("======== %s ========", name);
  if(h == NULL) {
    pl("(handle is NULL)");
    return;
  }

  PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(h, "vkGetInstanceProcAddr");
  PFN_vkCreateInstance createInstance = (PFN_vkCreateInstance)dlsym(h, "vkCreateInstance");
  PFN_vkEnumerateInstanceVersion eiv = (PFN_vkEnumerateInstanceVersion)dlsym(h, "vkEnumerateInstanceVersion");
  PFN_vkEnumerateInstanceExtensionProperties eiep =
    (PFN_vkEnumerateInstanceExtensionProperties)dlsym(h, "vkEnumerateInstanceExtensionProperties");
  if(!gipa || !createInstance || !eiep) {
    pl("missing core entry points (gipa=%p ci=%p eiep=%p)", gipa, createInstance, eiep);
    return;
  }

  uint32_t loaderVer = 0;
  if(eiv && eiv(&loaderVer) == VK_SUCCESS)
    pl("instance version: %u.%u.%u", VK_VERSION_MAJOR(loaderVer), VK_VERSION_MINOR(loaderVer), VK_VERSION_PATCH(loaderVer));

  uint32_t iec = 0;
  eiep(NULL, &iec, NULL);
  VkExtensionProperties *iex = calloc(iec, sizeof *iex);
  eiep(NULL, &iec, iex);
  pl("instance extensions (%u):", iec);
  for(uint32_t i = 0; i < iec; i++)
    pl("  %s", iex[i].extensionName);
  free(iex);

  VkApplicationInfo app = {
    .sType = VK_STRUCTURE_TYPE_APPLICATION_INFO,
    .pApplicationName = "scprobe",
    .applicationVersion = 1,
    .pEngineName = "scprobe",
    .engineVersion = 1,
    .apiVersion = VK_API_VERSION_1_1,
  };
  VkInstanceCreateInfo ci = {
    .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
    .pApplicationInfo = &app,
  };
  VkInstance inst = VK_NULL_HANDLE;
  VkResult r = createInstance(&ci, NULL, &inst);
  if(r != VK_SUCCESS) {
    pl("vkCreateInstance failed: %d", r);
    return;
  }
  pl("vkCreateInstance: OK");

  PFN_vkEnumeratePhysicalDevices epd = (PFN_vkEnumeratePhysicalDevices)gipa(inst, "vkEnumeratePhysicalDevices");
  PFN_vkGetPhysicalDeviceProperties gprops = (PFN_vkGetPhysicalDeviceProperties)gipa(inst, "vkGetPhysicalDeviceProperties");
  PFN_vkGetPhysicalDeviceFeatures gfeat = (PFN_vkGetPhysicalDeviceFeatures)gipa(inst, "vkGetPhysicalDeviceFeatures");
  PFN_vkEnumerateDeviceExtensionProperties edep =
    (PFN_vkEnumerateDeviceExtensionProperties)gipa(inst, "vkEnumerateDeviceExtensionProperties");
  PFN_vkDestroyInstance di = (PFN_vkDestroyInstance)gipa(inst, "vkDestroyInstance");

  uint32_t pdc = 0;
  epd(inst, &pdc, NULL);
  pl("physical devices: %u", pdc);
  VkPhysicalDevice *pds = calloc(pdc ? pdc : 1, sizeof *pds);
  epd(inst, &pdc, pds);

  for(uint32_t i = 0; i < pdc; i++) {
    VkPhysicalDeviceProperties p = {0};
    gprops(pds[i], &p);
    pl("--- device %u ---", i);
    pl("  name: %s", p.deviceName);
    pl("  type: %d  api: %u.%u.%u  driver: 0x%x  vendor: 0x%x  device: 0x%x",
       (int)p.deviceType,
       VK_VERSION_MAJOR(p.apiVersion), VK_VERSION_MINOR(p.apiVersion), VK_VERSION_PATCH(p.apiVersion),
       p.driverVersion, p.vendorID, p.deviceID);
    pl("  limits.maxGeometryShaderInvocations: %u", p.limits.maxGeometryShaderInvocations);

    VkPhysicalDeviceFeatures f = {0};
    gfeat(pds[i], &f);

    PFN_vkGetPhysicalDeviceFeatures2 gfeat2 =
      (PFN_vkGetPhysicalDeviceFeatures2)gipa(inst, "vkGetPhysicalDeviceFeatures2");
    if(gfeat2) {
      VkPhysicalDeviceSwapchainMaintenance1FeaturesEXT_SC sm1 = {
        .sType = (VkStructureType)VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SWAPCHAIN_MAINTENANCE_1_FEATURES_EXT_SC};
      VkPhysicalDeviceFeatures2 f2 = {.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,
                                      .pNext = &sm1};
      gfeat2(pds[i], &f2);
      pl("  features2: swapchainMaintenance1=%d", sm1.swapchainMaintenance1);
    }
    pl("  features: geometryShader=%d tessellationShader=%d samplerAnisotropy=%d",
       f.geometryShader, f.tessellationShader, f.samplerAnisotropy);
    pl("            wideLines=%d largePoints=%d multiDrawIndirect=%d fullDrawIndexUint32=%d",
       f.wideLines, f.largePoints, f.multiDrawIndirect, f.fullDrawIndexUint32);
    pl("            textureCompressionBC=%d occlusionQueryPrecise=%d shaderInt16=%d shaderInt64=%d",
       f.textureCompressionBC, f.occlusionQueryPrecise, f.shaderInt16, f.shaderInt64);

    uint32_t dec = 0;
    edep(pds[i], NULL, &dec, NULL);
    VkExtensionProperties *dex = calloc(dec, sizeof *dex);
    edep(pds[i], NULL, &dec, dex);
    pl("  device extensions (%u):", dec);
    for(uint32_t j = 0; j < dec; j++)
      pl("    %s", dex[j].extensionName);
    pl("  wanted extensions:");
    for(size_t w = 0; w < sizeof WANTED_EXTS / sizeof *WANTED_EXTS; w++) {
      int found = 0;
      for(uint32_t j = 0; j < dec; j++)
        if(!strcmp(dex[j].extensionName, WANTED_EXTS[w])) { found = 1; break; }
      pl("    [%s] %s", found ? "x" : " ", WANTED_EXTS[w]);
    }
    free(dex);
  }
  /* Functional check: ANGLE crashes inside vkBindImageMemory2 on Turnip/
   * a610 — replay the minimal sequence (image + memory + bind2). */
  if(pdc > 0) {
    PFN_vkCreateDevice cd = (PFN_vkCreateDevice)gipa(inst, "vkCreateDevice");
    PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)gipa(inst, "vkGetDeviceProcAddr");
    PFN_vkGetPhysicalDeviceMemoryProperties gmp =
      (PFN_vkGetPhysicalDeviceMemoryProperties)gipa(inst, "vkGetPhysicalDeviceMemoryProperties");

    const float prio = 1.0f;
    VkDeviceQueueCreateInfo qi = {
      .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
      .queueFamilyIndex = 0,
      .queueCount = 1,
      .pQueuePriorities = &prio,
    };
    const char *devExts[] = {"VK_KHR_bind_memory2"};
    VkDeviceCreateInfo dci = {
      .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
      .queueCreateInfoCount = 1,
      .pQueueCreateInfos = &qi,
      .enabledExtensionCount = 1,
      .ppEnabledExtensionNames = devExts,
    };
    VkDevice dev = VK_NULL_HANDLE;
    r = cd(pds[0], &dci, NULL, &dev);
    pl("vkCreateDevice: %d", r);

    if(r == VK_SUCCESS) {
      PFN_vkCreateImage ci2 = (PFN_vkCreateImage)gdpa(dev, "vkCreateImage");
      PFN_vkGetImageMemoryRequirements2 gimr = (PFN_vkGetImageMemoryRequirements2)gdpa(dev, "vkGetImageMemoryRequirements2");
      PFN_vkGetImageMemoryRequirements2 gimrK = (PFN_vkGetImageMemoryRequirements2)gdpa(dev, "vkGetImageMemoryRequirements2KHR");
      PFN_vkAllocateMemory am = (PFN_vkAllocateMemory)gdpa(dev, "vkAllocateMemory");
      PFN_vkBindImageMemory2 bim2 = (PFN_vkBindImageMemory2)gdpa(dev, "vkBindImageMemory2");
      PFN_vkBindImageMemory2 bim2K = (PFN_vkBindImageMemory2)gdpa(dev, "vkBindImageMemory2KHR");
      PFN_vkBindImageMemory bim1 = (PFN_vkBindImageMemory)gdpa(dev, "vkBindImageMemory");
      pl("fns: createImage=%p gimr2=%p gimr2KHR=%p allocMem=%p bim2=%p bim2KHR=%p bim1=%p",
         ci2, gimr, gimrK, am, bim2, bim2K, bim1);
      if(!gimr) gimr = gimrK;
      if(!bim2) bim2 = bim2K;
      if(!ci2 || !gimr || !am || !bim2) {
        pl("missing fns — cannot test bind path");
        goto done;
      }

      VkImageCreateInfo ici = {
        .sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,
        .imageType = VK_IMAGE_TYPE_2D,
        .format = VK_FORMAT_R8G8B8A8_UNORM,
        .extent = {64, 64, 1},
        .mipLevels = 1,
        .arrayLayers = 1,
        .samples = VK_SAMPLE_COUNT_1_BIT,
        .tiling = VK_IMAGE_TILING_OPTIMAL,
        .usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
      };
      VkImage img = VK_NULL_HANDLE;
      r = ci2(dev, &ici, NULL, &img);
      pl("vkCreateImage: %d (img=%p)", r, (void *)img);

      if(r == VK_SUCCESS) {
        VkImageMemoryRequirementsInfo2 mri = {
          .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_REQUIREMENTS_INFO_2,
          .image = img,
        };
        VkMemoryRequirements2 mr = {.sType = VK_STRUCTURE_TYPE_MEMORY_REQUIREMENTS_2};
        gimr(dev, &mri, &mr);
        pl("memreqs: size=%llu align=%llu typeBits=0x%x",
           (unsigned long long)mr.memoryRequirements.size,
           (unsigned long long)mr.memoryRequirements.alignment,
           mr.memoryRequirements.memoryTypeBits);

        VkPhysicalDeviceMemoryProperties mp;
        gmp(pds[0], &mp);
        uint32_t type = UINT32_MAX;
        for(uint32_t t = 0; t < mp.memoryTypeCount; t++)
          if(mr.memoryRequirements.memoryTypeBits & (1u << t)) { type = t; break; }
        pl("using memoryType %u", type);

        VkMemoryAllocateInfo mai = {
          .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
          .allocationSize = mr.memoryRequirements.size,
          .memoryTypeIndex = type,
        };
        VkDeviceMemory mem = VK_NULL_HANDLE;
        r = am(dev, &mai, NULL, &mem);
        pl("vkAllocateMemory: %d (mem=%p)", r, (void *)mem);

        if(r == VK_SUCCESS) {
          /* Second image for the v1 path — keep `img` pristine so bind2 is
           * its FIRST bind, like ANGLE/VMA does. */
          VkImage img2 = VK_NULL_HANDLE;
          VkDeviceMemory mem2 = VK_NULL_HANDLE;
          ci2(dev, &ici, NULL, &img2);
          VkImageMemoryRequirementsInfo2 mri2 = {
            .sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_REQUIREMENTS_INFO_2,
            .image = img2,
          };
          VkMemoryRequirements2 mr2 = {.sType = VK_STRUCTURE_TYPE_MEMORY_REQUIREMENTS_2};
          gimr(dev, &mri2, &mr2);
          mai.allocationSize = mr2.memoryRequirements.size;
          am(dev, &mai, NULL, &mem2);
          pl("v1 path: vkBindImageMemory(img2,mem2) ...");
          r = bim1 ? bim1(dev, img2, mem2, 0) : VK_ERROR_INITIALIZATION_FAILED;
          pl("vkBindImageMemory: %d", r);

          VkBindImageMemoryInfo bim = {
            .sType = VK_STRUCTURE_TYPE_BIND_IMAGE_MEMORY_INFO,
            .image = img,
            .memory = mem,
            .memoryOffset = 0,
          };
          pl("calling vkBindImageMemory2 (first bind of img) ...");
          r = bim2(dev, 1, &bim);
          pl("vkBindImageMemory2: %d  <== survived", r);

          /* Buffer path — the actual crash site: 64KB UBO, type-0 alloc,
           * vkBindBufferMemory. Replays the ANGLE/VMA sequence. */
          {
            PFN_vkCreateBuffer cb = (PFN_vkCreateBuffer)gdpa(dev, "vkCreateBuffer");
            PFN_vkGetBufferMemoryRequirements gbmr =
              (PFN_vkGetBufferMemoryRequirements)gdpa(dev, "vkGetBufferMemoryRequirements");
            PFN_vkBindBufferMemory bbm = (PFN_vkBindBufferMemory)gdpa(dev, "vkBindBufferMemory");
            PFN_vkBindBufferMemory2 bbm2 = (PFN_vkBindBufferMemory2)gdpa(dev, "vkBindBufferMemory2");
            pl("buf fns: createBuffer=%p gbmr=%p bbm=%p bbm2=%p", cb, gbmr, bbm, bbm2);
            if(cb && gbmr && am && bbm) {
              VkBufferCreateInfo bci = {
                .sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO,
                .size = 65536,
                .usage = 0x10 /* VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT */,
                .sharingMode = VK_SHARING_MODE_EXCLUSIVE,
              };
              VkBuffer buf = VK_NULL_HANDLE;
              r = cb(dev, &bci, NULL, &buf);
              pl("vkCreateBuffer 64k ubo: %d (buf=%p)", r, (void *)buf);
              if(r == VK_SUCCESS) {
                VkMemoryRequirements bmr;
                gbmr(dev, buf, &bmr);
                pl("buf memreqs: size=%llu align=%llu typeBits=0x%x",
                   (unsigned long long)bmr.size, (unsigned long long)bmr.alignment,
                   bmr.memoryTypeBits);
                uint32_t btype = UINT32_MAX;
                for(uint32_t t = 0; t < mp.memoryTypeCount; t++)
                  if(bmr.memoryTypeBits & (1u << t)) { btype = t; break; }
                pl("buf using memoryType %u", btype);
                VkMemoryAllocateInfo bmai = {
                  .sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
                  .allocationSize = bmr.size,
                  .memoryTypeIndex = btype,
                };
                VkDeviceMemory bmem = VK_NULL_HANDLE;
                r = am(dev, &bmai, NULL, &bmem);
                pl("vkAllocateMemory buf: %d (mem=%p)", r, (void *)bmem);
                if(r == VK_SUCCESS) {
                  pl("calling vkBindBufferMemory 64k ubo ...");
                  r = bbm(dev, buf, bmem, 0);
                  pl("vkBindBufferMemory: %d  <== survived", r);
                  if(bbm2) {
                    VkBuffer buf2 = VK_NULL_HANDLE;
                    VkDeviceMemory bmem2 = VK_NULL_HANDLE;
                    cb(dev, &bci, NULL, &buf2);
                    am(dev, &bmai, NULL, &bmem2);
                    VkBindBufferMemoryInfo bbi = {
                      .sType = VK_STRUCTURE_TYPE_BIND_BUFFER_MEMORY_INFO,
                      .buffer = buf2,
                      .memory = bmem2,
                      .memoryOffset = 0,
                    };
                    pl("calling vkBindBufferMemory2 ...");
                    r = bbm2(dev, 1, &bbi);
                    pl("vkBindBufferMemory2: %d  <== survived", r);
                  }
                }
              }
            }
          }

          /* Depth-format variant — ANGLE's renderbuffer path (D16). */
          VkImageCreateInfo dci2 = ici;
          dci2.format = VK_FORMAT_D16_UNORM;
          dci2.usage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
          VkImage dimg = VK_NULL_HANDLE;
          r = ci2(dev, &dci2, NULL, &dimg);
          pl("vkCreateImage D16: %d", r);
          if(r == VK_SUCCESS) {
            mri.image = dimg;
            gimr(dev, &mri, &mr);
            mai.allocationSize = mr.memoryRequirements.size;
            type = UINT32_MAX;
            for(uint32_t t = 0; t < mp.memoryTypeCount; t++)
              if(mr.memoryRequirements.memoryTypeBits & (1u << t)) { type = t; break; }
            mai.memoryTypeIndex = type;
            VkDeviceMemory dmem = VK_NULL_HANDLE;
            r = am(dev, &mai, NULL, &dmem);
            pl("vkAllocateMemory D16: %d", r);
            if(r == VK_SUCCESS) {
              bim.image = dimg;
              bim.memory = dmem;
              pl("calling vkBindImageMemory2 on D16 image ...");
              r = bim2(dev, 1, &bim);
              pl("vkBindImageMemory2 D16: %d  <== survived", r);
            }
          }
        }
      }
    }
  }

done:
  free(pds);
  if(di)
    di(inst, NULL);
}

/* WSI crash reproduction: ANGLE-over-Turnip dies inside vkGetSwapchainImagesKHR
 * — the driver's WSI materializes deferred images via an internal
 * vkBindImageMemory2 with memory=NULL and the bound memory comes out NULL
 * (fallback gralloc in the hook namespace). Replay the exact sequence with a
 * real ANativeWindow (SurfaceTexture-backed Surface). */
static void probe_wsi(void *vk, ANativeWindow *win) {
  PFN_vkGetInstanceProcAddr gipa = (PFN_vkGetInstanceProcAddr)dlsym(vk, "vkGetInstanceProcAddr");
  PFN_vkCreateInstance createInstance = (PFN_vkCreateInstance)gipa(NULL, "vkCreateInstance");
  PFN_vkEnumeratePhysicalDevices epd = (PFN_vkEnumeratePhysicalDevices)dlsym(vk, "vkEnumeratePhysicalDevices");
  PFN_vkDestroyInstance di = (PFN_vkDestroyInstance)dlsym(vk, "vkDestroyInstance");

  const char *instExts[] = {"VK_KHR_surface", "VK_KHR_android_surface",
                            "VK_KHR_get_surface_capabilities2",
                            "VK_EXT_surface_maintenance1",
                            "VK_KHR_get_physical_device_properties2"};
  VkInstanceCreateInfo ci = {
    .sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO,
    .enabledExtensionCount = 5,
    .ppEnabledExtensionNames = instExts,
  };
  VkInstance inst = VK_NULL_HANDLE;
  VkResult r = createInstance(&ci, NULL, &inst);
  pl("wsi vkCreateInstance: %d", r);
  if(r != VK_SUCCESS)
    return;

  uint32_t pdc = 0;
  epd(inst, &pdc, NULL);
  VkPhysicalDevice pd = VK_NULL_HANDLE;
  epd(inst, &pdc, &pd);
  pl("wsi physdev: %u", pdc);

  PFN_vkCreateAndroidSurfaceKHR cas =
    (PFN_vkCreateAndroidSurfaceKHR)gipa(inst, "vkCreateAndroidSurfaceKHR");
  PFN_vkCreateDevice cd = (PFN_vkCreateDevice)gipa(inst, "vkCreateDevice");
  PFN_vkGetDeviceProcAddr gdpa = (PFN_vkGetDeviceProcAddr)gipa(inst, "vkGetDeviceProcAddr");

  VkAndroidSurfaceCreateInfoKHR asci = {
    .sType = VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR,
    .window = win,
  };
  VkSurfaceKHR surf = VK_NULL_HANDLE;
  r = cas ? cas(inst, &asci, NULL, &surf) : VK_ERROR_INITIALIZATION_FAILED;
  pl("vkCreateAndroidSurfaceKHR: %d (surf=%p)", r, (void *)surf);

  PFN_vkEnumerateDeviceExtensionProperties edep =
    (PFN_vkEnumerateDeviceExtensionProperties)dlsym(vk, "vkEnumerateDeviceExtensionProperties");
  uint32_t dec = 0;
  edep(pd, NULL, &dec, NULL);
  VkExtensionProperties *deps = malloc(dec * sizeof(VkExtensionProperties));
  edep(pd, NULL, &dec, deps);
  pl("device exts (%u):", dec);
  for(uint32_t i = 0; i < dec; i++)
    pl("  %s", deps[i].extensionName);
  free(deps);

  const float prio = 1.0f;
  VkDeviceQueueCreateInfo qi = {
    .sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
    .queueFamilyIndex = 0,
    .queueCount = 1,
    .pQueuePriorities = &prio,
  };
  const char *devExts[] = {"VK_KHR_swapchain"};
  VkDeviceCreateInfo dci = {
    .sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
    .queueCreateInfoCount = 1,
    .pQueueCreateInfos = &qi,
    .enabledExtensionCount = 1,
    .ppEnabledExtensionNames = devExts,
  };
  VkDevice dev = VK_NULL_HANDLE;
  r = cd(pd, &dci, NULL, &dev);
  pl("wsi vkCreateDevice: %d", r);
  if(r != VK_SUCCESS || surf == VK_NULL_HANDLE)
    goto done;

  PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR gsc =
    (PFN_vkGetPhysicalDeviceSurfaceCapabilitiesKHR)gipa(inst, "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
  PFN_vkGetPhysicalDeviceSurfaceFormatsKHR gsf =
    (PFN_vkGetPhysicalDeviceSurfaceFormatsKHR)gipa(inst, "vkGetPhysicalDeviceSurfaceFormatsKHR");
  PFN_vkGetPhysicalDeviceSurfacePresentModesKHR gspm =
    (PFN_vkGetPhysicalDeviceSurfacePresentModesKHR)gipa(inst, "vkGetPhysicalDeviceSurfacePresentModesKHR");
  VkSurfaceCapabilitiesKHR caps = {0};
  r = gsc(pd, surf, &caps);
  pl("surfCaps: %d extent=%ux%u min=%ux%u max=%ux%u minImg=%u maxImg=%u transform=0x%x curTransform=0x%x compAlpha=0x%x usage=0x%x",
     r, caps.currentExtent.width, caps.currentExtent.height,
     caps.minImageExtent.width, caps.minImageExtent.height,
     caps.maxImageExtent.width, caps.maxImageExtent.height,
     caps.minImageCount, caps.maxImageCount, caps.supportedTransforms,
     caps.currentTransform, caps.supportedCompositeAlpha, caps.supportedUsageFlags);
  uint32_t fc = 0;
  gsf(pd, surf, &fc, NULL);
  VkSurfaceFormatKHR fmts[16] = {0};
  if(fc > 16) fc = 16;
  gsf(pd, surf, &fc, fmts);
  for(uint32_t i = 0; i < fc; i++)
    pl("  format[%u] = %u colorspace %u", i, fmts[i].format, fmts[i].colorSpace);
  uint32_t pmc = 0;
  gspm(pd, surf, &pmc, NULL);
  VkPresentModeKHR pms[8] = {0};
  if(pmc > 8) pmc = 8;
  gspm(pd, surf, &pmc, pms);
  for(uint32_t i = 0; i < pmc; i++)
    pl("  presentMode[%u] = %u", i, pms[i]);

  for(int deferred = 0; deferred < 3; deferred++) {
    PFN_vkCreateSwapchainKHR csc = (PFN_vkCreateSwapchainKHR)gdpa(dev, "vkCreateSwapchainKHR");
    PFN_vkGetSwapchainImagesKHR gsi = (PFN_vkGetSwapchainImagesKHR)gdpa(dev, "vkGetSwapchainImagesKHR");
    PFN_vkDestroySwapchainKHR dsc = (PFN_vkDestroySwapchainKHR)gdpa(dev, "vkDestroySwapchainKHR");
    const uint32_t flags[] = {0u, 0x4u, 0x8u};
    pl("--- swapchain flags=0x%x ---", flags[deferred]);

    VkSwapchainCreateInfoKHR sci = {
      .sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
      .flags = flags[deferred],
      .surface = surf,
      .minImageCount = caps.minImageCount,
      .imageFormat = fmts[0].format,
      .imageColorSpace = fmts[0].colorSpace,
      .imageExtent = caps.currentExtent,
      .imageArrayLayers = 1,
      .imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                    VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
      .imageSharingMode = VK_SHARING_MODE_EXCLUSIVE,
      .preTransform = caps.currentTransform,
      .compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
      .presentMode = pms[0],
      .clipped = VK_TRUE,
    };
    VkSwapchainKHR sc = VK_NULL_HANDLE;
    r = csc(dev, &sci, NULL, &sc);
    pl("vkCreateSwapchainKHR: %d (sc=%p)", r, (void *)sc);
    if(r != VK_SUCCESS)
      continue;

    uint32_t n = 0;
    r = gsi(dev, sc, &n, NULL);
    pl("vkGetSwapchainImagesKHR count: %d n=%u", r, n);
    VkImage imgs[8] = {0};
    r = gsi(dev, sc, &n, imgs);
    pl("vkGetSwapchainImagesKHR fill: %d imgs[0]=%p  <== %s", r, (void *)imgs[0],
       r == VK_SUCCESS ? "survived" : "FAILED");

    PFN_vkGetDeviceQueue gdq = (PFN_vkGetDeviceQueue)gdpa(dev, "vkGetDeviceQueue");
    PFN_vkAcquireNextImageKHR ani = (PFN_vkAcquireNextImageKHR)gdpa(dev, "vkAcquireNextImageKHR");
    PFN_vkAcquireNextImage2KHR ani2 = (PFN_vkAcquireNextImage2KHR)gdpa(dev, "vkAcquireNextImage2KHR");
    PFN_vkQueuePresentKHR qp = (PFN_vkQueuePresentKHR)gdpa(dev, "vkQueuePresentKHR");
    pl("fns: gdq=%p ani=%p ani2=%p qp=%p",
       (void *)gdq, (void *)ani, (void *)ani2, (void *)qp);
    VkQueue q = VK_NULL_HANDLE;
    if(gdq)
      gdq(dev, 0, 0, &q);
    uint32_t idx = 0;
    if(ani) {
      r = ani(dev, sc, UINT64_MAX, VK_NULL_HANDLE, VK_NULL_HANDLE, &idx);
      pl("vkAcquireNextImageKHR: %d idx=%u", r, idx);
    } else {
      pl("ani NULL — skipping acquire");
    }
    if(qp && (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR)) {
      VkPresentInfoKHR pi = {
        .sType = VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
        .swapchainCount = 1,
        .pSwapchains = &sc,
        .pImageIndices = &idx,
      };
      r = qp(q, &pi);
      pl("vkQueuePresentKHR: %d", r);
    } else if(!qp) {
      pl("qp NULL — skipping present");
    }
    if(dsc)
      dsc(dev, sc, NULL);
  }

done:
  if(di)
    di(inst, NULL);
}

JNIEXPORT jstring JNICALL
Java_com_scprobe_ProbeActivity_probeWsi(JNIEnv *env, jclass cls, jstring jHookDir,
                                        jstring jDriverDir, jstring jDriverName, jobject jSurface) {
  (void)cls;
  g_off = 0;
  g_buf[0] = 0;

  const char *hookDir = (*env)->GetStringUTFChars(env, jHookDir, NULL);
  const char *driverDir = (*env)->GetStringUTFChars(env, jDriverDir, NULL);
  const char *driverName = (*env)->GetStringUTFChars(env, jDriverName, NULL);
  pl("WSI probe: hookLibDir=%s driver=%s%s", hookDir, driverDir, driverName);

  void *custom = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM,
                                          NULL, hookDir, driverDir, driverName,
                                          NULL, NULL);
  pl("adrenotools_open_libvulkan -> %p", custom);
  if(custom) {
    ANativeWindow *win = ANativeWindow_fromSurface(env, jSurface);
    pl("ANativeWindow: %p", (void *)win);
    if(win) {
      probe_wsi(custom, win);
      ANativeWindow_release(win);
    }
  }

  (*env)->ReleaseStringUTFChars(env, jHookDir, hookDir);
  (*env)->ReleaseStringUTFChars(env, jDriverDir, driverDir);
  (*env)->ReleaseStringUTFChars(env, jDriverName, driverName);
  return (*env)->NewStringUTF(env, g_buf);
}

JNIEXPORT jstring JNICALL
Java_com_scprobe_ProbeActivity_probe(JNIEnv *env, jclass cls, jstring jHookDir, jstring jDriverDir, jstring jDriverName) {
  (void)cls;
  g_off = 0;
  g_buf[0] = 0;

  const char *hookDir = (*env)->GetStringUTFChars(env, jHookDir, NULL);
  const char *driverDir = (*env)->GetStringUTFChars(env, jDriverDir, NULL);
  const char *driverName = (*env)->GetStringUTFChars(env, jDriverName, NULL);
  pl("hookLibDir=%s driver=%s%s", hookDir, driverDir, driverName);

  void *custom = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM,
                                          NULL /* tmpLibDir: memfd on API29+ */,
                                          hookDir, driverDir, driverName,
                                          NULL, NULL);
  pl("adrenotools_open_libvulkan -> %p", custom);
  dump_vulkan(custom, "CUSTOM DRIVER (Turnip)");

  void *stock = dlopen("/system/lib64/libvulkan.so", RTLD_NOW);
  dump_vulkan(stock, "STOCK DRIVER (control)");

  (*env)->ReleaseStringUTFChars(env, jHookDir, hookDir);
  (*env)->ReleaseStringUTFChars(env, jDriverDir, driverDir);
  (*env)->ReleaseStringUTFChars(env, jDriverName, driverName);
  return (*env)->NewStringUTF(env, g_buf);
}
