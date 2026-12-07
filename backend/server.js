import 'dotenv/config';
import express from 'express';
import helmet from 'helmet';
import cors from 'cors';
import rateLimit from 'express-rate-limit';
import multer from 'multer';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { GoogleGenAI } from '@google/genai';

const PORT = Number.parseInt(process.env.PORT || '8080', 10);
const REQUIRE_HTTPS = String(process.env.REQUIRE_HTTPS ?? (process.env.NODE_ENV === 'production' ? 'true' : 'false')).toLowerCase() === 'true';
const MAX_UPLOAD_MB = Math.max(1, Math.min(50, Number.parseInt(process.env.MAX_UPLOAD_MB || '25', 10)));
const MAX_UPLOAD_BYTES = MAX_UPLOAD_MB * 1024 * 1024;
const TEMP_RETENTION_SECONDS = Math.max(15, Number.parseInt(process.env.TEMP_RETENTION_SECONDS || '60', 10));
const AI_TIMEOUT_MS = Math.max(15_000, Number.parseInt(process.env.AI_TIMEOUT_MS || '110000', 10));
const AI_IMAGE_MODEL = (process.env.AI_IMAGE_MODEL || 'gemini-2.5-flash-image').trim();
const GEMINI_API_KEY = (process.env.GEMINI_API_KEY || '').trim();
const ALLOWED_ORIGINS = (process.env.ALLOWED_ORIGINS || '')
  .split(',')
  .map((s) => s.trim())
  .filter(Boolean);

const TEMP_UPLOAD_DIR = path.join(os.tmpdir(), 'optic600-ai-uploads');
await fs.mkdir(TEMP_UPLOAD_DIR, { recursive: true });

const aiClient = GEMINI_API_KEY ? new GoogleGenAI({ apiKey: GEMINI_API_KEY }) : null;

const ALLOWED_MIME_TYPES = new Set([
  'image/jpeg',
  'image/png',
  'image/webp',
  'image/heic',
  'image/heif'
]);

function detectImageTypeFromMagic(buffer) {
  if (!buffer || buffer.length < 12) return null;
  // JPEG: FF D8 FF
  if (buffer[0] === 0xff && buffer[1] === 0xd8 && buffer[2] === 0xff) {
    return { mime: 'image/jpeg', ext: 'jpg' };
  }
  // PNG: 89 50 4E 47 0D 0A 1A 0A
  if (
    buffer[0] === 0x89 &&
    buffer[1] === 0x50 &&
    buffer[2] === 0x4e &&
    buffer[3] === 0x47
  ) {
    return { mime: 'image/png', ext: 'png' };
  }
  // WEBP: RIFF....WEBP
  if (
    buffer.subarray(0, 4).toString('ascii') === 'RIFF' &&
    buffer.subarray(8, 12).toString('ascii') === 'WEBP'
  ) {
    return { mime: 'image/webp', ext: 'webp' };
  }
  // HEIC/HEIF: ....ftyp(heic|heix|mif1|msf1)
  if (buffer.subarray(4, 8).toString('ascii') === 'ftyp') {
    const brand = buffer.subarray(8, 12).toString('ascii');
    if (['heic', 'heix', 'mif1', 'msf1', 'hevc', 'hevx'].includes(brand)) {
      return { mime: 'image/heic', ext: 'heic' };
    }
  }
  return null;
}

async function unlinkTempSafe(filePath) {
  if (!filePath) return;
  const resolved = path.resolve(filePath);
  if (!resolved.startsWith(TEMP_UPLOAD_DIR + path.sep)) return;
  try {
    await fs.unlink(resolved);
  } catch (err) {
    if (err?.code !== 'ENOENT') {
      console.warn('[cleanup] Failed deleting temp file:', err.message);
    }
  }
}

async function sweepOrphanedTempFiles() {
  try {
    const entries = await fs.readdir(TEMP_UPLOAD_DIR);
    const cutoff = Date.now() - TEMP_RETENTION_SECONDS * 1000;
    for (const name of entries) {
      const fullPath = path.resolve(TEMP_UPLOAD_DIR, name);
      if (!fullPath.startsWith(TEMP_UPLOAD_DIR + path.sep)) continue;
      const stat = await fs.stat(fullPath).catch(() => null);
      if (stat && stat.isFile() && stat.mtimeMs < cutoff) {
        await unlinkTempSafe(fullPath);
      }
    }
  } catch {
    // Ignore directory read errors during cleanup sweep
  }
}

setInterval(sweepOrphanedTempFiles, 60_000).unref();
await sweepOrphanedTempFiles();

const storage = multer.diskStorage({
  destination: (_req, _file, cb) => cb(null, TEMP_UPLOAD_DIR),
  filename: (_req, _file, cb) => cb(null, `${crypto.randomUUID()}.upload`)
});

