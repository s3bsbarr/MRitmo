# MPresupuesto

Presupuesto personal de Sebas con la misma cuenta de MRitmo (Supabase, proyecto Ritmo).

- **App web:** `www/index.html` (un solo archivo + `e/` emojis 3D Fluent de Microsoft, MIT, + `fonts/` Inter + `vendor/supabase.js`).
- **APK:** Capacitor 9 (`android/`), lo construye `.github/workflows/presupuesto.yml` al cambiar `presupuesto/` en `main`, firmado con la llave de MRitmo. Descarga fija: `releases/download/presupuesto-latest/MPresupuesto.apk`. Versión: `appVersion` en `package.json`.
- **mritmo.com/presupuesto:** `web.yml` copia `www/` y `web/.htaccess` (CSP que permite Supabase).
- **Dentro de Claude:** el mismo `index.html` publicado como artifact; detecta `window.claude` y usa el conector de Supabase (`execute_sql`).
- **Datos:** tablas `fin_cfg`, `fin_tx`, `fin_fijos`, `fin_metas`, `fin_days` con RLS por `user_id` (`supabase/migrations/20261213000000_presupuesto_1_tablas.sql`). Lo que registra Claude desde un chat lleva `source = 'claude'`.
