# Optic 600 AI Enhancement Backend

HTTPS API service that performs natural HONOR-style AI photo enhancement and prompt-based studio edits while keeping all AI API keys exclusively on the server.

## Privacy & Retention Rules
1. **Encrypted Transit**: In production (`REQUIRE_HTTPS=true`), all cleartext HTTP uploads are rejected (`426 Upgrade Required`). Deploy behind TLS (Nginx, Caddy, Cloudflare Tunnel, Cloud Run, or Fly.io).
2. **Zero Permanent Storage**: Uploaded photo copies are written only to an isolated OS temporary directory under random UUID names and deleted immediately inside a `finally` block once processing finishes.
3. **Orphan Safety Sweep**: Any interrupted temp file older than `TEMP_RETENTION_SECONDS` (default `60s`) is automatically purged.
4. **Originals Protected**: The Android app never deletes or overwrites the original captured photo; the backend returns a separate enhanced image binary.

## Configuration
```bash
cd backend
cp .env.example .env
# Edit .env and set GEMINI_API_KEY=your_server_side_key
npm install
npm start
```

### Environment Variables
- `PORT`: Listening port (default `8443` / `8080` in Docker).
- `REQUIRE_HTTPS`: Set `true` behind TLS reverse proxy in production (`false` only for local dev behind SSH/ADB tunnel).
- `GEMINI_API_KEY`: Server-side AI API credential (NEVER put this inside the Android APK).
- `AI_IMAGE_MODEL`: Image enhancement/edit model ID (default `gemini-2.5-flash-image`).
- `MAX_UPLOAD_MB`: Max multipart image upload size (default `25`).
- `TEMP_RETENTION_SECONDS`: Safety cleanup window in seconds (default `60`).

## Endpoints
- `POST /api/v1/enhance` (`multipart/form-data`: `image`, `mode=auto|night_sky|portrait`, `preserve_stars=true|false`, `keep_skin_texture=true`)
- `POST /api/v1/edit` (`multipart/form-data`: `image`, `prompt`)
- `GET /api/v1/privacy-policy`
- `GET /health`

## Reverse Proxy HTTPS Example (Caddy)
```caddyfile
cam-ai.yourdomain.com {
    reverse_proxy localhost:8443
}
```
Then enter `https://cam-ai.yourdomain.com` inside **Optic 600 -> Settings -> Cloud AI Backend URL**.
