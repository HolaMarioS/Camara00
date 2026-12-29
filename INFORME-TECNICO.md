# Informe técnico — CamaraFull 1.1.0

## 1. Resumen

Se revisó y corrigió CamaraFull tras el fallo de instalación en el Huawei P10 (Android 7) y la imposibilidad de conectar la cámara. La versión 1.1.0 incluye:

- Empaquetado y firma reforzados (v1 + v2, zipalign, sin META-INF sin firmar, icono redondo, `versionCode 110`).
- **APK de compatibilidad con minSdk 23** además del principal minSdk 24, para cubrir el caso de que el teléfono informe API 23.
- Correcciones de conexión: enlace de proceso a la WiFi, fallback de descubrimiento, `PunchPkt` con payload completo/eco, transporte sin `socket.connect()`, negociación TNP v1/v2, reintento de nonce, detección de modo AP sin cifrado de vídeo.
- Más opciones de autenticación: clave P2P manual, user key, device key, contraseña de etiqueta, clave guardada por UID, FTP configurable con credenciales/rutas extra, `dev_key`.
- **Puente WiFi multi-cámara:** vincula cada cámara al WiFi de casa mediante TNP `0x1400` o TCP 6000 `ap_bind`, vuelve al WiFi de casa, detecta la cámara y la guarda en una lista persistente.
- Diagnóstico por pasos en pantalla y por API; probador de puertos TCP/UDP/FTP/TCP 6000.

Versión: `versionCode 110`, `versionName 1.1.0` (compat: `1.1.0-compat`). `applicationId` se mantiene en `com.yilocal.control`; nombre visible **CamaraFull**. `minSdk 24` / `targetSdk 30` en el principal.

## 2. Instalación en Huawei P10 (causas y correcciones)

El APK 1.0.0 era válido (minSdk 24, v1+v2, PNG). Las causas reales más probables del fallo de instalación eran una o varias de estas:

1. **Conflicto de firma con una versión previa reparada/recompilada por el usuario.** Si existe `com.yilocal.control` firmado con otra clave, Android rechaza la actualización aunque el APK sea correcto. La 1.1.0 sube `versionCode` a 110 y documenta/incluye scripts que ejecutan `adb uninstall com.yilocal.control` antes de instalar.
2. **El teléfono podría informar API 23 y no 24.** Se añade `CamaraFull-1.1.0-compat-api23.apk` con minSdk 23 y el mismo código.
3. **Entradas `META-INF` de AGP sin cubrir por la firma v1.** Se eliminan antes de firmar y se vuelve a firmar con `apksigner --min-sdk-version 23 --v1-signing-enabled true --v2-signing-enabled true`. Verificado con `apksigner verify`: v1 y v2 válidas.
4. **Instalador EMUI.** Se documenta el uso de `adb install -r -d`, borrar caché del instalador, desactivar verificación de apps y los errores típicos. Se incluyen `instalar-por-adb.sh` y `.bat`.

Empaquetado final verificado: `aapt2 dump badging` → `package com.yilocal.control`, `versionCode 110`, `sdkVersion 24/23`, `targetSdkVersion 30`, `application-label CamaraFull`; DEX 037 (principal) y 035 (compat); sin librerías nativas.

## 3. Correcciones de conexión

| Problema detectado en 1.0.0 | Corrección en 1.1.0 |
|---|---|
| `PpppTransport.open()` hacía `socket.connect(peer)` dentro de un `try/catch`; si fallaba en una red enlazada, `connected=true` pero `sendRaw` enviaba paquetes sin dirección → no salía nada | El transporte no usa `socket.connect()`: guarda `peerAddress/peerPort`, envía siempre con dirección explícita y filtra por IP/puerto de origen |
| En Android 7 con datos móviles/VPN solo se enlazaba el socket; la difusión/descubrimiento podía salir por la red por defecto | `WifiAssistant.bindProcessToNetwork(network)` en API 23+; se restaura a `null` al desconectar |
| Si el descubrimiento con socket enlazado fallaba, no había segundo intento | Reintento de `LanSearch` con socket sin enlazar usando la ruta por proceso |
| Un solo formato de `PunchPkt` (20 bytes) | Secuencia de punch: UID de 20 bytes → payload completo recibido en `PunchPkt` → eco del paquete exacto de descubrimiento |
| TNP siempre v2 | Negociación automática: si la respuesta trae versión 1, se cambia `tnpVersion`, se reenvía el comando. Si `result=5`, prueba v1. Si `result=3`, nonce nuevo y reintento |
| `authResult=4` (sesión nonce no coincide) se trataba como clave incorrecta | Se detecta y se reabre una sesión PPPP nueva (nuevo descubrimiento/punch/nonce) antes de rendirse |
| En modo AP/factory (`wifi_mode=1`) el firmware pone `factory_mode=1`: auth aceptada sin clave y `gUser.encrypt=0` (vídeo sin cifrar) | Se detecta SSID `CAM_…`/AP configurado y se marca `decryptMedia=false`; además heurística de NAL para no descifrar frames ya claros |
| FTP con lista fija de rutas/credenciales | `FtpConfig`: host, puerto, usuario/contraseña propios, credenciales comunes, ruta extra, listado de `/etc/jffs2`; rutas añadidas `/data/yi_cfg.ini`, `/data/yi.conf`, `.bak`; parseo de `lastP2pPwd`, `p2pid`, `dev_id`, `bindkey`, `dev_key` |
| Sin información de por qué fallaba | Pasos de diagnóstico con estado/detalle, claves candidatas enmascaradas y resultado, `ap_preview` TCP 6000, botón de diagnóstico de red y `/api/v1/diagnostics` |
| Sin soporte de versión antigua de vídeo en canal único | Canales 2..7; keyframe por flags en 6/7 |

