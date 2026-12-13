# XCAM (Android, Kotlin + CameraX)

Port dari versi HTML. Native, ringan, tanpa Compose.

## Cara build
Butuh: JDK 17 dan Android SDK (platform 34). Cara termudah: buka folder ini di **Android Studio** (Hedgehog/Iguana atau lebih baru), tunggu sync, lalu Run.

Lewat terminal:

    ./gradlew assembleDebug      # APK: app/build/outputs/apk/debug/app-debug.apk
    ./gradlew assembleRelease    # APK kecil (minify + shrink), ditandatangani kunci debug

Gradle 8.9 akan terunduh otomatis oleh wrapper. Jika `ANDROID_HOME` belum ada, buat `local.properties`:

    sdk.dir=/path/ke/Android/Sdk

## Fitur
- Foto resolusi tertinggi sensor (maks. sisi 4096 px), rasio 4:3 / 16:9 / 1:1 (hasil = isi preview)
- Video (Full HD), pinch-zoom, tap fokus, senter, grid, timer 3/10 dtk, kamera depan/belakang
- Filter: Normal, Colorful, B&W, Vintage, Cool, Warm, Sinema + mode Malam & Hilangkan Silau
- **Enhance** (default aktif): sedikit lebih cerah (+5%) dan tajam, kontras/warna hampir tidak berubah
- Foto disimpan ke Pictures/XCAM, video ke Movies/XCAM

## Renderer foto (ikon setelan di kanan atas)
- **Otomatis**: OpenGL ES di GPU, otomatis pindah ke CPU jika gagal
- **OpenGL ES (GPU)**: satu pass shader (penajaman + warna + kompresi highlight), tercepat
- **CPU**: tanpa GPU, paling kompatibel

Preview live memakai layer hardware (GPU) untuk filter warna.

## Struktur
- `MainActivity.kt` — UI, CameraX, foto/video
- `Look.kt` — daftar filter & penggabung jadi satu matriks warna
- `GlProcessor.kt` / `CpuProcessor.kt` / `ImageProcessor.kt` — pemroses gambar
