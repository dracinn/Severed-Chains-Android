# Studio third-party source and notices

> **Note — source version on `main`:** The `distribution-reference/` notices below come from the historical **`HD Pose Studio v0.3.1-beta`** projection (`ed08fab7da23f7f69f8be370d077d0dd7cffe7c9`) currently on `LOD-Studio` `main` (which bundled Academy v26.1). For **`LOD Character Studio v0.4.0-beta`** (which bundles **Interactive Academy v27**), download the matching notices and source archives from **[LOD-Studio `v0.4.0-beta`](https://github.com/daemon2007/LOD-Studio/releases/tag/v0.4.0-beta)** — in particular `LOD-Character-Studio-v0.4.0-beta-companion-third-party-source.zip` (SHA-256 `c86e4bd22bc6f4958fcd9408aa65161bf5201066112b5d80a3a4974187598f8e`) and `LOD-Character-Studio-v0.4.0-beta-studio-source.zip` (SHA-256 `298787755aee92e234d92ea56c6a415d328eea17051a5ed7abafa34d7095c802`).

The [dependency record](distribution-reference/STUDIO_DEPENDENCY_RECORD.json) lists the bundled JARs and their SHA-256 values for the `v0.3.1-beta` projection on `main`. Each release download carries its notices in its `licenses` and `runtime/legal` folders; keep them with any copy.

| Component | Source | Notice |
|---|---|---|
| Amazon Corretto 25 runtime | [corretto-25](https://github.com/corretto/corretto-25) | [legal](distribution-reference/runtime/legal) |
| JavaFX 21.0.1 | [jfx21u](https://github.com/openjdk/jfx21u/tree/21.0.1-ga) | [javafx](distribution-reference/licenses/javafx) |
| LWJGL 3.4.3 | [lwjgl3](https://github.com/LWJGL/lwjgl3/tree/3.4.3) | [lwjgl](distribution-reference/licenses/lwjgl) |
| Assimp (in LWJGL natives) | [assimp](https://github.com/assimp/assimp) | [assimp](distribution-reference/licenses/assimp) |
| Draco (in LWJGL natives) | [draco](https://github.com/google/draco) | [draco](distribution-reference/licenses/draco) |
| stb (in LWJGL natives) | [stb](https://github.com/nothings/stb) | [stb](distribution-reference/licenses/stb) |
| Gson 2.13.2 | [gson](https://github.com/google/gson/tree/gson-parent-2.13.2) | [gson](distribution-reference/licenses/gson) |
| JOML 1.10.8 | [JOML](https://github.com/JOML-CI/JOML/tree/1.10.8) | [joml](distribution-reference/licenses/joml) |

The `v0.3.1-beta` projection references Academy v26.1; **`LOD Character Studio v0.4.0-beta`** bundles **Interactive Academy v27** unchanged under `academy/`.
