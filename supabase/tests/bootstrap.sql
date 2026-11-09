-- Minimal stand-in for the parts of Supabase the migration relies on,
-- so the schema and its security rules are exercised in plain PostgreSQL.
create schema if not exists auth;
create table if not exists auth.users (
    id uuid primary key,
    email text,
    phone text,
    phone_confirmed_at timestamptz,
    email_confirmed_at timestamptz,
    raw_app_meta_data jsonb not null default '{}'::jsonb,
    raw_user_meta_data jsonb not null default '{}'::jsonb,
    encrypted_password text,
    last_sign_in_at timestamptz,
    banned_until timestamptz,
    created_at timestamptz default now()
);
create table if not exists auth.sessions (
    id uuid primary key,
    user_id uuid not null references auth.users (id) on delete cascade
);
create table if not exists auth.refresh_tokens (
    id bigserial primary key,
    user_id text,
    session_id uuid references auth.sessions (id) on delete cascade
);
create or replace function auth.uid() returns uuid language sql stable as $$
    select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid;
$$;
do $$ begin
    create role anon nologin;
exception when duplicate_object then null; end $$;
do $$ begin
    create role authenticated nologin;
exception when duplicate_object then null; end $$;
grant usage on schema public, auth to anon, authenticated;
grant execute on function auth.uid() to anon, authenticated;
