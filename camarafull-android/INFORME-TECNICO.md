# Informe técnico — CamaraFull 1.0.0

## 1. Resumen

Se ha construido una app Android completa (Kotlin, minSdk 24, target 30) que controla la cámara YI IoT del usuario sin nube y expone una API local con API key. La app sustituye por completo el flujo de la app oficial: permisos → WiFi del AP → descubrimiento PPPP → recuperación local de la clave → autenticación TNP → vídeo → controles → API.

La app se entrega renombrada visiblemente como **CamaraFull**; el `applicationId` se mantiene en `com.yilocal.control` y se conservan `minSdk 24` / `targetSdk 30` para no romper instalaciones ni actualizaciones en Android 7.

Entregables:

- `CamaraFull-1.0.0.apk` — APK firmado v1+v2 (Android 7+), 0,75 MB, sin librerías nativas.
- `camarafull-android/` — proyecto Android Studio/Gradle completo y reproducible.
- `camarafull-android/build-dist/CamaraFull-1.0.0.apk` — copia del APK dentro del proyecto.
- `LEEME-CAMARAFULL.md` — guía de instalación, uso, API y resolución de problemas.
- `CamaraFull-1.0.0-fuente.zip` — código fuente empaquetado.

## 2. Diagnóstico de partida (informes CamProbe)

- La cámara no expone RTSP, ONVIF, HTTP ni HTTPS; la lista de puertos TCP probada (80, 443, 554, 5000, 8000, 8080, 8443, 8554, 8899, 34567, 37777) está cerrada.
- Las sondas UDP 1900 (SSDP), 3702 (WS-Discovery) y 5353 (mDNS) no responden. Eso **no descarta** un protocolo propietario: las cámaras YI IoT usan **PPPP/TNP sobre UDP 32108** para descubrimiento y un puerto UDP efímero para la sesión. Ninguno de los dos estaba en la lista de CamProbe.
- El escaneo tampoco incluyó **TCP 21**. En estos firmware es habitual que BusyBox FTP escuche en el AP (root sin contraseña o `yunyi666`), lo que permite leer la configuración local (`yi_cfg.ini`, `yi.conf`) sin nube. Es la vía que usa la app para obtener automáticamente la clave `lastP2pPwd`.
- El AP de la cámara es `192.168.10.1` y el móvil `192.168.10.20`. El BLE anuncia `CAM_4SFH05250526`, servicio `0000a201-…`, pero el BLE no transporta vídeo; se usa solo como pista de presencia.

## 3. Por qué la app oficial falla en ese teléfono y cómo lo evita CamaraFull

| Bloqueo | Causa | Solución en CamaraFull |
|---|---|---|
| “Bloquea la ubicación” | Android 7 exige permiso de Ubicación (y a menudo Ubicación activa) para escanear/conectar WiFi; muchas apps insisten o se quedan en bucle | Permiso pedido una vez con explicación; si se deniega, la app continúa con la red guardada. Si Ubicación está apagada, diálogo con “Abrir Ajustes” y opción “Continuar”. No se usa la ubicación para nada más |
| VPN y datos móviles | Android enruta el tráfico por la VPN o por datos móviles si el AP no tiene Internet; la app oficial no enlaza los sockets a la WiFi concreta | `Network.bindSocket()` en el socket UDP de la cámara y en los sockets FTP; `requestNetwork` de WiFi en Android 7-9 y `WifiNetworkSpecifier` en 10+ para retener el AP sin Internet. Detección de VPN en el diagnóstico |
| “Puertos separados” | El vídeo no está en TCP; no hay puertos que abrir | Se usa UDP 32108 para `LanSearch` y el puerto efímero devuelto en `PunchPkt` para la sesión |
| La app oficial no conecta | Depende de cuenta, nube, clave `lastP2pPwd` y bindings de Yilio | Todo local: FTP de solo lectura para `lastP2pPwd`/`p2pid`, autenticación TNP directa, sin cuenta ni nube |

## 4. Protocolo implementado

### 4.1 PPPP (transporte)

