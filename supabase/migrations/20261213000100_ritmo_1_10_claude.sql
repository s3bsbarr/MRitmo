-- MRitmo 1.10 · Claude puede agregar y editar tus tareas y hábitos.
--
-- Por qué una bandeja y no escribir en user_state: el respaldo viaja como un solo
-- documento (pull → merge → push). Si Claude lo editara mientras el celular
-- sincroniza, el push del celular podría pisar el cambio. En cambio Claude deja
-- órdenes en `ritmo_inbox`; la app las aplica en el celular al sincronizar (al
-- abrir, en vivo con la app abierta, o al llegar el push con la app cerrada) y
-- las marca como aplicadas. Así el celular sigue siendo la única fuente de verdad.
--
-- Órdenes (op) y su item (jsonb):
--   add_task     {id?, title, minutes?=30, day?=hoy (YYYY-MM-DD), time? "HH:MM"}
--   update_task  {id, title?, minutes?, day?, time? ("" o null quita la hora)}
--   done_task    {id}
--   delete_task  {id}
--   add_habit    {id?, title, time? "HH:MM"}
--   delete_habit {id}
-- Cada orden nueva avisa al celular con un push (tipo claude_task, preferencia "claude").
--
-- Idempotente.

create table if not exists public.ritmo_inbox (
  id         bigint generated always as identity primary key,
  user_id    uuid not null references auth.users (id) on delete cascade default auth.uid(),
  op         text not null check (op in ('add_task','update_task','done_task','delete_task','add_habit','delete_habit')),
  item       jsonb not null default '{}'::jsonb,
  source     text not null default 'claude',
  created_at timestamptz not null default now(),
  applied_at timestamptz,
  result     text
);
create index if not exists ritmo_inbox_pending on public.ritmo_inbox (user_id, id) where applied_at is null;

alter table public.ritmo_inbox enable row level security;
drop policy if exists own_inbox on public.ritmo_inbox;
create policy own_inbox on public.ritmo_inbox for all to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
grant select, insert, update, delete on public.ritmo_inbox to authenticated;
revoke all on public.ritmo_inbox from anon;

do $$
begin
  if not exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'ritmo_inbox') then
    alter publication supabase_realtime add table public.ritmo_inbox;
  end if;
end $$;

-- Push: "Claude agregó «…»". Sin freno anti-spam (cada orden es intencional).
create or replace function public.ritmo_inbox_notify()
returns trigger language plpgsql security definer set search_path = public as $$
begin
  perform public.push_enqueue('claude_task', new.user_id, null,
    jsonb_build_object('op', new.op, 'title', coalesce(new.item->>'title', ''), 'day', new.item->>'day', 'time', new.item->>'time'),
    interval '0 seconds');
  return new;
exception when others then
  return new; -- el push es un extra: nunca impide guardar la orden
end $$;
revoke all on function public.ritmo_inbox_notify() from public, anon, authenticated;

drop trigger if exists ritmo_inbox_notify on public.ritmo_inbox;
create trigger ritmo_inbox_notify after insert on public.ritmo_inbox
  for each row execute function public.ritmo_inbox_notify();

-- Las órdenes aplicadas hace más de 30 días ya no hacen falta.
do $$
begin
  if exists (select 1 from cron.job where jobname = 'ritmo-inbox-cleanup') then
    perform cron.unschedule('ritmo-inbox-cleanup');
  end if;
  perform cron.schedule('ritmo-inbox-cleanup', '17 4 * * *',
    $c$delete from public.ritmo_inbox where applied_at < now() - interval '30 days'$c$);
end $$;
