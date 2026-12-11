# Chivo

App Android de **entrenamiento para exámenes de certificación de AWS**: lee con la cámara la pregunta de un examen
de práctica y marca en directo la respuesta, con una explicación corta para estudiar.

Tipos de pregunta de AWS que entiende:

| Tipo | Ejemplo | Cómo se marca |
|---|---|---|
| Respuesta única | 4 opciones, una correcta | Verde `✓ B` |
| Respuesta múltiple | "Choose TWO / Select THREE" | Verde en cada una de las N correctas |
| Ordenar | "Select the correct order of steps" | Azul con el número de posición `1` `2` `3` |
| Emparejar | "Match each service to…" | Ámbar con la pareja `→ Object storage` |
| Verdadero / Falso | Una afirmación, o varias ("Statement · Yes · No") | Verde `✓ VERDADERO` / rojo `✗ FALSO` en cada afirmación, y verde en la opción a pulsar si se ve |
| Case study | Varias preguntas sobre un escenario | Cada pregunta según su tipo |

Las opciones largas que ocupan varias líneas se marcan enteras. Se resuelve siempre la pregunta que está en el
**centro de la cámara** (punto blanco) y en pantalla solo queda la última respuesta.

- **El móvil** lee el texto con OCR (ML Kit, sin internet), detecta cuándo hay una pregunta tipo test nueva y estable, y solo entonces la envía al servidor.
- **El servidor** (`server/`) recibe las líneas de texto (y opcionalmente una foto), le pregunta a Claude cuál es la opción correcta de cada pregunta visible y devuelve la línea exacta que hay que marcar.
- Las respuestas ya resueltas se quedan marcadas y **siguen a la cámara**: puedes ir bajando por la hoja y cada pregunta nueva se resuelve sola. Solo se marca una respuesta si su enunciado también está a la vista.

```
cámara ──OCR en el móvil──► ¿pregunta nueva? ──► servidor Chivo ──► Claude
   ▲                                                    │
   └──────── marca verde sobre la opción correcta ◄─────┘
```

## Modo Audio

Arriba en la app eliges **Cámara** o **Audio**. En el modo Audio el móvil escucha sin parar a quien describe un problema
o reto (una clase, una entrevista, un enunciado leído en voz alta) y te recomienda **en directo** el servicio de AWS que
mejor encaja, con por qué, alternativas, una mini-arquitectura (`API Gateway → Lambda → DynamoDB`) y qué falta saber.
La recomendación se mantiene estable y solo cambia si aparece un requisito que lo justifique.

```
micrófono ──voz a texto en el móvil──► WebSocket /ws/audio ──► servidor ──► Claude
                                             ◄── recomendación en directo ──┘
```

- La voz se pasa a texto con el reconocimiento de voz de Android (el de Google); se reinicia solo tras cada pausa.
- Idiomas de escucha: ES, EN y DE.
- El servidor agrupa lo que se va diciendo y analiza al terminar cada frase, o como mucho cada ~4 s si se habla sin
  pausas, así no se gasta una llamada por palabra. **Analizar** fuerza el análisis; **↺** empieza un problema nuevo.
- Si se corta la conexión, la app reconecta sola y vuelve a mandar todo lo escuchado.

## 1. Servidor (Docker)

En tu servidor:

```bash
git clone https://github.com/bratneytg/Chivo.git
cd Chivo/server
cp .env.example .env
nano .env        # pon tu ANTHROPIC_API_KEY (la contraseña por defecto es houseboys)
docker compose up -d --build
curl http://localhost:8795/health
```

Escucha en el puerto **8795**. Para usarlo fuera de casa con Tailscale Funnel (sin abrir puertos del router):

```bash
sudo tailscale funnel --bg --https=10000 http://127.0.0.1:8795
# URL para la app: https://<tu-maquina>.<tu-red>.ts.net:10000
```

En casa también vale `http://<IP-local-del-servidor>:8795`.

Variables de `.env`:

| Variable | Qué es |
|---|---|
| `ANTHROPIC_API_KEY` | Tu clave de la API de Anthropic |
| `CHIVO_TOKEN` | Contraseña de la app (por defecto `houseboys`, ya viene puesta en la app) |
| `CHIVO_MODEL` | Modelo del live: `claude-sonnet-5-5` (si no está en tu cuenta prueba `claude-sonnet-4-5` y `claude-haiku-5-5`). `claude-haiku-5-5` es más barato pero falla más |
| `CHIVO_MODEL_PRECISE` | Modelo del "Modo preciso" de la app: `claude-opus-5-5` (si no, `claude-opus-4-5` y `claude-sonnet-5-5`) |
| `CHIVO_RATE_PER_MIN` | Peticiones máximas por minuto e IP (60 por defecto) |

Actualizar: `git pull && docker compose up -d --build`.

### API

- `GET /health` → `{ ok, model }`
- `GET /api/ping` (con token) → comprueba contraseña, clave, saldo y modelo de Claude (gasta 1 token)
- `WS /ws/audio` (con `Authorization: Bearer <CHIVO_TOKEN>` o `?token=`): modo Audio.
  El móvil manda `{type:"final"|"partial", text}`, `{type:"sync", finals, partial, precise}`, `{type:"analyze"}` y
  `{type:"reset"}`; el servidor responde `{type:"recommendation", data:{service, why, alternatives, architecture, …}}`,
  `{type:"status", analyzing}` y `{type:"error", error}`.
- `POST /api/solve` con `Authorization: Bearer <CHIVO_TOKEN>`
  ```json
  { "lines": ["1. ¿Capital de Francia?", "a) Madrid", "b) París"], "image": "<jpeg base64 opcional>" }
  ```
  →
  ```json
  { "items": [{ "question_line": 0, "answer_line": 2, "label": "b", "answer": "París", "question": "Capital de Francia", "confidence": 0.98 }] }
  ```
  Las respuestas se guardan en caché en memoria: la misma pregunta no se paga dos veces.

## 2. App Android

Cada cambio en `android/` compila el APK automáticamente con GitHub Actions y lo publica en
**Releases → apk-latest → Chivo.apk**. Descárgalo desde el móvil e instálalo (permite "instalar apps desconocidas").
Todas las versiones van firmadas con la misma clave, así que se instalan encima de la anterior.

Para compilar en tu PC: abre la carpeta `android/` en Android Studio, o `cd android && ./gradlew assembleDebug`.

### Uso

1. Primera vez: en **Ajustes** pon la URL del servidor (la contraseña `houseboys` ya viene puesta) → **Probar conexión** → **Guardar**.
2. Apunta a la pregunta con el enunciado y las opciones dentro de la imagen.
3. Con **Auto** activado, en cuanto la imagen está quieta y hay una pregunta nueva se resuelve sola; la opción correcta aparece marcada en verde y abajo ves la letra, el texto y la confianza.
4. **Escanear** fuerza el envío de lo que se ve ahora; la papelera borra las respuestas guardadas; arriba tienes la linterna.
5. Activa **Enviar también la imagen** en Ajustes si las preguntas tienen fórmulas, gráficos o dibujos.

## Si algo falla

En la app, **Ajustes → Probar conexión** te dice el motivo exacto. En el servidor:

```bash
docker ps                 # ¿está "chivo" en marcha (Up)?
docker logs chivo         # al arrancar escribe "✓ Claude OK" o el motivo del fallo
curl http://localhost:8795/health
sudo tailscale funnel status   # debe apuntar a http://127.0.0.1:8795
```

| Mensaje | Solución |
|---|---|
| El servidor no responde (502) | El contenedor no está arrancado o Funnel apunta a otro puerto |
| Falta ANTHROPIC_API_KEY | Ponla en `server/.env` y `docker compose up -d --build` |
| La ANTHROPIC_API_KEY no es válida | Copia de nuevo la clave de console.anthropic.com, sin espacios ni comillas |
| No tiene saldo | Añade crédito en console.anthropic.com → Billing |