const upload = multer({
  storage,
  limits: {
    fileSize: MAX_UPLOAD_BYTES,
    files: 1,
    fields: 8,
    fieldSize: 4096
  },
  fileFilter: (_req, file, cb) => {
    if (!ALLOWED_MIME_TYPES.has((file.mimetype || '').toLowerCase())) {
      cb(new Error('Unsupported image MIME type. Allowed: JPEG, PNG, WebP, HEIC.'));
      return;
    }
    cb(null, true);
  }
});

function buildHonorEnhancePrompt({ mode, preserveStars, keepSkinTexture }) {
  const normalizedMode = String(mode || 'auto').toLowerCase();
  const baseRules = [
    'You are performing high-precision HONOR-style computational photographic enhancement.',
    'Improve micro-detail, edge clarity, exposure balance, and natural dynamic range.',
    'Remove digital sensor noise, high-ISO grain speckling, and JPEG compression artifacts cleanly.',
    'CRITICAL CONSTRAINTS:',
    '- Preserve the exact facial identity, bone structure, eyes, expression, and natural features of every person.',
    keepSkinTexture
      ? '- Preserve genuine skin pores and micro-texture, natural hair strands, clothing weave, and background details. NEVER apply plastic skin smoothing or waxy airbrushing.'
      : '- Keep natural human details and avoid plastic smoothing.',
    '- NEVER apply aggressive sharpening halos, crunchy HDR outlines, or oversaturated artificial colors.',
    '- Maintain authentic color science and true-to-life white balance.'
  ];

  if (normalizedMode === 'night_sky' || preserveStars) {
    baseRules.push(
      'NIGHT SKY & STAR PRESERVATION RULES:',
      '- Detect and clean random white sensor noise, chroma noise, and isolated single-pixel hot pixels in dark regions.',
      '- STRICTLY preserve all genuine stars, their brightness, color temperature, and pinpoint celestial structure.',
      '- Preserve naturally dark black or deep-blue night sky atmosphere. Do NOT artificially brighten the sky to twilight or invent fake stars.'
    );
  } else if (normalizedMode === 'portrait') {
    baseRules.push(
      'PORTRAIT RULES:',
      '- Preserve flattering yet completely realistic lighting across the face, natural iris catchlights, hair strand separation, and true skin undertones.'
    );
  }

  return baseRules.join('\n');
}

async function runGeminiImageEnhancement({ imageBuffer, mimeType, promptText }) {
  if (!aiClient) {
    const err = new Error('Server AI service is not configured (missing GEMINI_API_KEY on backend).');
    err.statusCode = 503;
    throw err;
  }

  let timer;
  try {
    const timeoutPromise = new Promise((_, reject) => {
      timer = setTimeout(() => {
        const err = new Error('AI enhancement upstream request timed out.');
        err.name = 'AbortError';
        err.statusCode = 504;
        reject(err);
      }, AI_TIMEOUT_MS);
    });

    const response = await Promise.race([
      aiClient.models.generateContent({
        model: AI_IMAGE_MODEL,
        contents: [
          {
            role: 'user',
            parts: [
              {
                inlineData: {
                  mimeType,
                  data: imageBuffer.toString('base64')
                }
              },
              { text: promptText }
            ]
          }
        ],
        config: {
          responseModalities: ['IMAGE']
        }
      }),
      timeoutPromise
    ]);

    const parts = response?.candidates?.[0]?.content?.parts || [];
    const imagePart = parts.find((p) => p?.inlineData?.data);
    if (!imagePart?.inlineData?.data) {
      const textHint = parts.map((p) => p?.text).filter(Boolean).join(' ').trim();
      const err = new Error(textHint || 'AI model did not return an enhanced image.');
      err.statusCode = 502;
      throw err;
    }

    const outBuffer = Buffer.from(imagePart.inlineData.data, 'base64');
    const verified = detectImageTypeFromMagic(outBuffer);
    if (!verified || outBuffer.length < 256) {
      const err = new Error('Backend received invalid or empty image bytes from AI provider.');
      err.statusCode = 502;
      throw err;
    }

    return {
      buffer: outBuffer,
      mimeType: verified.mime,
      ext: verified.ext
    };
  } finally {
    clearTimeout(timer);
  }
}

const app = express();
app.set('trust proxy', 1);
app.use(helmet());
app.use(
  cors({
    origin: (origin, callback) => {
      if (!origin || ALLOWED_ORIGINS.length === 0 || ALLOWED_ORIGINS.includes(origin)) {
        callback(null, true);
      } else {
        callback(new Error('Origin not permitted'));
      }
    }
  })
);

// Enforce HTTPS in production or when REQUIRE_HTTPS=true
app.use((req, res, next) => {
  if (req.path === '/health') return next();
  if (!REQUIRE_HTTPS) return next();
  const forwardedProto = String(req.get('x-forwarded-proto') || '').split(',')[0].trim().toLowerCase();
  if (req.secure || forwardedProto === 'https') {
    return next();
  }
  return res.status(426).json({
    error: 'HTTPS required. Rejecting insecure cleartext HTTP upload.'
  });
});

