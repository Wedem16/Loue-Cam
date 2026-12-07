# Optic 600 (HONOR 600 Cam)

Android camera app built with Kotlin, Jetpack Compose, **Jetpack CameraX**, Camera2 Level 3 (30s Pro shutter, Log profiles, 60fps HDR video, RAW DNG), **Android WorkManager**, and an optional self-hosted **HTTPS AI Image Enhancement Backend**.

## Architecture Highlights
- **Immediate Local Gallery Preservation**: Captured originals save immediately to `DCIM/Optic600` (`MediaStore`). Originals are never overwritten or deleted if AI processing fails or the device is offline.
- **Jetpack CameraX Primary Photo Pipeline** (`CameraXCaptureEngine.kt`): Uses `ProcessCameraProvider`, `Preview`, `ImageCapture` (`MAXIMIZE_QUALITY`), `ImageAnalysis`, and `Camera2Interop` for standard `PHOTO` and `PORTRAIT` captures, seamlessly sharing the viewfinder surface with `Camera2Engine` for specialized Pro 30s / RAW / Slow-Mo / 60fps HDR Video sessions.
- **Persistent WorkManager Queue** (`AutoEnhanceUploadWorker.kt`, `CloudEnhancementScheduler.kt`, `EnhancementQueueStore.kt`): Queues background AI enhancement tasks with `NetworkType.CONNECTED` and exponential backoff retries. Holds cleanly while offline and uploads automatically when connectivity returns.
- **Explicit Consent & Retention Disclosure** (`CloudAiConsentDialog`): Explains HTTPS upload, HONOR-style AI enhancement (clarity, natural tone, star/sky preservation, skin/identity preservation), and immediate temporary server-side deletion before any upload occurs. Users can toggle Cloud AI off or choose On-Device ONNX AI anytime in Settings.
- **HTTPS-Only Security & Zero APK Secrets**: `usesCleartextTraffic="false"`, `network_security_config.xml`, URL validator (`https://` required), magic-byte & size checks (`<= 25 MB`). Zero Firebase SDKs and zero AI API keys live inside the APK.

## Android Dependencies
- `androidx.camera:*` (`1.5.0`): `camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`
- `androidx.work:work-runtime-ktx` (`2.10.0`) & `androidx.work:work-testing` (`2.10.0`)
- `com.squareup.okhttp3:okhttp` (`4.10.0`) & `logging-interceptor`
- `com.microsoft.onnxruntime:onnxruntime-android` (`1.22.0`) for offline HONOR AI & Night Sky Denoise
- `androidx.media3:*`, `com.google.mlkit:*`, Jetpack Compose BOM (`2024.09.00`)

## Backend Setup (`/backend`)
```bash
cd backend
cp .env.example .env
# Add your GEMINI_API_KEY inside backend/.env only
npm install
npm start
```
Deploy behind an HTTPS reverse proxy (e.g. Caddy, Nginx, Cloud Run) and enter your `https://...` endpoint URL in **Optic 600 -> Settings -> HTTPS AI Backend URL**. See `backend/README.md` for Docker and retention details.

## Android Build Instructions
```bash
# Run JVM & WorkManager unit tests
gradle :app:testDebugUnitTest

# Assemble debug APK
gradle :app:assembleDebug
```
