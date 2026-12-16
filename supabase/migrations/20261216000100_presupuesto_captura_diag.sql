-- MPresupuesto 1.2.3: la app guarda aquí la versión instalada y el estado del lector de avisos
-- (si Android lo tiene conectado, cuándo leyó el último aviso de banco y qué respondió el servidor).
-- No guarda el texto de ningún aviso.
alter table public.fin_cfg add column if not exists capture_diag jsonb;
