# MPresupuesto

Presupuesto personal de Sebas con la misma cuenta de MRitmo (Supabase, proyecto Ritmo).

- **App web:** `www/index.html` (un solo archivo + `e/` emojis 3D Fluent de Microsoft, MIT, + `fonts/` Inter + `vendor/supabase.js`).
- **APK:** Capacitor 9 (`android/`), lo construye `.github/workflows/presupuesto.yml` al cambiar `presupuesto/` en `main`, firmado con la llave de MRitmo. Descarga fija: `releases/download/presupuesto-latest/MPresupuesto.apk`. Versión: `appVersion` en `package.json`.
- **mritmo.com/presupuesto:** `web.yml` copia `www/` y `web/.htaccess` (CSP que permite Supabase).
- **Dentro de Claude:** el mismo `index.html` publicado como artifact; detecta `window.claude` y usa el conector de Supabase (`execute_sql`).
- **Datos:** tablas `fin_cfg`, `fin_tx`, `fin_fijos`, `fin_metas`, `fin_days` con RLS por `user_id` (`supabase/migrations/20261213000000_presupuesto_1_tablas.sql`). Lo que registra Claude desde un chat lleva `source = 'claude'`.

## 1.2.4 · Google Pay y rastro desde el celular (17 dic 2026)

- El lector también lee los avisos de Google Pay (Google Wallet, y Google Play services cuando el aviso nombra una tarjeta). Si el banco y Google Pay avisan el mismo pago, el segundo queda como duplicado. El comercio sale del título del aviso.
- Acepta valores sin `$` ni puntos cuando van después de "monto", "valor" o "por" (Banco de Bogotá escribe "Monto: 10000").
- El lector sube su rastro solo con `fin_capture_diag` (migración `20261217000100`), sin esperar a que abras la app: último aviso leído, por qué se descartó y, si otra app avisó algo con plata, solo el nombre de esa app (nunca el texto).

## 1.2.3 · Que el lector no se pierda avisos (16 dic 2026)

- El lector ahora acepta valores sin `$` (Nequi y Bre-B escriben "Recibiste 25.000"), la palabra "recarga" (TuLlave) y las apps de Davivienda y Daviplata.
- Si Android suelta el lector de avisos (pasa en Samsung), pide reconectarlo, y la app lo vuelve a pedir cada vez que abre.
- Ajustes muestra el último aviso de banco leído y cómo dejar la batería en "Sin restricciones".
- La app guarda en `fin_cfg.capture_diag` la versión instalada y el estado del lector (sin texto de avisos), para revisarlo desde el servidor (migración `20261216000100`).

## 1.2.2 · Los avisos sí llegan y el aviso abre Por clasificar (15 dic 2026)

- Guardar en Ajustes mandaba la configuración sin `capture_hash` (ni reglas ni tasa) y borraba la llave del celular en el servidor. Desde ahí `fin_capture_add` respondía 0 y el APK daba los avisos por subidos y los borraba. Ahora `saveCfg` conserva lo que no cambia y la app vuelve a subir la huella de la llave en cada recarga si falta.
- `fin_capture_add` devuelve -1 cuando no reconoce la llave, y el APK deja los avisos en cola hasta que la llave vuelva (migración `20261215000100`).
- Tocar "¿Qué fue esto?" abre Inicio, sube lo que esté en cola y lleva a la tarjeta Por clasificar.
- Un gasto en un banco y el mismo valor como ingreso en otro, con menos de 15 minutos de diferencia, se toma como traslado entre tus cuentas y no se anota.

## 1.2.1 · La captura sí arranca (14 dic 2026)

- `BankCapture` quedaba en `null` en el APK: la app no carga `@capacitor/core` y el puente nativo (`native-bridge.js`) no trae `registerPlugin`. Por eso nunca se guardó la llave del celular (`fin_cfg.capture_hash` vacío), Ajustes decía "Actualiza la app" y no se capturó nada. Ahora llama al plugin con `Capacitor.nativePromise`.
- `applyOutbox` ya no borra `rules`, la tasa ni `capture_hash` de la configuración mientras hay cambios sin enviar.

## 1.2 · Captura automática (13 dic 2026)

- `android/app/src/main/java/com/sebas/presupuesto/BankListener.java`: `NotificationListenerService` que lee solo las notificaciones de apps de bancos (paquete contiene `bancodebogota`, `nequi`, `binance`, `bancolombia`, `todo1`) y los SMS que mencionan un banco, si hablan de plata. Las sube a `fin_capture` con `rpc/fin_capture_add` y la llave del celular (su sha256 vive en `fin_cfg.capture_hash`), y muestra "¿Qué fue esto?". Sin red quedan en cola (máx. 200).
- `CapturePlugin.java` (`BankCapture` en JS): estado, abrir "Acceso a notificaciones", "Permitir ajustes restringidos" (APK instalado fuera de Play) y permiso de notificaciones.
- `www/index.html` (`parseCap`, `processCaptures`): cualquier cliente convierte cada captura en un `fin_tx` con `pending = true`, categoría sugerida (reglas aprendidas en `fin_cfg.rules`, luego palabras clave) y USDT→COP con `open.er-api.com` (tasa guardada en `fin_cfg.rate_usd`). Descarta duplicados (mismo monto ±0,5 % en 6 min desde otra fuente). La tarjeta "Por clasificar" confirma, cambia categoría o descarta.
- Migración: `supabase/migrations/20261213000200_presupuesto_2_captura.sql`.
