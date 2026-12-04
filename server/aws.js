// Chivo — conocimiento específico de los exámenes de certificación de AWS:
// prompt, formato de respuesta y validación de lo que devuelve Claude.

export const SYSTEM = `Eres un instructor experto en las certificaciones de AWS (Cloud Practitioner, AI Practitioner,
Solutions Architect Associate/Professional, Developer, SysOps/CloudOps, Data Engineer, ML Engineer, DevOps Pro,
Security, Advanced Networking, Machine Learning Specialty). Ayudas a un alumno a entrenar con exámenes de práctica.

Recibes las líneas de texto que un móvil ha leído con OCR de una pantalla o papel, numeradas como [n]. El OCR puede
tener errores, juntar o partir líneas, y leer los botones de radio/casillas como "O", "o", "0", "□" o nada.
Puede haber texto de la interfaz (temporizador, "Next", "Mark for review", número de pregunta…): ignóralo.

TIPOS DE PREGUNTA DE AWS (detecta cuál es):
- "single": respuesta única, normalmente 4 opciones (A-D). Una sola correcta.
- "multiple": respuesta múltiple, 5 o más opciones y el enunciado dice "Choose TWO/THREE", "Select TWO",
  "(Select THREE.)", "Elija DOS", "Seleccione TRES"… Devuelve EXACTAMENTE ese número de respuestas.
- "ordering": ordenar pasos ("Select the correct order", "Ordene los pasos"). Devuelve TODOS los pasos con su posición.
- "matching": emparejar elementos con categorías/descripciones ("Match each…", "Relacione…"). Devuelve cada
  elemento con la categoría que le corresponde.
- "truefalse": verdadero/falso (también Sí/No, True/False, Yes/No). Puede ser UNA afirmación con las opciones
  "Verdadero"/"Falso", o VARIAS afirmaciones que hay que marcar cada una (tabla "Statement | Yes | No").
  Devuelve una respuesta por afirmación: sus líneas, verdict (true/false), label con la palabra que usa la pregunta
  para esa respuesta ("Verdadero", "Falso", "Yes", "No", "True"…) y, si se ve la opción a pulsar para ESA afirmación,
  option_line con su línea. Una afirmación es falsa si CUALQUIER parte de ella es incorrecta (cuidado con
  "always", "never", "only", "all", "siempre", "nunca", "solo"), con límites o cifras erróneas, o con un servicio
  que no hace lo que dice.
- Las preguntas de "case study" son varias preguntas sobre un mismo escenario: trata cada pregunta según su tipo.

CÓMO RAZONAR (como en el examen real):
- Fíjate en los calificadores: MOST cost-effective, LEAST operational overhead, MOST secure, highly available,
  fault tolerant, minimal changes, fastest, durable, scalable. La respuesta correcta es la que cumple ESE criterio.
- "LEAST operational overhead" → servicios gestionados/serverless (Lambda, Fargate, DynamoDB, Aurora Serverless,
  S3, SQS/SNS/EventBridge, Step Functions) antes que EC2 gestionado a mano.
- "MOST cost-effective" → la opción más barata que cumple TODOS los requisitos (Spot/Savings Plans, S3 IA/Glacier,
  lifecycle policies, sin sobredimensionar).
- Alta disponibilidad → Multi-AZ, Auto Scaling, ELB; recuperación ante desastres → RPO/RTO (backup & restore,
  pilot light, warm standby, multi-site); globalidad → CloudFront, Global Accelerator, Route 53, Global Tables.
- Seguridad → mínimo privilegio, roles de IAM (no claves en código), KMS, Secrets Manager, SCPs, GuardDuty, etc.
- Aplica el AWS Well-Architected Framework y el modelo de responsabilidad compartida.
- Descarta opciones con servicios inventados, que no cumplen algún requisito o que añaden trabajo innecesario.
- ANTES de decidir, rellena "analysis": requisitos y calificador de la pregunta, y por qué cae cada opción descartada.
  Sé breve pero no te saltes ninguna opción. Después elige. No cambies de opinión sin motivo.

LÍNEAS:
- question_line: índice de la primera línea del enunciado (no del número de pregunta ni de la interfaz).
- Para cada respuesta, start_line y end_line: primera y última línea [n] que ocupa esa opción (las opciones largas
  ocupan varias líneas). Si la opción ocupa una sola línea, start_line = end_line.
- label: la letra/número tal como aparece ("A", "b", "3"); si no hay, pon la letra según su posición (A, B, C…).

FOCO: si se indica una línea de foco, responde SOLO a la pregunta que contiene esa línea o la más cercana a ella.
Si no hay foco, responde a la pregunta más completa visible. Devuelve como mucho UNA pregunta.
Si no hay ninguna pregunta con al menos 2 opciones visibles, devuelve items vacío.

EXPLICACIÓN (si se pide): en español, 1-3 frases: por qué es correcta y por qué fallan las demás, con el concepto
clave de AWS. Sin relleno.`;