- Carga útil: `F1 <tipo:1> <longitud:2 BE>` + cuerpo.
- `LanSearch` (`0xF1 0x30 0x00 0x00`) a UDP 32108 (unicast a la IP y difusión de subred/255.255.255.255).
- `PunchPkt` (`0x41`) con los 20 bytes de identidad que devuelve la cámara; `P2pRdy` (`0x42`) confirma.
- `MSG_DRW` (`0xD0`): `[0xD1, canal, secuencia16 BE] + fragmento`. Cada canal tiene su propio contador de 16 bits que empieza en 0.
- `MSG_DRW_ACK` (`0xD1`): `[0xD1, canal, count16, secuencia16…]`; se acknowledgean duplicados.
- Retransmisión cada 300 ms, hasta 12 intentos; ACK por (canal, secuencia). `P2P_ALIVE`/`P2P_ALIVE_ACK` cada 5 s; cierre a los 12 s sin datos.
- Canales: 0 comandos, 1 audio, 2 vídeo I, 3 vídeo P, 4/5 grabación, 6/7 single-channel.
- Reensamblado por canal con ventana de secuencias; se toleran duplicados y desorden; los mensajes TNP se extraen del flujo continuo.

### 4.2 TNP (aplicación)

- Cabecera TNP de 8 bytes: `version=2, kind (1 vídeo, 2 audio, 3 comando), ability, reservado, size32 BE`.
- Comando: cabecera de 40 bytes: `command16, number16, extra16, dataSize16, auth[32]`.
- Autenticación: `nonce` de 15 caracteres (prefijo de sesión de 7 + 8 aleatorios) y `auth = nonce + "," + Base64(HMAC-SHA1(clave, "user=xiaoyiuser&nonce="+nonce))[:15]`, relleno a 32 con ceros.
- La clave de sesión es `lastP2pPwd` (15 caracteres). El prefijo de sesión de 7 caracteres se mantiene fijo durante toda la sesión PPPP, porque la cámara lo fija en el primer intento de autenticación (importante al probar varias claves candidatas).
- Respuesta: mismos 40 bytes con `result32` en el offset 8; `result=0` OK, `1/2` clave rechazada, `3/4` nonce, `ability=1` comando no soportado.
- Vídeo: cabecera de 24 bytes: `codec16 (78=H.264, 81=H.265), flags, live, online, useCount, frmNo16, width16, height16, timestampSec32, day, …, timestampMs32`.
- Los I-frames llevan cifrados con AES-128-ECB los bytes 4–35 (clave = 15 caracteres + ASCII `'0'`). Los P-frames van en claro.
- I y P llegan por canales PPPP distintos y se ordenan por `frmNo` compartido; se espera al siguiente keyframe tras un hueco.

### 4.3 Comandos implementados

| Comando | Uso |
|---|---|
| `0x1300` → `0x1301` | Firmware (usado también para validar la clave) |
| `0x0330` → `0x0331` | Información del dispositivo (HW, interfaz, SD, giro, modo noche, seguimiento, señal) |
| `0x2345` | Iniciar vídeo en directo `[useCount, resolución, 1, 0]` |
| `0x1311` → `0x1312` | Resolución `[modo32, useCount32]`; luego se reinicia el stream |
| `0x1380` → `0x1381` | Modo de luz/noche: 0 IR, 1 color, 2 auto |
| `0x131F` → `0x1320` | Giro de imagen 180° |
| `0x400B` → `0x400C` | Seguimiento por movimiento |
| `0x4012` / `0x4013` | PTZ dirección (1 arriba, 2 abajo, 3 izquierda, 4 derecha) y parada |
| `0x4869` | LED indicador (0 encendido, 1 apagado; sin espera de respuesta) |
| `0x1309` | Reinicio de cámara (8 bytes; sin espera de respuesta) |

### 4.4 Recuperación de clave por FTP

`KeyRecovery` abre TCP 21 en la IP de la cámara, enlazado a la red WiFi, y prueba credenciales de mantenimiento habituales. Solo hace `TYPE I`, `PASV`, `NLST` y `RETR` de archivos de configuración de solo lectura (`/etc/jffs2/yi_cfg.ini`, `yi.conf`, `anyka_cfg.ini`, etc.), con tamaño máximo y sin escribir nada. Extrae:

- `lastP2pPwd` (clave de 15 caracteres) y variantes `p2p*pwd/pass`.
- `p2pid` (identidad TNP textual).
- `dev_key` como candidato de último recurso.
- `ssid`/`password` de `[wireless]` para diagnóstico.

Si el FTP no está disponible, la app prueba la clave guardada, la escrita por el usuario, la contraseña de etiqueta y `12345678`.

## 5. Arquitectura de la app