## 4. Puente WiFi multi-cámara

Implementado en `Engine.provisionCurrentCamera()` + `Port6000` + `CameraStore` + UI:

1. Guarda SSID/contraseña de casa y bind key opcional.
2. Cierra la sesión activa, libera la red anterior y conecta al AP de la cámara (`CAM_…`).
3. Descubre/autentica por PPPP/TNP (o usa el bypass de auth del modo AP).
4. Envía las credenciales de casa por **TNP `0x1400`**:
   - variante texto: `ssid\npassword\nbindkey`;
   - variante con byte inicial `0x01` (formato de algunas apps/firmware);
   - espera cualquier respuesta de comando (`ANY_RESPONSE`) y considera éxito si llega.
5. Si TNP no confirma, prueba **TCP 6000 `ap_bind`**: JSON `{"operator":"ap_bind","data":"b=<bindkey>&s=<base64 ssid>&p=<base64 xor(password)>"}` con máscara XOR de 70 bytes; éxito si la respuesta contiene `OK`/`success`.
6. Guarda la cámara en `CameraStore` (id, nombre, did, UID, IP, puerto, clave P2P, homeSsid, estado, lastSeen, activo).
7. Si está activado, suelta el AP, conecta el móvil al WiFi de casa, espera y ejecuta `scanLinkedCameras()` (LanSearch UDP 32108 en la WiFi actual), actualizando IP/estado de las cámaras detectadas.
8. La lista aparece en la UI con botones **Usar** (rellena campos y conecta) y **Quitar**, y en `/api/v1/cameras`.

Limitación: depende de que el firmware acepte `0x1400` o `ap_bind`; algunas variantes pueden requerir un bind key de la app oficial.

## 5. Autenticación ampliada

Orden de candidatas (sin imprimir la clave completa en el log):

1. Clave P2P manual.
2. Claves recuperadas por FTP (`lastP2pPwd` y variantes `p2p*pwd/pass`).
3. Clave guardada para ese UID en `CameraStore`.
4. Device key guardada / campo device key.
5. User key.
6. Contraseña de etiqueta (por defecto `12345678`).
7. Contraseña del AP.
8. `12345678`.
9. `dev_key` recuperado por FTP.

FTP: activable, host/puerto/usuario/contraseña personalizables, credenciales comunes, ruta extra, listado de `/etc/jffs2`. Solo lectura.

## 6. API local (13 → 16 endpoints)

Se añaden:

- `GET /api/v1/cameras` — lista de cámaras vinculadas (sin claves).
- `GET /api/v1/diagnostics` — pasos, claves probadas (enmascaradas), TNP, preview TCP 6000, recuperación FTP, estado del puente.
- `POST /api/v1/scan` — escaneo PPPP en la WiFi actual y actualización de la lista.

El resto se mantiene: `/health`, `/status`, `/camera`, `/snapshot.jpg`, `/stream.mjpg`, `/logs`, `/ptz`, `/light`, `/led`, `/rotation`, `/tracking`, `/resolution`, `/reboot`, `/reconnect`. API key por `X-API-Key` o `Bearer`.

## 7. Pruebas y verificación

**19 pruebas automáticas en verde:**

- `ProtocolTest` (9)
- `PpppTransportTest` (6; incluye negociación TNP v1, fallback de punch bruto, helpers Port6000)
- `LocalApiServerTest` (1)
- `ActivitySmokeTest` (1; Activity + UI completa en API 24)
- `EngineIntegrationTest` (2; conexión+vídeo y puente WiFi `0x1400` con cámara simulada en loopback)

Verificación de APK: `apksigner verify --min-sdk-version 23` → v1 + v2 verdaderas en ambos APK; `aapt2 dump badging` → etiqueta CamaraFull, package `com.yilocal.control`, `versionCode 110`, `targetSdk 30`, minSdk 24/23; DEX 037/035; `META-INF` solo contiene `MANIFEST.MF`, `YILOCAL.SF`, `YILOCAL.RSA`.

No verificado en hardware físico: cámara real, P10 real, aceptación de `0x1400`/`ap_bind` por el firmware concreto y FTP real. El diagnóstico en pantalla está pensado para identificar el paso exacto.

## 8. Seguridad y alcance

- Sin nube ni telemetría. FTP solo lectura; no se toca firmware.
- API key 128 bits, comparación en tiempo constante, no se registra.
- Keystore de firma fuera del repositorio público.
- La API es HTTP local; para acceso remoto se requiere VPN/relé.
