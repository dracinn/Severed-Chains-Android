# Turnip driver drop point

Mesa Turnip Vulkan HAL modules (`vulkan.*.so`) placed here are bundled into
the APK under `assets/turnip/` by the `bundleTurnipDriver` Gradle task and
become selectable in the launcher's Vulkan driver picker.

## Current driver

`vulkan.banner_aio.so` — [Banners-Turnip](https://github.com/The412Banner/Banners-Turnip)
AIO build (Mesa 27.0.0-devel, Vulkan 1.3.370, all Adreno generations).
The release zip ships it as `libvulkan_freedreno.so`; rename it to match
the `vulkan.*.so` convention before dropping it in.

CI downloads the latest `*-Banners-AIO.zip` asset from that repo's releases
during the Android workflow, so release APKs ship the driver even though
this directory's binaries are gitignored.

## Updating

Download the newest `*-Banners-AIO.zip` (or a per-SoC variant) from
<https://github.com/The412Banner/Banners-Turnip/releases>, extract
`libvulkan_freedreno.so`, rename to `vulkan.<variant>.so`, and replace the
file here. Users can also drop drivers into
`Documents/Severed Chains/drivers/` on-device — they're imported at launch
without an APK change.

Other driver sources are listed in `AGENTS.md` (K11MCH1/AdrenoToolsDrivers,
v3kt0r-87/Mesa-Turnip-Builder, Huggo2/turnip-autobuild).
