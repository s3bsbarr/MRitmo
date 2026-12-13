-- MPresupuesto 1.2 · Captura automática de movimientos (13 dic 2026).
--
-- El APK lee las notificaciones de las apps de los bancos (Banco de Bogotá, Nequi,
-- Binance, Bancolombia) y los SMS de bancos, y las sube aquí tal cual llegan, con
-- una llave propia del dispositivo (no con la sesión, que vive dentro de la app y
-- no la ve el servicio de Android). Cualquier cliente (APK, web, Claude) interpreta
-- después cada captura: monto, comercio, tipo y moneda, y crea un movimiento en
-- fin_tx marcado como pendiente para que Sebas diga qué fue.
--
-- Idempotente.

-- Movimientos: pendientes por clasificar, texto original y de qué banco vino.
alter table public.fin_tx add column if not exists pending boolean not null default false;
alter table public.fin_tx add column if not exists raw text;
alter table public.fin_tx add column if not exists origin text;

-- Configuración: comercio → categoría aprendidas, tasa USD→COP y la huella de la llave del dispositivo.
alter table public.fin_cfg add column if not exists rules jsonb not null default '{}'::jsonb;
alter table public.fin_cfg add column if not exists rate_usd numeric;
alter table public.fin_cfg add column if not exists rate_at timestamptz;
alter table public.fin_cfg add column if not exists capture_hash text;

create table if not exists public.fin_capture (
  id         bigint generated always as identity primary key,
  user_id    uuid not null references auth.users (id) on delete cascade,
  cap_key    text not null,
  pkg        text not null default '',
  app        text not null default '',
  title      text not null default '',
  text       text not null default '',
  posted_at  timestamptz not null default now(),
  status     text not null default 'nuevo' check (status in ('nuevo','tx','duplicado','sin_monto','ignorado')),
  tx_id      text,
  created_at timestamptz not null default now(),
  unique (user_id, cap_key)
);
create index if not exists fin_capture_new on public.fin_capture (user_id, id) where status = 'nuevo';

alter table public.fin_capture enable row level security;
drop policy if exists own_rows on public.fin_capture;
create policy own_rows on public.fin_capture for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
grant select, insert, update, delete on public.fin_capture to authenticated;
revoke all on public.fin_capture from anon;

do $$
begin
  if not exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'fin_capture') then
    alter publication supabase_realtime add table public.fin_capture;
  end if;
end $$;

-- Entrada del servicio de Android. Solo sabe la llave del dispositivo; se guarda su
-- sha256 en fin_cfg.capture_hash. Sin llave válida no hace nada. Máximo 50 por llamada.
create or replace function public.fin_capture_add(p_secret text, p_items jsonb)
returns integer
language plpgsql
security definer
set search_path = ''
as $$
declare
  uid uuid;
  n   integer;
begin
  if p_secret is null or length(p_secret) < 32 or jsonb_typeof(p_items) is distinct from 'array' then
    return 0;
  end if;
  select c.user_id into uid
    from public.fin_cfg c
   where c.capture_hash = encode(pg_catalog.sha256(convert_to(p_secret, 'UTF8')), 'hex')
   limit 1;
  if uid is null then
    return 0;
  end if;
  insert into public.fin_capture (user_id, cap_key, pkg, app, title, text, posted_at)
  select uid,
         left(coalesce(i->>'cap_key', md5(i::text)), 80),
         left(coalesce(i->>'pkg', ''), 120),
         left(coalesce(i->>'app', ''), 40),
         left(coalesce(i->>'title', ''), 300),
         left(coalesce(i->>'text', ''), 2000),
         coalesce(nullif(i->>'posted_at', '')::timestamptz, now())
    from (select value as i from jsonb_array_elements(p_items) limit 50) x
  on conflict (user_id, cap_key) do nothing;
  get diagnostics n = row_count;
  return n;
end $$;
revoke all on function public.fin_capture_add(text, jsonb) from public;
grant execute on function public.fin_capture_add(text, jsonb) to anon, authenticated;

-- Las capturas viejas ya procesadas no hacen falta después de 90 días.
do $$
begin
  if exists (select 1 from cron.job where jobname = 'fin-capture-cleanup') then
    perform cron.unschedule('fin-capture-cleanup');
  end if;
  perform cron.schedule('fin-capture-cleanup', '23 4 * * *',
    $c$delete from public.fin_capture where status <> 'nuevo' and created_at < now() - interval '90 days'$c$);
end $$;
