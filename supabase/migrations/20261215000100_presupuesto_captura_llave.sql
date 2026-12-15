-- MPresupuesto 1.2.2: fin_capture_add devuelve -1 cuando no reconoce la llave del celular,
-- para que el APK deje los avisos en cola en vez de darlos por subidos.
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
    return -1;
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
