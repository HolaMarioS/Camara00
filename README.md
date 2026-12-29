# CamaraFull 1.0.0 — control local de tu cámara YI IoT (Android 7+)

Repositorio: https://github.com/HolaMarioS/Camara00

Aplicación Android nativa (Kotlin, **minSdk 24**, target 30) para controlar una cámara YI IoT tipo bombilla E27 **sin nube, sin cuenta y sin la app Yilio**. Habla directamente el protocolo local de la cámara: descubrimiento y transporte **PPPP** sobre UDP y protocolo de aplicación **TNP** (autenticación HMAC-SHA1, vídeo H.264/H.265, PTZ, luz, giro, seguimiento y telemetría). Expone además una **API HTTP local con API key** para que una futura app en la nube pueda consultar estado, obtener instantáneas y enviar órdenes.

El APK entregado es `CamaraFull-1.0.0.apk` (firma v1 + v2, iconos PNG, instalable en Android 7.0 API 24 en adelante).

> **Nota de compatibilidad:** el nombre visible de la app es **CamaraFull**, pero el `applicationId` interno se mantiene en `com.yilocal.control` para no romper actualizaciones ni datos guardados de versiones anteriores. `minSdk` sigue en 24 (Android 7) y `targetSdk` en 30.

## Descarga

- **Release oficial:** [CamaraFull 1.0.0](https://github.com/HolaMarioS/Camara00/releases/tag/v1.0.0)
- **APK firmado para Android 7+ (descarga directa):** [CamaraFull-1.0.0.apk](https://github.com/HolaMarioS/Camara00/releases/download/v1.0.0/CamaraFull-1.0.0.apk)
- **Última release:** https://github.com/HolaMarioS/Camara00/releases/latest

No hace falta clonar el repositorio ni compilar nada: descarga el APK, ábrelo en el Huawei P10 (Android 7) y sigue la sección de instalación.

---

## 1. Qué hace la app y por qué resuelve los bloqueos anteriores

Los informes de CamProbe demostraron que la cámara no tiene RTSP, ONVIF, HTTP ni HTTPS, y que no hay ningún puerto TCP abierto de la lista probada. Eso es normal: **las cámaras YI IoT no escuchan TCP para el vídeo**. Hablan PPPP/TNP por UDP:

| Función | Protocolo / puerto |
|---|---|
| Descubrimiento en la red local | `LanSearch` PPPP a **UDP 32108** (difusión y/o unicast a la IP de la cámara) |
| Sesión de datos | UDP al puerto efímero que la cámara devuelve en `PunchPkt` |
| Transporte fiable | `MSG_DRW` (0xD0) con secuencias de 16 bits por canal + `MSG_DRW_ACK` (0xD1) + `MSG_P2P_ALIVE` (0xE0/E1) |
| Canales | 0 = comandos · 1 = audio · 2 = vídeo I-frame · 3 = vídeo P-frame (4/5/6/7 para grabación) |
| Autenticación TNP | 40 bytes de cabecera con `nonce` de 15 caracteres y `Base64(HMAC-SHA1(clave, "user=xiaoyiuser&nonce="+nonce))[:15]` |
| Clave local | `lastP2pPwd` de **15 caracteres** guardada en la cámara (no es la contraseña de etiqueta de 8 dígitos) |
| Recuperación automática de la clave | FTP de mantenimiento en **TCP 21** (puerto que CamProbe no probó), lectura de `/etc/jffs2/yi_cfg.ini` y `/etc/jffs2/yi.conf` |

Los tres bloqueos que describiste se atacan así:

1. **“La app bloquea su ubicación”** — En Android 7 el sistema exige permiso de ubicación (y a veces Ubicación activada) para escanear y conectarse a redes WiFi. La app pide el permiso de forma explícita, explica por qué y ofrece abrir Ajustes si Ubicación está apagada, pero **no bloquea la conexión si se deniega**: sigue intentando con la red guardada. No usa ni envía la ubicación a ningún sitio.
2. **“Incluso con VPN y puertos separados”** — La app detecta la VPN y **enlaza cada socket de la cámara (UDP de descubrimiento/sesión y TCP de FTP) a la red WiFi concreta** mediante `Network.bindSocket()`. Así el tráfico de la cámara sale por la WiFi/AP de la cámara y no por la interfaz VPN ni por los datos móviles. En Android 7-9 se solicita además la red WiFi con `requestNetwork` para que el sistema no la abandone por “no tener Internet”. En Android 10+ se usa `WifiNetworkSpecifier`.
3. **“La aplicación oficial no se conecta”** — No depende de Yilio ni de sus servidores. Hace el proceso completo sola: permisos → WiFi de la cámara → descubrimiento UDP 32108 → FTP 21 para leer `lastP2pPwd` → autenticación TNP → petición de vídeo → decodificación → API local.

> La contraseña de etiqueta `12345678` se prueba como candidata, pero en firmware stock la clave que espera TNP suele ser el `lastP2pPwd` aleatorio de 15 caracteres. Por eso la app lo busca por FTP antes de autenticar y lo guarda si funciona.

---

## 2. Instalación en Android 7

1. Copia `CamaraFull-1.0.0.apk` al teléfono (USB, Bluetooth, etc.).
2. Ajustes → Seguridad → activa **“Fuentes desconocidas”** para el gestor de archivos.
3. Abre el APK e instala. El APK lleva **firma v1 (JAR) y v2**, `minSdk 24`, iconos PNG en todas las densidades y no usa librerías nativas externas.
4. Si el instalador de EMUI/Huawei se queda en “Instalando…”, instala por ADB para ver el error real:
   ```bash
   adb install -r CamaraFull-1.0.0.apk
   ```
   También ayuda borrar caché/datos de “Instalador de paquetes”, reiniciar y liberar espacio.
5. Al abrir la app, concede **Ubicación** cuando lo pida. Si Android 7 tiene Ubicación desactivada, la app mostrará un aviso con el botón “Abrir Ajustes”.

---

## 3. Uso en un solo toque

Los campos vienen precargados con los datos de tu cámara:

- IP local: `192.168.10.1`
- WiFi AP: `CAM_4SFH05250526`
- Contraseña AP/etiqueta: `12345678`
- ID: `A007N904DLWCTC250526` · SN `202506B` · MAC `38:77:07:89:12:4D`

Pulsa **“Conectar automáticamente”**. La app:

1. Pide permiso de Ubicación si falta y comprueba si Ubicación del sistema está activa.
2. Detecta VPN y se prepara para enlazar los sockets a la WiFi.
3. Se conecta al AP `CAM_4SFH05250526` con la contraseña indicada (Android 7-9 con `addNetwork`; Android 10+ con diálogo del sistema `WifiNetworkSpecifier`). Si ya estás conectado a esa WiFi, no hace nada.
4. Envía `LanSearch` a UDP 32108 (broadcast de la subred, 255.255.255.255 y unicast a la IP configurada) y recibe el `PunchPkt` con el UID real de la cámara.
5. En paralelo intenta FTP 21 con credenciales de mantenimiento habituales (`root` sin contraseña, `root/yunyi666`, `root/12345678`, etc.) para leer `lastP2pPwd`. Es **solo lectura**.
6. Hace `PunchPkt` → espera `P2P_RDY` → abre los canales PPPP.
7. Prueba claves candidatas en orden: claves recuperadas por FTP, clave guardada, clave escrita en Ajustes, contraseña de etiqueta, `12345678`. La primera que autentica se guarda.
8. Lee firmware (`0x1300`), información del dispositivo (`0x0330`), solicita vídeo (`0x2345`, HD por defecto) y empieza a decodificar con `MediaCodec` sobre `SurfaceView`.
9. Arranca la **API local** en `0.0.0.0:8080` (o el siguiente puerto libre) y un servicio en primer plano para que siga funcionando con la pantalla apagada.

En la pantalla tienes:

- **Vista en directo** con resolución, códec, fps y kbps.
- **Instantánea** (JPEG guardado en `Android/data/com.yilocal.control/files/Pictures/`).
- **HD / SD / Auto** (`0x1311` + reinicio de stream).
- **D-pad PTZ**: pulsa y suelta; cada pulsación mueve ~450 ms y envía siempre la parada (`0x4012` / `0x4013`).
- **Modo noche** IR / Color / Auto (`0x1380`); **LED** indicador (`0x4869`); **Girar 180°** (`0x131F`); **Seguimiento** (`0x400B`); **Reiniciar cámara** (`0x1309`).
- **Escanear WiFi** (lista SSIDs; requiere ubicación en Android 7-9) y **Escanear BLE** (anuncio `CAM_…`, servicio `0000a201-…`).
- **Diagnóstico**: UID PPPP, firmware, hardware, SD, p2pid, si se recuperó la clave por FTP, VPN, IP, y registro local.

---

## 4. API local con API key

La app genera una **API key aleatoria de 128 bits (32 hex)** en el primer arranque. Se muestra (oculta por defecto) en la tarjeta “API local”; se puede copiar o regenerar. La API solo existe mientras el servicio esté activo.

- URL base: `http://<IP-del-móvil>:8080` (la app muestra la IP actual; en modo AP suele ser `http://192.168.10.20:8080`).
- Autenticación: cabecera `X-API-Key: <clave>` **o** `Authorization: Bearer <clave>`.
- `GET /api/v1/health` es el único endpoint público (sirve para descubrir el servicio).
- Todo lo demás devuelve `401` sin clave correcta. Comparación en tiempo constante.
- HTTP en claro a propósito: es una API de red local. No la expongas a Internet sin VPN/relé.

### Endpoints

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/health` | Público. `{ok, service, version, connected}` |
| GET | `/api/v1/status` | Estado completo: conexión, cámara, vídeo (ancho, alto, fps, kbps), IPs, WiFi, VPN, puerto API |
| GET | `/api/v1/camera` | Datos de la cámara e información del dispositivo (sin secretos) |
| GET | `/api/v1/snapshot.jpg` | Última instantánea JPEG decodificada (503 si no hay vídeo) |
| GET | `/api/v1/stream.mjpg?fps=1` | Vídeo MJPEG multipart (1–4 fps; cada fotograma se decodifica bajo demanda) |
| GET | `/api/v1/logs?limit=80` | Últimas líneas del registro local |
| POST | `/api/v1/ptz` | `{"direction":"up|down|left|right|stop","duration_ms":250}` (50–500 ms) |
| POST | `/api/v1/light` | `{"mode":"ir|color|auto"}` |
| POST | `/api/v1/led` | `{"on":true}` (LED indicador) |
| POST | `/api/v1/rotation` | `{"enabled":true}` (giro 180°) |
| POST | `/api/v1/tracking` | `{"enabled":true}` (seguimiento por movimiento) |
| POST | `/api/v1/resolution` | `{"mode":"hd|sd|auto"}` |
| POST | `/api/v1/reboot` | Reinicia la cámara (se corta el vídeo unos segundos) |
| POST | `/api/v1/reconnect` | Fuerza una reconexión local |

### Ejemplos

```bash
IP=192.168.10.20
KEY=pega_aqui_tu_api_key

curl -s http://$IP:8080/api/v1/health

curl -s -H "X-API-Key: $KEY" http://$IP:8080/api/v1/status

curl -s -H "Authorization: Bearer $KEY" -o foto.jpg http://$IP:8080/api/v1/snapshot.jpg

curl -s -X POST -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"direction":"left","duration_ms":300}' http://$IP:8080/api/v1/ptz

curl -s -X POST -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"mode":"auto"}' http://$IP:8080/api/v1/light

