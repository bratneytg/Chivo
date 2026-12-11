// Chivo — modo Audio
// WebSocket /ws/audio: el móvil transcribe lo que oye y lo manda en vivo; el servidor analiza el problema o reto
// que se está describiendo y va devolviendo el servicio de AWS que mejor encaja, actualizándolo según se habla.

import { WebSocketServer } from "ws";

export const AUDIO_SYSTEM = `Eres un arquitecto de soluciones de AWS escuchando EN DIRECTO a alguien que describe un problema,
un reto o un caso de uso (una clase, una entrevista, una reunión, un enunciado leído en voz alta).
Recibes la transcripción automática de la voz: puede estar incompleta, cortada a mitad de frase, mezclar idiomas
(español, inglés, alemán) y tener errores de reconocimiento (p. ej. "lamda" = Lambda, "dinamo" = DynamoDB,
"ese tres" = S3, "cloud front" = CloudFront, "eks" = EKS). Interprétalos con sentido común.

Tu tarea: recomendar el servicio de AWS que MEJOR resuelve lo que se ha descrito hasta ahora.
- Extrae los requisitos: tipo de carga, escala, latencia, disponibilidad, coste, seguridad/cumplimiento,
  gestionado/serverless frente a control, datos (relacional, clave-valor, objetos, grafos, series, búsqueda),
  procesamiento (tiempo real, lotes, streaming), integración (colas, eventos), ML/IA, redes, migración.
- Elige UN servicio principal y explica en una o dos frases por qué encaja con ESOS requisitos.
- Da 1-3 alternativas con cuándo serían mejores (o por qué no aquí).
- Si encaja, propone una mini-arquitectura en una línea con flechas (API Gateway → Lambda → DynamoDB).
- Estabilidad: recibes tu recomendación anterior. Mantenla si la nueva información no la contradice; cámbiala
  solo si aparece un requisito que lo justifique, y en ese caso dilo en "change".
- Si aún hay muy poca información, da tu mejor hipótesis con confianza baja y di qué falta saber en "missing".
- Responde en español, conciso, sin relleno. Usa los nombres oficiales de los servicios de AWS.`;

export const AUDIO_TOOL = {
  name: "recomendar",
  description: "Devuelve el servicio de AWS recomendado para el problema descrito.",
  input_schema: {
    type: "object",
    properties: {
      analysis: { type: "string", description: "Razonamiento breve: requisitos detectados y descarte de alternativas" },
      challenge: { type: "string", description: "El problema/reto entendido, en una frase" },
      requirements: { type: "array", items: { type: "string" }, description: "Requisitos clave, 2-6 palabras cada uno" },
      service: { type: "string", description: "Servicio principal recomendado (nombre oficial)" },
      category: { type: "string", description: "Categoría: cómputo, base de datos, almacenamiento, integración, analítica, IA/ML, redes, seguridad…" },
      why: { type: "string", description: "Por qué encaja, 1-2 frases" },
      alternatives: {
        type: "array",
        items: {
          type: "object",
          properties: {
            service: { type: "string" },
            note: { type: "string", description: "Cuándo sería mejor o por qué no aquí" },
          },
          required: ["service", "note"],
        },
      },
      architecture: { type: "string", description: "Mini-arquitectura en una línea con flechas, o vacío" },
      tip: { type: "string", description: "Consejo práctico o trampa típica de examen, opcional" },
      missing: { type: "string", description: "Qué información falta para estar seguro, o vacío" },
      change: { type: "string", description: "Si cambias la recomendación anterior, por qué; si no, vacío" },
      confidence: { type: "number" },
    },
    required: ["analysis", "challenge", "requirements", "service", "why", "alternatives", "confidence"],
  },
};

const s = (v, n) => String(v ?? "").trim().slice(0, n);

export function normalizeRecommendation(r) {
  if (!r || !s(r.service, 1)) return null;
  return {
    challenge: s(r.challenge, 240),
    requirements: (Array.isArray(r.requirements) ? r.requirements : []).map((x) => s(x, 60)).filter(Boolean).slice(0, 8),
    service: s(r.service, 80),
    category: s(r.category, 40),
    why: s(r.why, 400),
    alternatives: (Array.isArray(r.alternatives) ? r.alternatives : [])
      .filter((a) => a && s(a.service, 1))
      .slice(0, 3)
      .map((a) => ({ service: s(a.service, 80), note: s(a.note, 240) })),
    architecture: s(r.architecture, 240),
    tip: s(r.tip, 300),
    missing: s(r.missing, 240),
    change: s(r.change, 240),
    confidence: Math.max(0, Math.min(1, Number(r.confidence) || 0)),
  };
}

const MAX_TRANSCRIPT = 8000; // caracteres de contexto que se mandan a Claude
const MIN_WORDS = 5;
const words = (t) => (t.match(/\S+/g) || []).length;

/**
 * Engancha el WebSocket al servidor HTTP.
 * Mensajes del móvil:  {type:"sync", finals:[...], partial, precise} · {type:"final", text} ·
 *                      {type:"partial", text} · {type:"reset"} · {type:"analyze"}
 * Mensajes al móvil:   {type:"hello"} · {type:"status", analyzing} · {type:"recommendation", data, model, ms} ·
 *                      {type:"error", error}
 */
