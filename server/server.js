// Chivo — servidor
// Recibe las líneas de texto que el móvil ha leído con OCR (y opcionalmente una foto),
// pide a Claude que identifique las preguntas tipo test y devuelve, para cada una,
// el índice de la línea donde empieza la opción correcta.

import express from "express";
import crypto from "node:crypto";
import Anthropic from "@anthropic-ai/sdk";

const PORT = Number(process.env.PORT || 8795);
const TOKEN = process.env.CHIVO_TOKEN || "houseboys";
// Si el primer modelo no existe en tu cuenta, se prueba automáticamente el siguiente
const MODELS = [...new Set([process.env.CHIVO_MODEL, "claude-haiku-5-5", "claude-haiku-4-5", "claude-sonnet-4-5"].filter(Boolean))];
let modelIdx = 0;
const currentModel = () => MODELS[modelIdx];
const MAX_LINES = 220;
const MAX_LINE_LEN = 400;
const MAX_IMAGE_B64 = 3_000_000; // ~2,2 MB de JPEG
const CACHE_MAX = 1000;
const RATE_PER_MIN = Number(process.env.CHIVO_RATE_PER_MIN || 40);

const API_KEY = (process.env.ANTHROPIC_API_KEY || "").trim();
// No se cierra si falta la clave: así la app puede mostrar el motivo en vez de un 502 sin explicación
const anthropic = API_KEY ? new Anthropic({ apiKey: API_KEY, maxRetries: 2 }) : null;

/** Traduce los errores de la API de Claude a un mensaje claro para la app. */
function explainError(e) {
  if (!anthropic) return "Falta ANTHROPIC_API_KEY en el .env del servidor";
  const status = e?.status;
  const text = String(e?.error?.error?.message || e?.message || "");
  if (status === 401) return "La ANTHROPIC_API_KEY del servidor no es válida";
  if (status === 403) return "La clave de Anthropic no tiene permiso para usar la API";
  if (status === 400 && /credit|balance|billing/i.test(text)) return "Tu cuenta de Anthropic no tiene saldo (console.anthropic.com → Billing)";
  if (status === 404) return "El modelo " + currentModel() + " no está disponible en tu cuenta";
  if (status === 429) return "Límite de la API de Anthropic alcanzado, espera un poco";
  if (status === 529 || status === 503) return "La API de Claude está saturada, prueba en unos segundos";
  if (!status) return "El servidor no puede conectar con api.anthropic.com (" + (e?.cause?.code || e?.code || text || "sin red") + ")";
  return "Error de la API de Claude " + status + ": " + text.slice(0, 160);
}

/** Llama a Claude; si el modelo no existe (404) prueba el siguiente de la lista. */
async function callClaude(params) {
  if (!anthropic) throw new Error("sin clave");
  for (;;) {
    try {
      return await anthropic.messages.create({ ...params, model: currentModel() });
    } catch (e) {
      if (e?.status === 404 && modelIdx < MODELS.length - 1) {
        console.warn(`Modelo ${currentModel()} no disponible, pruebo ${MODELS[modelIdx + 1]}`);
        modelIdx++;
        continue;
      }
      throw e;
    }
  }
}

/** Comprobación barata (1 token) de que la clave, el saldo y el modelo funcionan. */
let lastCheck = { at: 0, error: null };
async function checkClaude(force = false) {
  if (!force && Date.now() - lastCheck.at < 60_000) return lastCheck.error;
  let error = null;
  try {
    await callClaude({ max_tokens: 1, messages: [{ role: "user", content: "ok" }] });
  } catch (e) {
    error = explainError(e);
  }
  lastCheck = { at: Date.now(), error };
  return error;
}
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
1. Localiza cada pregunta tipo test que tenga al menos 2 opciones visibles, aunque el enunciado
   esté algo cortado o el OCR tenga errores: si se entiende lo suficiente, respóndela.
   Las opciones pueden ir con letras, números, casillas o sin marca (una opción por línea).
   Ignora solo el texto que claramente no sea una pregunta tipo test.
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

  const msg = await callClaude({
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

app.get(["/health", "/chivo/health"], (_req, res) =>
  res.json({ ok: true, model: currentModel(), apiKey: !!anthropic })
);

// Comprueba la contraseña sin gastar llamadas a la IA (lo usa "Probar conexión" en la app)
app.get(["/api/ping", "/chivo/api/ping"], auth, async (_req, res) => {
  const error = await checkClaude(true);
  res.json({ ok: !error, model: currentModel(), error });
});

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
    .update(currentModel() + "\n" + clean.join("\n").toLowerCase() + (img ? "\nimg" : ""))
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
    const why = explainError(e);
    console.error("Error llamando a Claude:", e?.status, e?.message, "→", why);
    res.status(502).json({ error: why });
  }
});

app.listen(PORT, "0.0.0.0", async () => {
  console.log(`Chivo escuchando en :${PORT}`);
  const error = await checkClaude(true);
  console.log(error ? `⚠ Claude NO funciona: ${error}` : `✓ Claude OK con el modelo ${currentModel()}`);
});