# Ver el vídeo en VLC / navegador:
ffplay -headers "X-API-Key: $KEY" "http://$IP:8080/api/v1/stream.mjpg?fps=2"
```

También se incluye `api-cliente-ejemplo.py` (Python 3, sin dependencias) para probar la API desde un PC en la misma red:

```bash
export CAMARAFULL_API_KEY=pega_aqui_tu_api_key
python3 api-cliente-ejemplo.py --host 192.168.10.20 status
python3 api-cliente-ejemplo.py --host 192.168.10.20 snapshot foto.jpg
python3 api-cliente-ejemplo.py --host 192.168.10.20 ptz left 300
```

Respuesta de estado (ejemplo):

```json
{
  "ok": true,
  "state": "streaming",
  "connected": true,
  "message": "Vídeo en directo",
  "lastError": "",
  "uptimeSec": 42,
  "camera": {
    "ip": "192.168.10.1", "port": 45321,
    "uid": "TNPABC12...", "uidHex": "...",
    "firmware": "6.0.24.10_202401091113",
    "hardwareVersion": 253, "interfaceVersion": 4,
    "sdFreeMb": 12000, "sdTotalMb": 30500,
    "flipped": false, "dayNightMode": 2,
    "motionTracking": false, "ledOff": false
  },
  "video": {"width": 1280, "height": 720, "codec": "H.264", "fps": 15, "kbps": 420, "lastFrameAgeMs": 66, "resolution": "hd"},
  "api": {"port": 8080, "apiKeyRequired": true},
  "ips": ["192.168.10.20"],
  "network": {"vpnDetected": false, "wifiSsid": "CAM_4SFH05250526", "wifiIp": "192.168.10.20"}
}
```

---

## 5. Solución de problemas

| Síntoma | Causa probable y qué hacer |
|---|---|
| “No se encontró la cámara en la red” | Comprueba que el móvil está en la WiFi `CAM_4SFH05250526` (o en la misma red que la cámara). En Android 7 activa Ubicación. Si el AP tiene otra IP, escribe su IP o deja la difusión de subred. La cámara debe estar encendida y en modo AP o conectada a tu router. |
| “Clave del dispositivo rechazada” en todas las candidatas | El firmware stock genera un `lastP2pPwd` de 15 caracteres y lo rota si la cámara está conectada a la nube. La app lo busca por FTP 21; si el FTP está cerrado o tiene otra contraseña, abre la app oficial una vez (para que la cámara tenga clave válida) o escribe la clave de 15 caracteres en “CLAVE DEL DISPOSITIVO”. También puedes probar a conectar el móvil al AP y comprobar `ftp root@192.168.10.1` → `/etc/jffs2/yi_cfg.ini`. |
| El FTP no responde | Puede que el firmware no arranque BusyBox FTP en modo AP. La app sigue probando la contraseña de etiqueta y la clave guardada. No es obligatorio para conectar si ya tienes la clave. |
| “La cámara no confirmó P2P_RDY” | Otro cliente (app oficial) puede tener la sesión máxima ocupada. Cierra Yilio, reinicia la cámara y reintenta. |
| Se conecta pero no hay vídeo | La app reintenta `0x2345` cada 7 s. Revisa el registro: si el decodificador no soporta H.265, la cámara suele ofrecer H.264 en SD. Prueba “SD”. |
| WiFi no conecta en Android 7 | Verifica la contraseña del AP (la del QR de la etiqueta). Si el sistema muestra “WiFi sin Internet, ¿mantener?”, elige mantener; la app ya solicita la red internamente. |
| VPN activa | La app enlaza los sockets a la WiFi, pero si la VPN es de tipo “siempre activa” y bloquea todo, desactívala un momento o excluye la app. |
| La API no es accesible desde otro equipo | Otro equipo debe estar en la misma red que el móvil. En modo AP el PC debe conectarse al AP de la cámara, o usar el móvil como hotspot. La API escucha en `0.0.0.0:<puerto>`; comprueba que no haya firewall. |
| El instalador EMUI se queda colgado | Usa `adb install -r`; limpia el instalador de paquetes; desactiva “Verificar aplicaciones”; comprueba fecha/hora y espacio libre. |

El **registro local** de la app (tarjeta Diagnóstico) indica cada paso: WiFi, descubrimiento, FTP, clave aceptada/rechazada, firmware, primer fotograma, etc. La API `/api/v1/logs` devuelve las mismas líneas.

---

## 6. Limitaciones honestas

- **No se ha podido probar contra tu cámara física desde este entorno.** La app está compilada y verificada con pruebas automáticas (protocolo, transporte PPPP sobre UDP real en loopback, flujo completo del motor con una cámara simulada, servidor HTTP y arranque de la Activity en API 24). La prueba definitiva es instalarla en tu Android 7 y pulsar Conectar; el registro dirá exactamente en qué paso está.
- La clave local de firmware stock puede rotar (la cámara la renueva cada ~2 h si está conectada a la nube). Si el FTP está disponible, la app la vuelve a leer en cada conexión; si no, tendrás que actualizarla a mano.
- No se implementa audio en tiempo real ni talkback; el audio del canal 1 se reconoce y se ACKea, pero no se reproduce.
- No hay grabación MP4 ni acceso a la microSD; se pueden obtener instantáneas JPEG y MJPEG por la API.
- La API es HTTP en claro y solo para red local. No hay relé en la nube; para acceso remoto haría falta una VPN o un relé propio que llame a esta API.
- Algunas órdenes (`Reiniciar`, `LED`, `Giro`, `Seguimiento`) dependen del modelo/firmware; si la cámara no las soporta, la API devuelve error o “sent” y el registro lo indica.

---

## 7. Compilación y estructura

Requisitos: JDK 17, Android SDK Platform 34 + Build-Tools 34.0.0, Gradle 8.7. El proyecto no depende de AndroidX en la app (solo JUnit/Robolectric para pruebas).

```bash
cd camarafull-android
export JAVA_HOME=/ruta/a/jdk17
export ANDROID_HOME=/ruta/a/android-sdk
gradle --no-daemon testDebugUnitTest assembleRelease
```

Para firmar con v1 + v2 (Android 7):

```bash
./build-apk.sh   # genera build-dist/CamaraFull-1.0.0.apk y lo copia a la carpeta padre
```

La keystore de desarrollo usada para firmar este APK (`yilocal-release.jks`, alias `yilocal`) se queda en tu workspace y **no se sube al repositorio público**. `build-apk.sh` la busca por defecto o acepta las variables `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` y `KEY_PASSWORD`. Si clonas el repositorio en otro sitio, aporta tu propia keystore (o genera una nueva con `keytool`) para volver a firmar.

Estructura relevante:

```
camarafull-android/
  app/src/main/java/com/yilocal/control/
    TnpCore.kt          protocolo TNP: autenticación, TNP, PPPP, canales, vídeo, AES I-frame
    PpppTransport.kt    UDP 32108, Punch/P2P_RDY, DRW/ACK, retransmisión, keepalive
    KeyRecovery.kt      FTP pasivo de solo lectura para lastP2pPwd / p2pid / WiFi
    WifiAssistant.kt    permisos/ubicación, WiFi AP Android 7-9, VPN/enlace de red
    WifiModern.kt       WifiNetworkSpecifier (Android 10+), aislado para no cargarse en API 24
    VideoDecoder.kt     MediaCodec H.264/H.265 + SurfaceView; SnapshotDecoder YUV→JPEG
    LocalApiServer.kt   servidor HTTP local, API key, MJPEG, rutas de control
    Engine.kt           orquestación: un toque, claves candidatas, estado, watchdog, API
    MainActivity.kt     interfaz en español
    LocalService.kt     servicio en primer plano
    BleScanner.kt       anuncio BLE CAM_… (opcional)
  app/src/test/         15 pruebas: protocolo, transporte PPPP loopback, API, Activity API 24, flujo Engine
```

Referencias técnicas usadas para implementar el protocolo (todas públicas):

- `mmethodz/YI-Cam` → `PROTOCOL.md` (protocolo TNP LAN observado, autenticación, comandos, vídeo, FTP de mantenimiento).
- `devbis/aiopppp` (PPPP: LanSearch, PunchPkt, P2pRdy, DRW, XOR1).
- `inartin/365cam-stream` → `PROTOCOL.md` (flujo PPPP LAN y DRW).
- `palant.info` → “An overview of the PPPP protocol for IoT cameras” (variante Yi Technology, cabeceras, mensajes).
- `lr-m/Yihaw` (AP 192.168.10.1, UDP 32108, FTP root, comandos Yi IoT).
- `bonuxq/YiClean` y `Paul771/YiCamAlt` (comandos TNP, device info, vídeo, PTZ, luz, LED).
