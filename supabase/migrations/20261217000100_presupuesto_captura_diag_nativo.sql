-- MPresupuesto 1.2.4: el lector de avisos del celular sube su propio rastro (sin texto de avisos)
-- con la llave del celular, sin esperar a que se abra la app. Se mezcla con fin_cfg.capture_diag.
create or replace function public.fin_capture_diag(p_secret text, p_diag jsonb)
returns integer
language plpgsql
security definer
set search_path = ''
as $$
declare
  n integer;
begin
  if p_secret is null or length(p_secret) < 32 or jsonb_typeof(p_diag) is distinct from 'object'
     or length(p_diag::text) > 2000 then
    return 0;
  end if;
  update public.fin_cfg c
     set capture_diag = coalesce(c.capture_diag, '{}'::jsonb) || p_diag
   where c.capture_hash = encode(pg_catalog.sha256(convert_to(p_secret, 'UTF8')), 'hex');
  get diagnostics n = row_count;
  return case when n = 0 then -1 else n end;
end $$;

revoke all on function public.fin_capture_diag(text, jsonb) from public;
grant execute on function public.fin_capture_diag(text, jsonb) to anon, authenticated;