- `Engine`: máquina de estados (`PREPARING → CONNECTING → AUTHENTICATING → CONNECTED → STREAMING/ERROR`), orquestación de un toque, candidatos de clave, watchdog de vídeo (reintento de `0x2345` a los 7 s), reconexión automática, ring buffer de 80 fotogramas para instantáneas, implementación de `ApiHandler`.
- `PpppDiscovery` / `PpppTransport`: sockets UDP, descubrimiento, Punch/P2P_RDY, canales, ACK/retransmisión, keepalive, comandos con waiters.
- `TnpCore`: construcción/parseo TNP, HMAC, Base64 propio (compatible API 24), canal de reensamblado, ordenador I/P, descifrado AES de I-frames, parser de device info.
- `WifiAssistant` / `WifiModern`: permisos/ubicación, conexión AP legacy (API 24-28), `WifiNetworkSpecifier` (API 29+ en clase separada), enlace de red, detección de VPN, escaneo WiFi, IP local.
- `KeyRecovery`: FTP pasivo acotado.
- `VideoDecoder`: `MediaCodec` H.264/H.265 → `SurfaceView`; extrae CSD (SPS/PPS/VPS) de los keyframes; cola con descarte; PTS monótono; reconfiguración al cambiar superficie.
- `SnapshotDecoder`: decodifica el último keyframe + P frames a `ImageReader` YUV_420_888 y comprime JPEG (para botón Instantánea y API).
- `LocalApiServer`: servidor HTTP propio con pool de hilos, parser de cabeceras, API key en tiempo constante, CORS, MJPEG multipart, 13 endpoints.
- `LocalService`: servicio en primer plano con notificación de estado; mantiene cámara y API al salir de la Activity.
- `MainActivity`: interfaz programática en español, sondeo cada 500 ms, permisos, escaneo WiFi/BLE, D-pad, API key oculta/copiable, registro.

## 6. Verificación realizada

15 pruebas automáticas, todas en verde:

- `ProtocolTest` (9): vector HMAC observado, layout de comando, parseo de respuesta, reensamblado con desorden/duplicados/wrap 16 bits, orden I/P con keyframe tardío, cabecera de vídeo y descifrado AES de I-frame, parser de INI/FTP, envelopes PPPP/ACK, JSON/escape.
- `PpppTransportTest` (3): flujo completo contra cámara simulada por UDP loopback (descubrimiento no, Punch→P2pRdy, comando firmware, device info, vídeo I/P, ACK); retransmisión cuando se pierde el primer comando; rechazo de autenticación con `result=1`.
- `LocalApiServerTest` (1): 401 sin clave, 200 con `X-API-Key`, 200 con `Bearer`, JPEG, POST PTZ parseado, 401 con clave incorrecta.
- `ActivitySmokeTest` (1, Robolectric API 24): la Activity arranca, construye toda la UI y se destruye sin excepción.
- `EngineIntegrationTest` (1, Robolectric API 24): el flujo completo de `Engine.startConnect()` contra una cámara PPPP simulada en 127.0.0.1:32108 descubre, autentica, lee firmware/device info, pide vídeo, recibe el primer fotograma y pasa a `STREAMING`; valida `statusJson` y `cameraJson`.

Verificación de empaquetado: `apksigner verify` confirma **v1 y v2**; `aapt2 dump badging` confirma `minSdk 24`, `targetSdk 30`, iconos PNG en todas las densidades, actividad lanzable.

**No verificado:** la cámara física y el teléfono Android 7 reales. En particular no se ha podido comprobar si el firmware de tu bombilla expone FTP 21, si `yi_cfg.ini` contiene `lastP2pPwd` o si acepta todas las órdenes. El primer arranque en el móvil mostrará el paso exacto en el registro; si la autenticación falla, la app indicará que pruebes la app oficial una vez o introduzcas la clave de 15 caracteres.

## 7. Seguridad y alcance

- Todo el tráfico es local; no hay endpoints de YI ni telemetría.
- El FTP solo se usa para leer archivos de configuración; no se escribe ni se modifica firmware.
- La API key se genera con `SecureRandom` (128 bits), se compara en tiempo constante y no se registra en el log.
- La API es HTTP sin TLS; está pensada para LAN/AP. Para acceso remoto se necesita VPN o un relé propio.
- El APK está firmado con una clave de desarrollo que no se publica en el repositorio; para futuras compilaciones hay que aportar una keystore propia (o conservar la del workspace).
