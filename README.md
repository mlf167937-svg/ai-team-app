# XCAM 2.1 — Advanced Computational Photography Camera

**XCAM By @RexStudio** · package `com.xcam.app`

This is an incremental upgrade of the supplied XCAM CameraX application. The existing Kotlin project, CameraX camera workflow, launcher icon resources, package name and Android Gradle configuration have been retained.

## Project and build

| Component | Configuration |
|---|---|
| Android Gradle Plugin | 8.5.2 |
| Gradle wrapper | 8.9 |
| Kotlin Android | 2.0.20 |
| Compile / target SDK | 34 / 34 |
| Minimum SDK | 29 |
| Java target | 17 |
| CameraX | 1.3.4 |

Build with JDK 17 and Android SDK platform 34:

```bash
./gradlew --no-daemon clean :app:assembleDebug :app:lint
```

Debug output: `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions workflow: **Build XCAM 2.1** (`.github/workflows/xcam-build-debug.yml`). When a runner completes the build successfully, it publishes artifact **XCAM-2.1** containing `XCAM-2.1-Debug.apk` and a separate build-log artifact.

## Implemented in this source upgrade

### Renderer selection and diagnostics

- Exactly two selectable renderers remain: **OpenGL ES — Automatic GPU Compatibility** and **CPU Renderer — Automatic CPU Optimization**.
- EGL context probing attempts GLES 3.2, 3.1, 3.0 and 2.0. A candidate is accepted only after the required shader compiles/links and a small FBO draw/readback smoke test succeeds.
- GPU diagnostics include vendor, renderer, GL/GLSL version, maximum texture size, fragment precision, extension string and shader test status.
- Still-photo GPU failures explicitly fall back to CPU. The capture status includes the selected/used engine and fallback reason.
- CPU processing chooses a bounded worker count using logical processors, app memory class, heap capacity, ABI and a frame-memory budget. It uses scanline tiles and falls back to sequential processing when the memory/worker constraints are not met.

### Shader engine and presets

- Modular classes cover shader repository, importer, validator, compiler, renderer, cache, preset data, parameters and compatibility metadata.
- Eight built-in XCAM GLSL fragment presets are included: PTGI HRR, Cinematic BSL, Natural HDR, Film Neutral, Natural Portrait, Night Clean, Clarity Soft and Warm Film.
- These names describe visual presets only. PTGI HRR does not imply ray tracing, AI or physically traced global illumination. Natural HDR is an SDR tone treatment; the app does not claim Ultra HDR output.
- Built-in presets also map to restrained CPU filter equivalents. Custom GLSL is GPU-only; CPU mode does not interpret or pretend to execute GLSL.
- Shader preview and photo rendering call the actual GLES fragment renderer when available. GPU rendering is used for still-photo rendering; the live CameraX preview remains on the existing PreviewView hardware color-filter path and is not currently a custom GLSL SurfaceProcessor pipeline.

### Custom shader packages

- `.xshader` is a ZIP package with `manifest.json`, `shaders/fragment.glsl`, optional `shaders/vertex.glsl`, and optional `preview.png`.
- Import checks extension, archive size, expanded size, allowed entry names, path traversal, manifest fields, source limits, uniform declarations, loop bounds, minimum GLES version and required extensions, then compiles/links the actual shader.
- The importer rejects arbitrary files and scripts. Only the documented GLSL shader sources and optional PNG preview are read.
- Imported packages can be previewed, applied, inspected, parameterized, exported and removed. Bundled presets are not deleted by custom-shader removal.
- Imported shader files are stored in the app's private XCAM shader repository first. When a shared XCAM folder has been granted through the Android folder picker, the package is also mirrored to `XCAM/shaders/`.

### Storage and gallery

- Camera photos are written using MediaStore to `XCAM/photos/` (with original/live-photo subfolders); videos are written to `XCAM/videos/`.
- Camera photos and videos use MediaStore relative paths `XCAM/photos/` and `XCAM/videos/`, which are visible to the user in shared storage on supported Android devices. No broad `MANAGE_EXTERNAL_STORAGE` permission is requested.
- Shared media permissions are declared by Android version: `READ_EXTERNAL_STORAGE` through API 32 (Android 10–12), `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` on API 33+, plus `READ_MEDIA_VISUAL_USER_SELECTED` on API 34 for Android 14's selected-photo access. Runtime permission requests occur the first time the gallery opens. If broader permission is declined, the XCAM gallery remains available for media created by XCAM.
- The optional Storage Access Framework picker grants access to a user-selected shared folder for the XCAM folder structure and for mirroring custom shader packages/config. The selected SAF tree is not falsely treated as a replacement for MediaStore's `XCAM/photos/` and `XCAM/videos/` paths.
- `MANAGE_EXTERNAL_STORAGE` is intentionally not requested. Camera media is written with MediaStore and access to a chosen folder uses SAF, which avoids asking for unrestricted file-system access. `WRITE_EXTERNAL_STORAGE` is also unnecessary for this scoped-storage configuration.
- A versioned config is saved atomically in app-private `files/XCAM/config/config.json`; when the SAF folder is available it is mirrored to `XCAM/config/config.json`. Imported shader packages remain in the private repository first and are mirrored to `XCAM/shaders/` when permission is granted.
- The gallery uses a full-screen, dark Library interface with a restrained iPhone-inspired hierarchy, segmented All/Photos/Videos tabs, rounded three-column thumbnails, quiet metadata and an uncluttered empty state. It queries MediaStore, loads only thumbnail-size bitmaps, caches thumbnails with a bounded LRU cache, pages results in groups of 36, sorts by date and groups matching Live Photo pairs by their shared session ID.
- Photo/video share, delete and export actions are provided. Live Photo pair actions include playback, still/motion export and ZIP package export.

### Preserved camera and photo pipeline

- Existing CameraX photo/video capture, camera switching, zoom, tap-to-focus, flash, exposure compensation, timer, aspect ratio, Live Photo controls and existing legacy looks remain in place.
- Auto HD remains deterministic conventional image processing; it is not an AI model.
- Original capture, orientation correction, enhancement, shader rendering, optional watermark, JPEG encoding and MediaStore save remain in the still-photo path. Decode retries use larger sampling factors only after memory allocation failures and report that condition.
- Watermark remains `XCAM By @RexStudio`; existing launcher icon assets have not been replaced.

## Custom shader GLSL contract

The custom fragment shader must declare:

```glsl
varying vec2 vTexCoord;
uniform sampler2D uTexture;
uniform float uIntensity;
```

A fragment `main()` should sample `uTexture` at `vTexCoord` and blend its effect using `uIntensity` (0.0–1.0). When supplying a custom vertex shader, it must expose `aPosition`, `aTexCoord`, and `vTexCoord`. Additional manifest parameters currently support `uniform float` values only.

Minimal package layout:

```text
MyShader.xshader
├── manifest.json
├── preview.png                 # optional
└── shaders/
    ├── fragment.glsl
    └── vertex.glsl              # optional