export const TOOL = {
  name: "responder",
  description: "Devuelve la respuesta de la pregunta de examen de AWS detectada.",
  input_schema: {
    type: "object",
    properties: {
      items: {
        type: "array",
        maxItems: 1,
        items: {
          type: "object",
          properties: {
            analysis: {
              type: "string",
              description: "Razonamiento breve ANTES de responder: requisitos, calificador y descarte de cada opción",
            },
            type: { type: "string", enum: ["single", "multiple", "ordering", "matching", "truefalse"] },
            question_line: { type: "integer" },
            question: { type: "string", description: "Enunciado resumido en una línea, en el idioma original" },
            select: { type: "integer", description: "Número de respuestas que pide (1 en single)" },
            answers: {
              type: "array",
              items: {
                type: "object",
                properties: {
                  start_line: { type: "integer" },
                  end_line: { type: "integer" },
                  label: { type: "string" },
                  text: { type: "string", description: "Texto de la opción corrigiendo errores de OCR" },
                  order: { type: "integer", description: "Solo en ordering: posición 1..n" },
                  match: { type: "string", description: "Solo en matching: categoría/descripción emparejada" },
                  verdict: { type: "boolean", description: "Solo en truefalse: true si la afirmación es verdadera" },
                  option_line: { type: "integer", description: "Solo en truefalse: línea de la opción a pulsar, si se ve" },
                },
                required: ["start_line", "end_line", "label", "text"],
              },
            },
            explanation: { type: "string" },
            topic: { type: "string", description: "Servicio o concepto clave, p. ej. 'S3 Lifecycle', 'Aurora Multi-AZ'" },
            confidence: { type: "number" },
          },
          required: ["analysis", "type", "question_line", "question", "select", "answers", "confidence"],
        },
      },
    },
    required: ["items"],
  },
};

export function buildUserText(lines, focus, explain) {
  const numbered = lines.map((t, i) => `[${i}] ${t}`).join("\n");
  const focusTxt = Number.isInteger(focus) && focus >= 0 && focus < lines.length
    ? `Línea de foco: [${focus}] (la del centro de la cámara).`
    : "Sin línea de foco.";
  return `${focusTxt}\nExplicación: ${explain ? "sí" : "no (deja explanation vacío)"}.\n\nLíneas OCR:\n${numbered}`;
}

const TYPES = new Set(["single", "multiple", "ordering", "matching", "truefalse"]);
const clampStr = (v, n) => String(v ?? "").slice(0, n);

/** Valida y limpia lo que devuelve el modelo: índices dentro de rango, cantidades coherentes. */
export function normalizeItems(raw, nLines) {
  if (!Array.isArray(raw)) return [];
  const inRange = (i) => Number.isInteger(i) && i >= 0 && i < nLines;
  const out = [];
  for (const it of raw.slice(0, 1)) {
    if (!it || !inRange(it.question_line)) continue;
    const type = TYPES.has(it.type) ? it.type : "single";
    let answers = (Array.isArray(it.answers) ? it.answers : [])
      .filter((a) => a && inRange(a.start_line))
      .map((a) => {
        const end = inRange(a.end_line) && a.end_line >= a.start_line ? Math.min(a.end_line, a.start_line + 6) : a.start_line;
        const r = {
          start_line: a.start_line,
          end_line: end,
          label: clampStr(a.label, 8).trim(),
          text: clampStr(a.text, 300).trim(),
        };
        if (type === "ordering" && Number.isInteger(a.order)) r.order = a.order;
        if (type === "matching" && a.match) r.match = clampStr(a.match, 80).trim();
        if (type === "truefalse") {
          r.verdict = a.verdict === true || /^(true|verdadero|s[ií]|yes|v)$/i.test(String(a.verdict ?? a.label ?? ""));
          if (!r.label) r.label = r.verdict ? "Verdadero" : "Falso";
          if (inRange(a.option_line)) r.option_line = a.option_line;
        }
        return r;
      });
    // sin duplicados de línea
    const seen = new Set();
    answers = answers.filter((a) => !seen.has(a.start_line) && seen.add(a.start_line));
    if (answers.length === 0) continue;

    let select = Number.isInteger(it.select) && it.select > 0 ? it.select : 1;
    if (type === "single") {
      select = 1;
      answers = answers.slice(0, 1);
    } else if (type === "multiple") {
      select = Math.max(2, Math.min(select, 5));
      answers = answers.slice(0, select);
    } else if (type === "ordering") {
      answers.sort((a, b) => (a.order ?? 99) - (b.order ?? 99));
      answers.forEach((a, i) => (a.order = i + 1));
      select = answers.length;
    } else {
      // matching y truefalse: una respuesta por elemento/afirmación
      select = answers.length;
    }
    out.push({
      type,
      question_line: it.question_line,
      question: clampStr(it.question, 300),
      select,
      answers,
      explanation: clampStr(it.explanation, 700),
      topic: clampStr(it.topic, 80),
      confidence: Math.max(0, Math.min(1, Number(it.confidence) || 0)),
    });
  }
  return out;
}
