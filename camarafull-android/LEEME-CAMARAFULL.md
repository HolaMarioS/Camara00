# CamaraFull 1.1.0 — control local de tu cámara YI IoT (Android 7+)

Repositorio: https://github.com/HolaMarioS/Camara00

## Descarga

- **Release oficial:** [CamaraFull 1.1.0](https://github.com/HolaMarioS/Camara00/releases/tag/v1.1.0)
- **APK principal (Android 7+, minSdk 24):** [CamaraFull-1.1.0.apk](https://github.com/HolaMarioS/Camara00/releases/download/v1.1.0/CamaraFull-1.1.0.apk)
- **APK compatibilidad (Android 6+, minSdk 23):** [CamaraFull-1.1.0-compat-api23.apk](https://github.com/HolaMarioS/Camara00/releases/download/v1.1.0/CamaraFull-1.1.0-compat-api23.apk)
- **Última release:** https://github.com/HolaMarioS/Camara00/releases/latest

No hace falta clonar el repositorio ni compilar nada: descarga el APK, ábrelo en el Huawei P10 (Android 7) y sigue la sección de instalación.

> **Nota de compatibilidad:** el nombre visible es **CamaraFull**, pero el `applicationId` se mantiene en `com.yilocal.control` para no romper actualizaciones ni datos guardados. `minSdk` es 24 en el APK principal (objetivo Android 7) y 23 en el APK de compatibilidad; `targetSdk` es 30 en ambos. Versión: `versionCode 110`, `versionName 1.1.0`.

---

## Novedades de la versión 1.1.0

- **Instalación:** APK firmado con v1 + v2, zipalign, sin metadatos `META-INF` sin firmar, icono redondo corregido, `versionCode` 110. Se añade un **APK de compatibilidad con minSdk 23** por si el P10 real informa API 23 en lugar de 24. Instrucciones y scripts para desinstalar la versión anterior y usar ADB si el instalador de EMUI se cuelga.
- **Conexión más robusta:**
  - Se enlaza el **proceso completo** a la WiFi de la cámara (`bindProcessToNetwork`) además de cada socket; imprescindible en Android 7 con datos móviles o VPN.
  - Si el descubrimiento con socket enlazado no responde, se reintenta con la ruta por proceso.
  - `PunchPkt` con reintentos: UID de 20 bytes, payload completo devuelto por la cámara y eco del paquete exacto de descubrimiento.
  - El transporte ya no depende de `socket.connect()`: envía siempre a la dirección/puerto de la cámara y filtra por origen. Esto corrige un fallo por el que, si `connect()` fallaba en una red enlazada, no se enviaba ningún paquete.
  - **Negociación de versión de cabecera TNP** (v2 ↔ v1) y reintento automático de nonce.
  - En **modo AP/factory** la cámara desactiva la autenticación y la cifra del vídeo: la app lo detecta y no descifra I-frames que ya llegan en claro.
- **Más opciones de autenticación:** clave P2P manual, user key, device key, contraseña de etiqueta, clave guardada por UID, claves recuperadas por FTP, credenciales FTP personalizadas, rutas FTP adicionales y `dev_key` como último recurso.
- **Puente WiFi multi-cámara:** nueva tarjeta para conectar el móvil al AP de cada cámara, configurar en la cámara el WiFi de casa (TNP `0x1400`, alternativa TCP 6000 `ap_bind`), volver al WiFi de casa, detectar la cámara y guardarla en una lista de cámaras vinculadas.
- **Diagnóstico en pantalla:** pasos de conexión con estado y detalle, claves probadas y resultado, botón «Probar diagnóstico de red» (TCP 21/80/443/554/6000/8080/8192/32100, UDP 32108, FTP y `ap_preview`).
- **API:** nuevos endpoints `/api/v1/cameras`, `/api/v1/diagnostics`, `/api/v1/scan`.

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
| Recuperación automática de la clave | FTP de mantenimiento en **TCP 21** (puerto que CamProbe no probó), lectura de `/etc/jffs2/yi_cfg.ini`, `yi.conf`, `anyka_cfg.ini`, etc. |
| Servicio auxiliar en modo AP | TCP 6000: `ap_preview` (did/tnp_uid) y `ap_bind` (credenciales WiFi + bind key) |

Los bloqueos descritos se atacan así:

1. **“La app bloquea su ubicación”** — Android 7 exige permiso de ubicación (y a menudo Ubicación activada) para escanear y conectarse a redes WiFi. La app pide el permiso una vez, explica por qué, ofrece abrir Ajustes y **no bloquea la conexión si se deniega**.
2. **“VPN y puertos separados”** — Se detecta la VPN y se enlazan el proceso y los sockets de la cámara (UDP y FTP) a la red WiFi concreta. En Android 7-9 se solicita la red WiFi con `requestNetwork` para que el sistema no la abandone por no tener Internet. En Android 10+ se usa `WifiNetworkSpecifier`.
3. **“La app oficial no se conecta”** — No se usa Yilio ni sus servidores. La app hace todo: permisos → WiFi de la cámara → descubrimiento UDP 32108 → FTP 21 → autenticación TNP → vídeo → API local.
4. **Modo AP:** en el AP de la cámara el firmware suele entrar en `factory_mode`, donde la autenticación TNP se acepta sin clave y el vídeo va sin cifrar. La app lo detecta por el SSID `CAM_…` y evita corromper el vídeo descifrando frames que ya están en claro. Aun así, se siguen probando todas las claves candidatas.

---

## 2. Instalación en Huawei P10 / Android 7

### 2.1 Qué hacer primero si ya tenías una versión instalada

Si instalaste una versión anterior, una reparada por ti o cualquier CamaraFull con otra firma, **desinstálala antes**. Android rechaza la actualización si la firma no coincide (“App no instalada” / “No se pudo instalar”).

- Ajustes → Aplicaciones → CamaraFull → Desinstalar.
- O por ADB: `adb uninstall com.yilocal.control`

### 2.2 Elegir el APK

- **`CamaraFull-1.1.0.apk`** — APK principal, `minSdk 24` (Android 7.0), `targetSdk 30`.
- **`CamaraFull-1.1.0-compat-api23.apk`** — mismo código, `minSdk 23` (Android 6.0). Úsalo solo si el principal no instala y quieres descartar que el teléfono sea realmente API 23. Se puede comprobar con:
  ```bash
  adb shell getprop ro.build.version.sdk
  ```
  Si devuelve 24 o más, usa el principal; si devuelve 23, usa el compat.

### 2.3 Instalación manual

1. Copia el APK al teléfono (USB, Bluetooth, etc.).
2. Ajustes → Seguridad → activa **“Fuentes desconocidas”** para el gestor de archivos o el navegador.
3. Desactiva temporalmente **“Verificar aplicaciones”** si existe en EMUI.
4. Comprueba fecha/hora correctas y al menos 500 MB libres.
5. Abre el APK e instala.
6. Al abrir la app, concede **Ubicación** cuando lo pida.

### 2.4 Instalación por ADB (recomendada si el instalador EMUI falla)

Con depuración USB activada y el P10 conectado:

```bash
adb devices
adb uninstall com.yilocal.control
adb install -r -d CamaraFull-1.1.0.apk
```

También se incluyen `instalar-por-adb.sh` y `instalar-por-adb.bat`, que desinstalan la versión anterior e instalan el APK. Si `adb install` devuelve un error, ese es el diagnóstico real:

| Error | Causa / solución |
|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | Hay otra versión con firma distinta: `adb uninstall com.yilocal.control` y reinstala. |
| `INSTALL_FAILED_OLDER_SDK` | El teléfono es anterior a API 24: usa el APK compat (API 23). |
| `INSTALL_PARSE_FAILED_NO_CERTIFICATES` | APK corrupto o descarga incompleta: vuelve a descargarlo. |
| El instalador se queda en “Instalando…” | Borra caché/datos de “Instalador de paquetes”, reinicia y usa ADB. |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | Libera espacio. |

### 2.5 Qué se corrigió del empaquetado

- Firma **v1 (JAR) + v2** verificada con `apksigner` (v3 desactivado para evitar rarezas en Android 7).
- `zipalign -f 4` antes de firmar.
- Se eliminan `META-INF/com/android/build/gradle/app-metadata.properties` y `META-INF/version-control-info.textproto` antes de firmar para que la firma v1 no tenga entradas sin proteger.
- Iconos PNG en todas las densidades; `ic_launcher_round` circular y declarado en `android:roundIcon`.
- Sin librerías nativas, sin split APK, DEX 037 en el APK principal (DEX 035 en el compat).
- `versionCode` 110 para actualizar sobre versiones anteriores con la misma firma.

---

## 3. Uso en un solo toque

Los campos vienen precargados con los datos de tu cámara:

- IP local: `192.168.10.1`
- WiFi AP: `CAM_4SFH05250526`
- Contraseña AP/etiqueta: `12345678`
- ID: `A007N904DLWCTC250526` · SN `202506B` · MAC `38:77:07:89:12:4D`

Pulsa **“Conectar automáticamente”**. La app:

1. Comprueba permiso y estado de Ubicación, y detecta VPN.
2. Se conecta a la WiFi indicada (AP `CAM_…` o WiFi de casa) usando `addNetwork` en Android 7-9 o `WifiNetworkSpecifier` en Android 10+.
3. Enlaza el proceso y los sockets a esa red; si el descubrimiento falla, reintenta con la ruta por proceso.
4. Envía `LanSearch` a UDP 32108 (broadcast, 255.255.255.255 y unicast a la IP configurada) y recibe `PunchPkt` con el UID real.
5. En paralelo consulta TCP 6000 `ap_preview` (did/tnp_uid) y FTP 21 de solo lectura para recuperar claves.
6. Abre la sesión PPPP (`PunchPkt`/`P2P_RDY`, con variantes de punch) y prueba las claves candidatas en este orden: **clave P2P manual → claves FTP → clave guardada para ese UID → device key → user key → contraseña de etiqueta → 12345678 → dev_key**. La primera que autentica se guarda.
7. Lee firmware (`0x1300`), información del dispositivo (`0x0330`), solicita vídeo (`0x2345`, HD por defecto) y decodifica con `MediaCodec` sobre `SurfaceView`.
8. Arranca la API local y el servicio en primer plano.

En la pantalla:

- **Vista en directo** con resolución, códec, fps y kbps.
- **Instantánea** (JPEG en `Android/data/com.yilocal.control/files/Pictures/`).
- **HD / SD / Auto**.
- **D-pad PTZ**: pulsa/suelta; movimiento ~450 ms y parada siempre (`0x4012`/`0x4013`).
- **Modo noche** IR / Color / Auto (`0x1380`); **LED** (`0x4869`); **Giro 180°** (`0x131F`); **Seguimiento** (`0x400B`); **Reiniciar** (`0x1309`).
- **Escanear WiFi** y **Escanear BLE**.
- **Diagnóstico** con pasos, claves probadas y registro.

---

## 4. Puente WiFi multi-cámara

La tarjeta **“Puente WiFi multi-cámara”** sirve para enlazar varias cámaras al WiFi de tu casa usando el móvil como puente, cámara por cámara.

1. Escribe el **SSID** y la **contraseña** de tu WiFi de casa. Recomendado: SSID **sin espacios** (el manejador antiguo de la cámara usa `sscanf("%s\n%s")` y los espacios pueden romper la configuración).
2. Opcional: **bind key** (si la cámara lo exige para TCP 6000). La app intenta leerlo de `yi.conf` por FTP.
3. Asegúrate de que los datos de la cámara a vincular (IP/SSID AP/contraseña AP) son los suyos.
4. Pulsa **“Vincular esta cámara a mi WiFi”**. La app:
   - desconecta la sesión activa y se conecta al AP de la cámara;
   - autentica la cámara por PPPP/TNP;
   - envía las credenciales de casa por **TNP `0x1400`** (dos variantes: texto `ssid\npassword\nbindkey` y binario `0x01 + texto`);
   - si TNP no confirma, prueba **TCP 6000 `ap_bind`** (`{"operator":"ap_bind","data":"b=…&s=…&p=…"}` con XOR de 70 caracteres y Base64);
   - guarda la cámara en la lista de cámaras vinculadas;
   - si está marcado “volver al WiFi de casa”, suelta el AP, se conecta al WiFi de casa, espera y ejecuta un escaneo PPPP.
5. Repite con cada cámara: cambia los datos al AP de la siguiente y pulsa de nuevo.
6. En la lista **CÁMARAS VINCULADAS** cada cámara muestra UID/IP/estado. **“Usar”** rellena los campos y conecta con esa cámara (en el WiFi de casa o en su AP); **“Quitar”** solo la elimina de la lista.

Notas:

- El firmware debe aceptar `0x1400` o `ap_bind`. Si la cámara no acepta ninguno, se queda en su AP y la app lo indica; prueba a rellenar el bind key o a usar el AP de la cámara.
- Las cámaras E27 suelen ser **solo 2.4 GHz**.
- El puente requiere que el móvil pueda cambiar de red; si Android 10+ muestra el diálogo de `WifiNetworkSpecifier`, acéptalo.
- La lista se guarda en el dispositivo (`SharedPreferences`) y se expone en `/api/v1/cameras`.

---

## 5. Autenticación y recuperación de clave

- **Clave P2P manual:** campo “CLAVE P2P MANUAL”; se prueba primero. Útil si conoces `lastP2pPwd` o lo extraes por FTP/consola.
- **Contraseña de etiqueta:** `12345678` por defecto; se prueba como candidata.
- **User key / Device key:** campos separados para claves de 15 caracteres.
- **FTP de solo lectura:** activable/desactivable; credenciales personalizadas (host, puerto, usuario, contraseña), credenciales comunes (`root` vacío, `root/yunyi666`, `root/12345678`, `root/root`, `admin/…`, `anonymous`), ruta extra y listado de `/etc/jffs2`. Extrae `lastP2pPwd`, `p2pid`, `dev_id`, `bindkey` y devuelve los SSID/contraseña de `[wireless]` para diagnóstico.
- **Clave guardada por UID:** cada cámara vinculada conserva su propia clave P2P.
- **Modo AP sin autenticación:** si el firmware entra en `factory_mode`, acepta cualquier auth; la app no necesita la clave para conectar en el AP, pero sí para operar en el WiFi de casa.

El registro de autenticación (tarjeta Diagnóstico y `/api/v1/diagnostics`) muestra cada candidata enmascarada y su resultado (`OK`, `rechazada 1`, `timeout`, etc.), sin escribir la clave completa.

---

## 6. API local con API key

- URL base: `http://<IP-del-móvil>:8080` (la app muestra la IP; en modo AP suele ser `http://192.168.10.20:8080`).
- Autenticación: cabecera `X-API-Key: <clave>` **o** `Authorization: Bearer <clave>`. Solo `/api/v1/health` es público.
- Clave aleatoria de 128 bits generada en el primer arranque; se puede copiar o regenerar. HTTP en claro solo para red local.

### Endpoints

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/v1/health` | Público. Estado básico del servicio |
| GET | `/api/v1/status` | Estado completo de la cámara, vídeo, red y API |
| GET | `/api/v1/camera` | Datos de la cámara activa |
| GET | `/api/v1/cameras` | Lista de cámaras vinculadas y cuál está activa |
| GET | `/api/v1/diagnostics` | Pasos de conexión, claves probadas, FTP, preview, provisión |
| POST | `/api/v1/scan` | Escanea cámaras PPPP en la WiFi actual y actualiza la lista |
| GET | `/api/v1/snapshot.jpg` | Última instantánea JPEG (503 si no hay vídeo) |
| GET | `/api/v1/stream.mjpg?fps=1` | Vídeo MJPEG multipart (1–4 fps) |
| GET | `/api/v1/logs?limit=80` | Últimas líneas del registro |
| POST | `/api/v1/ptz` | `{"direction":"up|down|left|right|stop","duration_ms":250}` |
| POST | `/api/v1/light` | `{"mode":"ir|color|auto"}` |
| POST | `/api/v1/led` | `{"on":true}` |
| POST | `/api/v1/rotation` | `{"enabled":true}` |
| POST | `/api/v1/tracking` | `{"enabled":true}` |
| POST | `/api/v1/resolution` | `{"mode":"hd|sd|auto"}` |
| POST | `/api/v1/reboot` | Reinicia la cámara |
| POST | `/api/v1/reconnect` | Fuerza reconexión local |

### Ejemplos

```bash
IP=192.168.10.20
KEY=pega_aqui_tu_api_key

curl -s http://$IP:8080/api/v1/health
curl -s -H "X-API-Key: $KEY" http://$IP:8080/api/v1/status
curl -s -H "X-API-Key: $KEY" http://$IP:8080/api/v1/cameras
curl -s -H "X-API-Key: $KEY" http://$IP:8080/api/v1/diagnostics
curl -s -H "Authorization: Bearer $KEY" -o foto.jpg http://$IP:8080/api/v1/snapshot.jpg
curl -s -X POST -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"direction":"left","duration_ms":300}' http://$IP:8080/api/v1/ptz
curl -s -X POST -H "X-API-Key: $KEY" -H "Content-Type: application/json" \
  -d '{"mode":"auto"}' http://$IP:8080/api/v1/light
curl -s -X POST -H "X-API-Key: $KEY" http://$IP:8080/api/v1/scan
```

También se incluye `api-cliente-ejemplo.py` (Python 3, sin dependencias):

```bash
export CAMARAFULL_API_KEY=pega_aqui_tu_api_key
python3 api-cliente-ejemplo.py --host 192.168.10.20 status
python3 api-cliente-ejemplo.py --host 192.168.10.20 cameras
python3 api-cliente-ejemplo.py --host 192.168.10.20 diagnostics
python3 api-cliente-ejemplo.py --host 192.168.10.20 snapshot foto.jpg
python3 api-cliente-ejemplo.py --host 192.168.10.20 ptz left 300
```

---

## 7. Diagnóstico y solución de problemas

Pulsa **“Probar diagnóstico de red (TCP/UDP/FTP/TCP6000)”** en la tarjeta Diagnóstico. Comprueba en la IP de la cámara: TCP 21, 80, 443, 554, 6000, 8080, 8192, 32100; UDP 32108; `ap_preview`; FTP; y lista los pasos de la última conexión.

| Síntoma | Causa probable y qué hacer |
|---|---|
| “No se encontró la cámara en la red” | Comprueba que el móvil está en la WiFi `CAM_4SFH05250526` (o en la misma red que la cámara). En Android 7 activa Ubicación. Pulsa “Probar diagnóstico”: si UDP 32108 no responde y TCP 6000 sí, la cámara está en AP pero el PPPP no llega (revisa VPN/enlace WiFi). |
| “La cámara no abrió la sesión PPPP (sin P2P_RDY)” | Otro cliente puede tener la sesión ocupada (cierra Yilio). Reinicia la cámara. El transporte prueba punch de 20 bytes, payload completo y eco del paquete de descubrimiento. |
| “No se pudo autenticar” en todas las candidatas | En modo AP debería aceptar cualquier clave; si estás en el WiFi de casa necesitas `lastP2pPwd` (15 caracteres). Revisa el paso FTP: si no hay FTP, escribe la clave manualmente o conéctate primero al AP de la cámara (donde la auth no se exige). |
| FTP no responde | Prueba credenciales personalizadas o desactívalo; en AP suele funcionar `root` sin contraseña o `root/yunyi666`. El puerto 21 nunca se probó en CamProbe. |
| Conecta pero no hay vídeo | Revisa el paso “Vídeo en directo”: si no llega ningún fotograma, la app reintenta `0x2345` cada 7 s. Prueba SD. Si el códec no soporta H.265, usa H.264. En AP el vídeo no va cifrado (la app lo detecta). |
| La cámara no acepta la configuración WiFi en el puente | El firmware puede no implementar `0x1400` ni TCP 6000 `ap_bind`, o exigir bind key. Prueba con el bind key de la app oficial; si no, la cámara sigue en su AP. |
| WiFi no conecta en Android 7 | Verifica la contraseña del AP. Si el sistema muestra “WiFi sin Internet, ¿mantener?”, elige mantener. La app ya solicita la red internamente. |
| VPN activa | La app enlaza proceso y sockets a la WiFi; si la VPN es “siempre activa” y bloquea todo, desactívala o excluye CamaraFull. |
| API no accesible desde otro equipo | Otro equipo debe estar en la misma red que el móvil; comprueba firewall y que el servicio esté activo. |

---

## 8. Limitaciones honestas

- No se ha podido probar contra la cámara física ni el P10 reales desde este entorno; las pruebas son automáticas (ver sección 10). El registro y el diagnóstico dirán el paso exacto que falla.
- La clave local de firmware stock puede rotar si la cámara está conectada a la nube. Si el FTP está disponible se relee en cada conexión; si no, actualízala en “Clave P2P manual”.
- El puente WiFi depende de que el firmware acepte `0x1400` o `ap_bind`. Si no, no hay forma local conocida de configurar el WiFi sin la app oficial o firmware modificado.
- No hay audio en tiempo real ni talkback; el canal de audio se ACKea pero no se reproduce.
- No hay grabación MP4 ni acceso a microSD; sí instantáneas y MJPEG por API.
- API HTTP en claro solo para LAN; para acceso remoto hace falta VPN o relé propio.
- Algunas órdenes (`Reiniciar`, `LED`, `Giro`, `Seguimiento`) dependen del modelo/firmware.

---

## 9. Seguridad

- Todo el tráfico es local; no hay endpoints de YI ni telemetría.
- El FTP solo se usa para leer configuración; nunca se escribe ni se modifica firmware.
- La API key se genera con `SecureRandom` (128 bits), se compara en tiempo constante y no se registra.
- Las claves se guardan en las preferencias locales de la app; no se imprimen completas en el registro.
- La keystore de firma no se publica en el repositorio; para recompilar hay que aportar una propia.

---

## 10. Compilación, pruebas y estructura

Requisitos: JDK 17, Android SDK Platform 34 + Build-Tools 34.0.0, Gradle 8.7.

```bash
cd camarafull-android
export JAVA_HOME=/ruta/a/jdk17
export ANDROID_HOME=/ruta/a/android-sdk
gradle --no-daemon testDebugUnitTest assembleRelease
```

Para firmar ambos APK (principal y compat API 23):

```bash
KEYSTORE_PATH=/ruta/a/keystore.jks KEYSTORE_PASSWORD=... KEY_ALIAS=... KEY_PASSWORD=... ./build-apk.sh
```

El script genera `CamaraFull-1.1.0.apk` y `CamaraFull-1.1.0-compat-api23.apk`, verifica v1 + v2 con `apksigner` y copia los APK a la carpeta padre.

**Pruebas automáticas: 19, todas en verde.**

- `ProtocolTest` (9): HMAC, comandos TNP, respuestas, reensamblado con desorden/duplicados/wrap, orden I/P, cabecera de vídeo y AES de I-frames, INI/FTP, PPPP/ACK, JSON.
- `PpppTransportTest` (6): flujo completo loopback, retransmisión, error de auth, negociación TNP v1, fallback de punch con payload bruto, helpers TCP 6000.
- `LocalApiServerTest` (1): 401/200, API key, Bearer, JPEG, POST PTZ.
- `ActivitySmokeTest` (1, Robolectric API 24): arranque de la Activity y toda la UI.
- `EngineIntegrationTest` (2, Robolectric API 24): conexión completa con cámara PPPP simulada (descubrimiento, auth, device info, vídeo, streaming) y puente WiFi (`0x1400`, payload y lista de cámaras).

Estructura:

```
camarafull-android/
  app/src/main/java/com/yilocal/control/
    TnpCore.kt          TNP, HMAC, PPPP, canales, vídeo, AES I-frame, device info
    PpppTransport.kt    UDP 32108, Punch/P2P_RDY, DRW/ACK, retransmisión, TNP v1/v2
    KeyRecovery.kt      FTP pasivo de solo lectura (claves, p2pid, bindkey, WiFi)
    Port6000.kt         ap_preview / ap_bind y sondas TCP
    WifiAssistant.kt    permisos, WiFi AP Android 7-9, VPN, bindProcessToNetwork
    WifiModern.kt       WifiNetworkSpecifier (Android 10+)
    CameraStore.kt      lista persistente de cámaras vinculadas
    VideoDecoder.kt     MediaCodec H.264/H.265 + SurfaceView; SnapshotDecoder
    LocalApiServer.kt   API HTTP local, API key, MJPEG, endpoints
    Engine.kt           conexión, claves candidatas, puente, diagnóstico, API
    MainActivity.kt     interfaz en español
    LocalService.kt     servicio en primer plano
    BleScanner.kt       anuncio BLE CAM_…
  app/src/test/         19 pruebas
  build-apk.sh          firma v1+v2 de ambos APK
  instalar-por-adb.sh / .bat
```

Referencias técnicas públicas usadas: `mmethodz/YI-Cam` (PROTOCOL.md), `devbis/aiopppp`, `inartin/365cam-stream`, `palant.info` (PPPP para IoT), `lr-m/Yihaw` (AP 192.168.10.1, TCP 6000, UDP 32108, FTP), `bonuxq/YiClean`, `Paul771/YiCamAlt` y el código de firmware `frankzhangshcn/p2p_tnp` (manejadores WiFi/auth).
