// Chivo — servidor
// Recibe las líneas de texto que el móvil ha leído con OCR (y opcionalmente una foto),
// pide a Claude que identifique las preguntas tipo test y devuelve, para cada una,
// el índice de la línea donde empieza la opción correcta.

import express from "express";
import crypto from "node:crypto";
import Anthropic from "@anthropic-ai/sdk";

const PORT = Number(process.env.PORT || 8795);
const TOKEN = process.env.CHIVO_TOKEN || "";
const MODEL = process.env.CHIVO_MODEL || "claude-haiku-5-5";
const MAX_LINES = 220;
const MAX_LINE_LEN = 400;
const MAX_IMAGE_B64 = 3_000_000; // ~2,2 MB de JPEG
const CACHE_MAX = 1000;
const RATE_PER_MIN = Number(process.env.CHIVO_RATE_PER_MIN || 40);

if (!process.env.ANTHROPIC_API_KEY) {
  console.error("Falta ANTHROPIC_API_KEY en el entorno.");
  process.exit(1);
}
if (TOKEN.length < 16) {
  console.error("Define CHIVO_TOKEN (mínimo 16 caracteres) para proteger el servidor.");
  process.exit(1);
}

const anthropic = new Anthropic();
const app = express();
app.disable("x-powered-by");
app.set("trust proxy", true);
app.use(express.json({ limit: "4mb" }));

// ---------- utilidades ----------

const cache = new Map(); // clave -> resultado (LRU sencillo)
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

const buckets = new Map(); // ip -> {tokens, ts}
function rateOk(ip) {
  const now = Date.now();
  const b = buckets.get(ip) || { tokens: RATE_PER_MIN, ts: now };
  b.tokens = Math.min(RATE_PER_MIN, b.tokens + ((now - b.ts) / 60000) * RATE_PER_MIN);
  b.ts = now;
  if (b.tokens < 1) {
    buckets.set(ip, b);
    return false;
  }
  b.tokens -= 1;
  buckets.set(ip, b);
  return true;
}

function safeEqual(a, b) {
  const ab = Buffer.from(a);
  const bb = Buffer.from(b);
  return ab.length === bb.length && crypto.timingSafeEqual(ab, bb);
}

function auth(req, res, next) {
  const h = req.get("authorization") || "";
  const tok = h.startsWith("Bearer ") ? h.slice(7).trim() : "";
  if (!tok || !safeEqual(tok, TOKEN)) return res.status(401).json({ error: "token inválido" });
  next();
}

// ---------- prompt ----------

const SYSTEM = `Eres un experto que resuelve exámenes tipo test (selección múltiple) de cualquier materia e idioma.
Recibes las líneas de texto que un móvil ha leído con OCR de una hoja o pantalla, numeradas como [n].
El OCR puede tener errores, líneas partidas o cortadas, y puede haber varias preguntas a la vez.

Tu tarea:
1. Localiza cada pregunta tipo test COMPLETA (enunciado + al menos 2 opciones visibles).
   Ignora preguntas cortadas a las que les falten las opciones, y texto que no sea una pregunta.
2. Para cada una, razona brevemente y elige la opción correcta.
3. Devuelve con la herramienta "responder":
   - question_line: índice [n] de la primera línea del enunciado.
   - answer_line: índice [n] de la línea donde EMPIEZA la opción correcta (la que contiene su letra/número o su primera palabra).
   - label: la letra o número de esa opción tal como aparece (p. ej. "b", "C", "3"); "" si las opciones no tienen etiqueta.
   - answer: texto de la opción correcta (corrigiendo errores evidentes de OCR).
   - question: enunciado resumido en una línea.
   - confidence: tu confianza de 0 a 1.
   Si hay una imagen adjunta, úsala para entender mejor la pregunta, pero los índices siempre se refieren a las líneas numeradas.
Si no hay ninguna pregunta completa, devuelve items vacío.`;

