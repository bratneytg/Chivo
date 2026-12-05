// Chivo — servidor
// Recibe las líneas de texto que el móvil ha leído con OCR (y opcionalmente una foto), pide a Claude que
// resuelva la pregunta de examen de AWS que está en el centro de la cámara y devuelve qué líneas marcar.

import express from "express";
import crypto from "node:crypto";
import Anthropic from "@anthropic-ai/sdk";
import { SYSTEM, TOOL, buildUserText, normalizeItems } from "./aws.js";

const PORT = Number(process.env.PORT || 8795);
const TOKEN = (process.env.CHIVO_TOKEN || "").trim();
// La contraseña de ejemplo está publicada en GitHub: con ella cualquiera gastaría tu saldo de Anthropic.
if (TOKEN.length < 16 || TOKEN === "houseboys") {
  console.error("CHIVO_TOKEN falta o es débil (mínimo 16 caracteres y distinta del ejemplo). Genera uno con: openssl rand -hex 24");
  process.exit(1);
}
const MAX_LINES = 260;
const MAX_LINE_LEN = 400;
const MAX_IMAGE_B64 = 3_000_000; // ~2,2 MB de JPEG
const CACHE_MAX = 1000;
const RATE_PER_MIN = Number(process.env.CHIVO_RATE_PER_MIN || 60);

// Dos niveles: normal (Sonnet, para el live) y preciso (Opus, para preguntas difíciles de AWS).
// Si un modelo no existe en tu cuenta se prueba automáticamente el siguiente de su lista.
const tiers = {
  fast: {
    models: uniq([process.env.CHIVO_MODEL, "claude-sonnet-5-5", "claude-sonnet-4-5", "claude-haiku-5-5"]),
    idx: 0,
  },
  precise: {
    models: uniq([process.env.CHIVO_MODEL_PRECISE, "claude-opus-5-5", "claude-opus-4-5", "claude-sonnet-5-5"]),
    idx: 0,
  },
};
function uniq(a) {
  return [...new Set(a.filter(Boolean))];
}
const modelOf = (tier) => tiers[tier].models[tiers[tier].idx];

const API_KEY = (process.env.ANTHROPIC_API_KEY || "").trim();
// No se cierra si falta la clave: así la app puede mostrar el motivo en vez de un 502 sin explicación
const anthropic = API_KEY ? new Anthropic({ apiKey: API_KEY, maxRetries: 2 }) : null;

const app = express();
app.disable("x-powered-by");
// Solo se fía de X-Forwarded-For si se indica (p. ej. TRUST_PROXY=1 detrás de Caddy/nginx); si no, cualquiera
// podría inventarse una IP distinta en cada petición y saltarse el límite de peticiones.
app.set("trust proxy", process.env.TRUST_PROXY ? (/^\d+$/.test(process.env.TRUST_PROXY) ? Number(process.env.TRUST_PROXY) : process.env.TRUST_PROXY) : false);
app.use(express.json({ limit: "4mb" }));

// ---------- errores de la API ----------

function explainError(e, tier = "fast") {
  if (!anthropic) return "Falta ANTHROPIC_API_KEY en el .env del servidor";
  const status = e?.status;
  const text = String(e?.error?.error?.message || e?.message || "");
  if (status === 401) return "La ANTHROPIC_API_KEY del servidor no es válida";
  if (status === 403) return "La clave de Anthropic no tiene permiso para usar la API";
  if (status === 400 && /credit|balance|billing/i.test(text))
    return "Tu cuenta de Anthropic no tiene saldo (console.anthropic.com → Billing)";
  if (status === 404) return "El modelo " + modelOf(tier) + " no está disponible en tu cuenta";
  if (status === 429) return "Límite de la API de Anthropic alcanzado, espera un poco";
  if (status === 529 || status === 503) return "La API de Claude está saturada, prueba en unos segundos";
  if (!status)
    return "El servidor no puede conectar con api.anthropic.com (" + (e?.cause?.code || e?.code || text || "sin red") + ")";
  return "Error de la API de Claude " + status + ": " + text.slice(0, 160);
}

async function callClaude(tier, params) {
  if (!anthropic) throw new Error("sin clave");
  const t = tiers[tier];
  for (;;) {
    try {
      return await anthropic.messages.create({ ...params, model: t.models[t.idx] });
    } catch (e) {
      if (e?.status === 404 && t.idx < t.models.length - 1) {
        console.warn(`Modelo ${t.models[t.idx]} no disponible, pruebo ${t.models[t.idx + 1]}`);
        t.idx++;
        continue;
      }
      throw e;
    }
  }
}

async function checkClaude(tier = "fast") {
  try {
    await callClaude(tier, { max_tokens: 1, messages: [{ role: "user", content: "ok" }] });
    return null;
  } catch (e) {
    return explainError(e, tier);
  }
}

// ---------- caché y límites ----------

const cache = new Map();
function cacheGet(k) {
  if (!cache.has(k)) return undefined;
  const v = cache.get(k);
  cache.delete(k);
  cache.set(k, v);
  return v;
}
function cacheSet(k, v) {
  cache.set(k, v);
  while (cache.size > CACHE_MAX) cache.delete(cache.keys().next().value);
}

