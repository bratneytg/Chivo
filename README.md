# Chivo

App Android que lee preguntas tipo test con la cámara y marca en verde la opción correcta, en directo.

- **El móvil** lee el texto con OCR (ML Kit, sin internet), detecta cuándo hay una pregunta tipo test nueva y estable, y solo entonces la envía al servidor.
- **El servidor** (`server/`) recibe las líneas de texto (y opcionalmente una foto), le pregunta a Claude cuál es la opción correcta de cada pregunta visible y devuelve la línea exacta que hay que marcar.
- Las respuestas ya resueltas se quedan marcadas y **siguen a la cámara**: puedes ir bajando por la hoja y cada pregunta nueva se resuelve sola. Solo se marca una respuesta si su enunciado también está a la vista.

```
cámara ──OCR en el móvil──► ¿pregunta nueva? ──► servidor Chivo ──► Claude
   ▲                                                    │
   └──────── marca verde sobre la opción correcta ◄─────┘
```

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
| `CHIVO_MODEL` | `claude-haiku-5-5` (barato y rápido). Si falla en preguntas difíciles, prueba `claude-sonnet-5-5` |
| `CHIVO_RATE_PER_MIN` | Peticiones máximas por minuto e IP (40 por defecto) |

Actualizar: `git pull && docker compose up -d --build`.

### API

- `GET /health` → `{ ok, model }`
- `GET /api/ping` (con token) → comprueba la contraseña sin gastar IA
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