const TOOL = {
  name: "responder",
  description: "Devuelve las respuestas correctas de las preguntas tipo test detectadas.",
  input_schema: {
    type: "object",
    properties: {
      items: {
        type: "array",
        items: {
          type: "object",
          properties: {
            question_line: { type: "integer" },
            answer_line: { type: "integer" },
            label: { type: "string" },
            answer: { type: "string" },
            question: { type: "string" },
            confidence: { type: "number" },
          },
          required: ["question_line", "answer_line", "label", "answer", "question", "confidence"],
        },
      },
    },
    required: ["items"],
  },
};

async function solve(lines, imageB64) {
  const numbered = lines.map((t, i) => `[${i}] ${t}`).join("\n");
  const content = [];
  if (imageB64) {
    content.push({ type: "image", source: { type: "base64", media_type: "image/jpeg", data: imageB64 } });
  }
  content.push({ type: "text", text: `Líneas OCR:\n${numbered}` });

  const msg = await anthropic.messages.create({
    model: MODEL,
    max_tokens: 1500,
    system: SYSTEM,
    tools: [TOOL],
    tool_choice: { type: "tool", name: "responder" },
    messages: [{ role: "user", content }],
  });

  const block = msg.content.find((b) => b.type === "tool_use");
  const raw = Array.isArray(block?.input?.items) ? block.input.items : [];
  const n = lines.length;
  const items = raw
    .filter(
      (it) =>
        Number.isInteger(it.answer_line) &&
        it.answer_line >= 0 &&
        it.answer_line < n &&
        Number.isInteger(it.question_line) &&
        it.question_line >= 0 &&
        it.question_line < n
    )
    .map((it) => ({
      question_line: it.question_line,
      answer_line: it.answer_line,
      label: String(it.label ?? "").slice(0, 8),
      answer: String(it.answer ?? "").slice(0, 300),
      question: String(it.question ?? "").slice(0, 300),
      confidence: Math.max(0, Math.min(1, Number(it.confidence) || 0)),
    }));
  return { items, usage: msg.usage };
}

// ---------- rutas ----------

app.get(["/health", "/chivo/health"], (_req, res) => res.json({ ok: true, model: MODEL }));

// Comprueba la contraseña sin gastar llamadas a la IA (lo usa "Probar conexión" en la app)
app.get(["/api/ping", "/chivo/api/ping"], auth, (_req, res) => res.json({ ok: true, model: MODEL }));

app.post(["/api/solve", "/chivo/api/solve"], auth, async (req, res) => {
  const ip = req.ip || "?";
  if (!rateOk(ip)) return res.status(429).json({ error: "demasiadas peticiones" });

  const { lines, image } = req.body || {};
  if (!Array.isArray(lines) || lines.length === 0 || lines.length > MAX_LINES) {
    return res.status(400).json({ error: "lines debe ser una lista de 1 a " + MAX_LINES + " textos" });
  }
  const clean = lines.map((l) => String(l ?? "").replace(/\s+/g, " ").trim().slice(0, MAX_LINE_LEN));
  let img = null;
  if (typeof image === "string" && image.length > 0) {
    if (image.length > MAX_IMAGE_B64) return res.status(413).json({ error: "imagen demasiado grande" });
    img = image;
  }

  const key = crypto
    .createHash("sha256")
    .update(MODEL + "\n" + clean.join("\n").toLowerCase() + (img ? "\nimg" : ""))
    .digest("hex");
  const hit = cacheGet(key);
  if (hit) return res.json({ ...hit, cached: true, ms: 0 });

  const t0 = Date.now();
  try {
    const { items, usage } = await solve(clean, img);
    const out = { items };
    cacheSet(key, out);
    const ms = Date.now() - t0;
    console.log(
      `${new Date().toISOString()} ${ip} lineas=${clean.length} img=${!!img} items=${items.length} ` +
        `in=${usage?.input_tokens} out=${usage?.output_tokens} ${ms}ms`
    );
    res.json({ ...out, cached: false, ms });
  } catch (e) {
    console.error("Error llamando a Claude:", e?.status, e?.message);
    res.status(502).json({ error: "fallo consultando la IA" });
  }
});

app.listen(PORT, "0.0.0.0", () => console.log(`Chivo escuchando en :${PORT} con modelo ${MODEL}`));