const apiLimiter = rateLimit({
  windowMs: 60 * 1000,
  limit: 30,
  standardHeaders: true,
  legacyHeaders: false
});
app.use('/api/', apiLimiter);

app.get('/health', (_req, res) => {
  res.json({
    ok: true,
    service: 'optic600-ai-backend',
    aiConfigured: Boolean(aiClient),
    model: AI_IMAGE_MODEL,
    httpsRequired: REQUIRE_HTTPS,
    maxUploadMb: MAX_UPLOAD_MB,
    tempRetentionSeconds: TEMP_RETENTION_SECONDS
  });
});

app.get('/api/v1/privacy-policy', (_req, res) => {
  res.json({
    service: 'Optic 600 Automatic AI Imaging Backend',
    transportSecurity: 'All uploads require TLS/HTTPS encryption in transit.',
    processingPurpose: 'Uploaded photo copies are processed solely to perform clarity, exposure, noise reduction, star preservation, and requested creative edits.',
    retentionAndDeletion: `Temporary uploaded copies are stored in isolated server temp storage only for the active request and deleted immediately in a finally handler upon response completion (safety sweep ceiling: ${TEMP_RETENTION_SECONDS}s). Original photos remain untouched on your device.`,
    modelTraining: 'Client images are never retained in backend permanent storage or databases.'
  });
});

async function handleImageRoute(req, res, buildPromptFn) {
  const tempPath = req.file?.path;
  try {
    if (!req.file || !tempPath) {
      return res.status(400).json({ error: 'Missing image file in multipart field "image".' });
    }

    const inputBuffer = await fs.readFile(tempPath);
    if (inputBuffer.length === 0 || inputBuffer.length > MAX_UPLOAD_BYTES) {
      return res.status(400).json({ error: `Image size must be between 1 byte and ${MAX_UPLOAD_MB} MB.` });
    }

    const detected = detectImageTypeFromMagic(inputBuffer);
    if (!detected) {
      return res.status(415).json({ error: 'File contents do not match a valid JPEG, PNG, WebP, or HEIC image.' });
    }

    const promptResult = buildPromptFn(req);
    if (promptResult.error) {
      return res.status(400).json({ error: promptResult.error });
    }

    const enhanced = await runGeminiImageEnhancement({
      imageBuffer: inputBuffer,
      mimeType: detected.mime,
      promptText: promptResult.prompt
    });

    await unlinkTempSafe(tempPath);

    res.setHeader('Content-Type', enhanced.mimeType);
    res.setHeader('Content-Length', String(enhanced.buffer.length));
    res.setHeader('X-Temp-File-Deleted', 'true');
    res.setHeader('X-Retention-Policy', 'immediate-delete-after-processing');
    res.setHeader('X-AI-Model', AI_IMAGE_MODEL);
    return res.status(200).send(enhanced.buffer);
  } catch (err) {
    const status = Number.isInteger(err?.statusCode) ? err.statusCode : 500;
    const message = err?.name === 'AbortError'
      ? 'AI enhancement upstream request timed out.'
      : err?.message || 'AI image processing failed.';
    return res.status(status).json({ error: message });
  } finally {
    await unlinkTempSafe(tempPath);
  }
}

app.post('/api/v1/enhance', upload.single('image'), async (req, res) => {
  await handleImageRoute(req, res, (request) => {
    const rawMode = String(request.body?.mode || 'auto').toLowerCase().slice(0, 32);
    const mode = ['auto', 'night_sky', 'portrait'].includes(rawMode) ? rawMode : 'auto';
    const preserveStars = String(request.body?.preserve_stars || 'true').toLowerCase() === 'true';
    const keepSkinTexture = String(request.body?.keep_skin_texture || 'true').toLowerCase() === 'true';
    return {
      prompt: buildHonorEnhancePrompt({ mode, preserveStars, keepSkinTexture })
    };
  });
});

app.post('/api/v1/edit', upload.single('image'), async (req, res) => {
  await handleImageRoute(req, res, (request) => {
    const rawPrompt = String(request.body?.prompt || '').trim();
    if (!rawPrompt || rawPrompt.length > 800) {
      return { error: 'Prompt must be between 1 and 800 characters.' };
    }
    const guardedPrompt = `${rawPrompt}\n\nKeep facial identity, natural textures, and structural fidelity intact without oversharpening or plastic skin smoothing.`;
    return { prompt: guardedPrompt };
  });
});

app.use((err, _req, res, _next) => {
  if (err instanceof multer.MulterError) {
    if (err.code === 'LIMIT_FILE_SIZE') {
      return res.status(413).json({ error: `Uploaded image exceeds ${MAX_UPLOAD_MB} MB limit.` });
    }
    return res.status(400).json({ error: err.message });
  }
  return res.status(400).json({ error: err?.message || 'Invalid request' });
});

app.listen(PORT, () => {
  console.log(`Optic 600 AI backend listening on port ${PORT} (HTTPS required: ${REQUIRE_HTTPS})`);
});