const buckets = new Map();
function rateOk(ip) {
  const now = Date.now();
  const b = buckets.get(ip) || { tokens: RATE_PER_MIN, ts: now };
  b.tokens = Math.min(RATE_PER_MIN, b.tokens + ((now - b.ts) / 60000) * RATE_PER_MIN);
  b.ts = now;
  const ok = b.tokens >= 1;
  if (ok) b.tokens -= 1;
  buckets.set(ip, b);
  return ok;
}

function safeEqual(a, b) {
  const ab = Buffer.from(a);
  const bb = Buffer.from(b);
  return ab.length === bb.length && crypto.timingSafeEqual(ab, bb);
}

// Fallos de contraseña: tope global (no depende de la IP) para que no se pueda adivinar a fuerza bruta.
const AUTH_MAX_FAILS = 30;
const AUTH_WINDOW_MS = 10 * 60_000;
let authFails = { n: 0, since: Date.now() };
function auth(req, res, next) {
  const now = Date.now();
  if (now - authFails.since > AUTH_WINDOW_MS) authFails = { n: 0, since: now };
  if (authFails.n >= AUTH_MAX_FAILS) return res.status(429).json({ error: "demasiados intentos, espera unos minutos" });
  const h = req.get("authorization") || "";
  const tok = h.startsWith("Bearer ") ? h.slice(7).trim() : "";
  if (!tok || !safeEqual(tok, TOKEN)) {
    authFails.n++;
    return res.status(401).json({ error: "token inválido" });
  }
  next();
}

// ---------- resolver ----------

async function solve({ lines, image, focus, explain, tier }) {
  const content = [];
  if (image) content.push({ type: "image", source: { type: "base64", media_type: "image/jpeg", data: image } });
  content.push({ type: "text", text: buildUserText(lines, focus, explain) });

  const msg = await callClaude(tier, {
    max_tokens: explain ? 3000 : 2200,
    system: SYSTEM,
    tools: [TOOL],
    tool_choice: { type: "tool", name: "responder" },
    messages: [{ role: "user", content }],
  });
  const block = msg.content.find((b) => b.type === "tool_use");
  return { items: normalizeItems(block?.input?.items, lines.length), usage: msg.usage };
}

// ---------- rutas ----------

app.get(["/health", "/chivo/health"], (_req, res) =>
  res.json({ ok: true, service: "chivo", model: modelOf("fast"), precise: modelOf("precise"), apiKey: !!anthropic })
);

// Comprueba contraseña, clave, saldo y modelo (gasta 1 token)
app.get(["/api/ping", "/chivo/api/ping"], auth, async (req, res) => {
  const tier = req.query.precise === "1" ? "precise" : "fast";
  const error = await checkClaude(tier);
  res.json({ ok: !error, service: "chivo", model: modelOf(tier), error });
});

app.post(["/api/solve", "/chivo/api/solve"], auth, async (req, res) => {
  const ip = req.ip || "?";
  if (!rateOk(ip)) return res.status(429).json({ error: "demasiadas peticiones" });

  const { lines, image, focus, explain, precise } = req.body || {};
  if (!Array.isArray(lines) || lines.length === 0 || lines.length > MAX_LINES) {
    return res.status(400).json({ error: "lines debe ser una lista de 1 a " + MAX_LINES + " textos" });
  }
  const clean = lines.map((l) => String(l ?? "").replace(/\s+/g, " ").trim().slice(0, MAX_LINE_LEN));
  let img = null;
  if (typeof image === "string" && image.length > 0) {
    if (image.length > MAX_IMAGE_B64) return res.status(413).json({ error: "imagen demasiado grande" });
    img = image;
  }
  const tier = precise ? "precise" : "fast";
  const args = {
    lines: clean,
    image: img,
    focus: Number.isInteger(focus) ? focus : null,
    explain: explain !== false,
    tier,
  };

  const key = crypto
    .createHash("sha256")
    .update(JSON.stringify([modelOf(tier), args.focus, args.explain, !!img, clean.join("\n").toLowerCase()]))
    .digest("hex");
  const hit = cacheGet(key);
  if (hit) return res.json({ ...hit, cached: true, ms: 0 });

  const t0 = Date.now();
  try {
    const { items, usage } = await solve(args);
    const out = { items, model: modelOf(tier) };
    cacheSet(key, out);
    const ms = Date.now() - t0;
    const it = items[0];
    console.log(
      `${new Date().toISOString()} ${ip} ${modelOf(tier)} lineas=${clean.length} img=${!!img} ` +
        `${it ? it.type + ":" + it.answers.map((a) => a.label + (a.verdict === undefined ? "" : a.verdict ? "=V" : "=F")).join(",") : "sin pregunta"} ` +
        `in=${usage?.input_tokens} out=${usage?.output_tokens} ${ms}ms`
    );
    res.json({ ...out, cached: false, ms });
  } catch (e) {
    const why = explainError(e, tier);
    console.error("Error llamando a Claude:", e?.status, e?.message, "→", why);
    res.status(502).json({ error: why });
  }
});

// Cualquier otra ruta: 404 en JSON, identificando que sí es Chivo
app.use((req, res) => res.status(404).json({ service: "chivo", error: `Chivo no tiene la ruta ${req.method} ${req.path}` }));

app.listen(PORT, "0.0.0.0", async () => {
  console.log(`Chivo (modo AWS) escuchando en :${PORT}`);
  const error = await checkClaude("fast");
  console.log(error ? `⚠ Claude NO funciona: ${error}` : `✓ Claude OK con el modelo ${modelOf("fast")}`);
});