export function attachAudio(server, { isAuthorized, callClaude, explainError, modelOf }) {
  const wss = new WebSocketServer({ noServer: true, maxPayload: 256 * 1024 });

  server.on("upgrade", (req, socket, head) => {
    const url = new URL(req.url, "http://x");
    if (url.pathname !== "/ws/audio" && url.pathname !== "/chivo/ws/audio") {
      socket.write("HTTP/1.1 404 Not Found\r\n\r\n");
      return socket.destroy();
    }
    const h = req.headers.authorization || "";
    const tok = h.startsWith("Bearer ") ? h.slice(7).trim() : url.searchParams.get("token") || "";
    if (!isAuthorized(tok)) {
      socket.write("HTTP/1.1 401 Unauthorized\r\n\r\n");
      return socket.destroy();
    }
    wss.handleUpgrade(req, socket, head, (ws) => session(ws, req));
  });

  function session(ws, req) {
    const ip = req.socket.remoteAddress;
    const st = {
      finals: [],
      partial: "",
      precise: false,
      last: null, // última recomendación (para que sea estable)
      lastWords: 0,
      lastFinals: 0,
      running: false,
      dirty: false,
      timer: null,
      lastRunAt: 0,
      gen: 0, // se incrementa con "reset" para descartar respuestas viejas
    };
    const send = (o) => ws.readyState === 1 && ws.send(JSON.stringify(o));
    const transcript = () => [...st.finals, st.partial].filter(Boolean).join(" ").replace(/\s+/g, " ").trim();

    function schedule(isFinal, force = false) {
      clearTimeout(st.timer);
      const now = Date.now();
      // tras una frase completa se analiza enseguida; si la persona habla sin pausas, como mucho cada ~4 s
      const delay = force ? 0 : isFinal ? 700 : now - st.lastRunAt > 4000 ? 300 : 2000;
      st.timer = setTimeout(run, delay);
    }

    async function run() {
      const text = transcript();
      const w = words(text);
      if (w < MIN_WORDS) return;
      const changed = w - st.lastWords >= 4 || st.finals.length > st.lastFinals || (st.forced && w !== st.lastWords);
      if (!changed && !st.forced) return;
      if (st.running) {
        st.dirty = true;
        return;
      }
      st.forced = false;
      st.running = true;
      st.lastRunAt = Date.now();
      st.lastWords = w;
      st.lastFinals = st.finals.length;
      const gen = st.gen;
      const tier = st.precise ? "precise" : "fast";
      send({ type: "status", analyzing: true });
      const t0 = Date.now();
      try {
        const prev = st.last ? `Tu recomendación anterior: ${st.last.service} — ${st.last.why}` : "Aún no has recomendado nada.";
        const msg = await callClaude(tier, {
          max_tokens: 1500,
          system: AUDIO_SYSTEM,
          tools: [AUDIO_TOOL],
          tool_choice: { type: "tool", name: "recomendar" },
          messages: [
            {
              role: "user",
              content: `${prev}\n\nTranscripción en directo (lo último es lo más reciente):\n"""${text.slice(-MAX_TRANSCRIPT)}"""`,
            },
          ],
        });
        if (gen !== st.gen) return; // se pulsó "nuevo problema" mientras tanto
        const block = msg.content.find((b) => b.type === "tool_use");
        const rec = normalizeRecommendation(block?.input);
        if (rec) {
          st.last = rec;
          const ms = Date.now() - t0;
          send({ type: "recommendation", data: rec, model: modelOf(tier), ms });
          console.log(
            `${new Date().toISOString()} ${ip} audio ${modelOf(tier)} palabras=${w} → ${rec.service} ` +
              `in=${msg.usage?.input_tokens} out=${msg.usage?.output_tokens} ${ms}ms`
          );
        }
      } catch (e) {
        const why = explainError(e, tier);
        console.error("Audio: error llamando a Claude:", e?.status, e?.message, "→", why);
        send({ type: "error", error: why });
      } finally {
        st.running = false;
        send({ type: "status", analyzing: false });
        if (st.dirty) {
          st.dirty = false;
          schedule(true);
        }
      }
    }

    send({ type: "hello", service: "chivo", model: modelOf("fast") });

    ws.on("message", (raw) => {
      let m;
      try {
        m = JSON.parse(raw.toString());
      } catch {
        return;
      }
      switch (m.type) {
        case "sync":
          st.finals = (Array.isArray(m.finals) ? m.finals : []).map((x) => s(x, 2000)).filter(Boolean).slice(-200);
          st.partial = s(m.partial, 2000);
          st.precise = !!m.precise;
          schedule(true);
          break;
        case "final":
          if (s(m.text, 1)) st.finals.push(s(m.text, 2000));
          if (st.finals.length > 200) st.finals.splice(0, st.finals.length - 200);
          st.partial = "";
          schedule(true);
          break;
        case "partial":
          st.partial = s(m.text, 2000);
          schedule(false);
          break;
        case "analyze": // botón "Analizar ya"
          st.forced = true;
          schedule(true, true);
          break;
        case "settings":
          st.precise = !!m.precise;
          break;
        case "reset":
          clearTimeout(st.timer);
          Object.assign(st, { finals: [], partial: "", last: null, lastWords: 0, lastFinals: 0, dirty: false, forced: false });
          st.gen++;
          break;
      }
    });

    // keepalive: Funnel y algunos móviles cortan conexiones inactivas
    const ping = setInterval(() => ws.readyState === 1 && ws.ping(), 20000);
    ws.on("close", () => {
      clearInterval(ping);
      clearTimeout(st.timer);
    });
    ws.on("error", () => {});
  }
}
