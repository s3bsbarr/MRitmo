-- MPresupuesto 1 (13 dic 2026): applied with the Supabase connector as "presupuesto_1_tablas".
-- Personal budget. Every row belongs to one user and only they can read or write it (RLS).
-- Claude (claude.ai, Supabase connector) writes here too, with source = 'claude'.

create table if not exists public.fin_cfg (
  user_id uuid primary key references auth.users(id) on delete cascade default auth.uid(),
  name text not null default '',
  income bigint not null default 0 check (income >= 0),
  cats jsonb not null default '[]'::jsonb,
  budgets jsonb not null default '{}'::jsonb,
  updated_at timestamptz not null default now()
);
create table if not exists public.fin_tx (
  id text primary key,
  user_id uuid not null references auth.users(id) on delete cascade default auth.uid(),
  type text not null check (type in ('gasto','ingreso')),
  amount bigint not null check (amount > 0),
  cat text not null,
  note text not null default '',
  date date not null default (now() at time zone 'America/Bogota')::date,
  fijo text,
  meta text,
  source text not null default 'app',
  created timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists fin_tx_user_date on public.fin_tx(user_id, date desc);
create table if not exists public.fin_fijos (
  id text primary key,
  user_id uuid not null references auth.users(id) on delete cascade default auth.uid(),
  name text not null,
  amount bigint not null check (amount > 0),
  day smallint not null default 1 check (day between 1 and 31),
  cat text not null default 'otros',
  updated_at timestamptz not null default now()
);
create index if not exists fin_fijos_user on public.fin_fijos(user_id);
create table if not exists public.fin_metas (
  id text primary key,
  user_id uuid not null references auth.users(id) on delete cascade default auth.uid(),
  name text not null,
  target bigint not null check (target > 0),
  e text not null default 'target',
  created timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index if not exists fin_metas_user on public.fin_metas(user_id);
create table if not exists public.fin_days (
  user_id uuid not null references auth.users(id) on delete cascade default auth.uid(),
  day date not null,
  nospend boolean not null default true,
  primary key (user_id, day)
);

do $$ declare t text; begin
  foreach t in array array['fin_cfg','fin_tx','fin_fijos','fin_metas','fin_days'] loop
    execute format('alter table public.%I enable row level security', t);
    execute format('drop policy if exists own_rows on public.%I', t);
    execute format('create policy own_rows on public.%I for all to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id)', t);
    execute format('grant select, insert, update, delete on public.%I to authenticated', t);
    execute format('revoke all on public.%I from anon', t);
  end loop;
end $$;

create or replace function public.fin_touch() returns trigger language plpgsql set search_path = '' as $$
begin new.updated_at := now(); return new; end $$;
do $$ declare t text; begin
  foreach t in array array['fin_cfg','fin_tx','fin_fijos','fin_metas'] loop
    execute format('drop trigger if exists touch on public.%I', t);
    execute format('create trigger touch before update on public.%I for each row execute function public.fin_touch()', t);
  end loop;
end $$;

do $$ declare t text; begin
  foreach t in array array['fin_cfg','fin_tx','fin_fijos','fin_metas','fin_days'] loop
    if not exists (select 1 from pg_publication_tables where pubname='supabase_realtime' and schemaname='public' and tablename=t) then
      execute format('alter publication supabase_realtime add table public.%I', t);
    end if;
  end loop;
end $$;