```

Example `manifest.json`:

```json
{
  "id": "my_custom_shader",
  "name": "My Custom Shader",
  "version": "1.0",
  "author": "User",
  "description": "Custom XCAM shader",
  "minGlesVersion": "2.0",
  "entryPoint": "shaders/fragment.glsl"
}
```

In the app, open **Settings → Open Shader Center → Import Shader (.xshader)**. XCAM validates the package and reports an informative compile/link failure when the source is incompatible. Choose **Preview**, then **Apply** to select it for still-photo rendering. GLSL custom shaders require the OpenGL ES renderer.

## Important verification limits

- The source has not been built into an APK in the current container: the Gradle 8.9 wrapper download was blocked by unavailable DNS/network access, and no Android SDK installation (`ANDROID_HOME`/`ANDROID_SDK_ROOT`) is present. The checked-in GitHub Actions workflow is configured to assemble and lint on a hosted runner, but no successful remote run is claimed here.
- No physical Android devices are attached. GLES driver compatibility, CameraX device combinations, real storage picker behavior, low-memory behavior and gallery performance require device testing.
- The custom fragment shader pipeline is wired to still-photo rendering and the shader preview screen. Applying custom GLSL directly to live CameraX frames would require a CameraX SurfaceProcessor/CameraEffect integration and is not claimed by this build.
- Ultra HDR/JPEG_R gain-map capture/export is not implemented; HDR Enhancement remains an SDR bitmap tone treatment.
- The gallery's media indexing is based on MediaStore and file/session naming. Hardware timestamp-perfect synchronization for Live Photo is not claimed.

## Main implementation files

- `MainActivity.kt` — CameraX lifecycle, capture pipeline, settings, shader/gallery navigation and Live Photo actions.
- `GlProcessor.kt` — EGL/GLES capability probing, shader compilation, FBO execution and bitmap rendering.
- `ShaderEngine.kt` — built-ins, manifest/repository, import/export, validation, compile cache and shader rendering.
- `CpuProcessor.kt` / `CpuRuntimeProfile.kt` — memory-aware CPU processing and device profile.
- `ImageProcessor.kt` / `RendererCapabilities.kt` — backend routing and diagnostics.
- `XcamStorage.kt` — SAF folder selection and atomic versioned config.
