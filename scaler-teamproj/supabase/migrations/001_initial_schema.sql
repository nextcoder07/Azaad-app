-- Azaad MVP 1.0 Initial Schema
-- Stores only user preferences, minimal session metadata, and minimal operational events.
-- Never stores raw audio, transcripts, form values, chat messages, or webpage content.

create extension if not exists pgcrypto;

-- Table A: user_preferences
create table public.user_preferences (
    user_id uuid primary key references auth.users(id) on delete cascade,
    input_language text not null default 'en' check (input_language = 'en'),
    response_language text not null default 'en' check (response_language = 'en'),
    theme text not null default 'system' check (theme in ('system', 'light', 'dark')),
    tts_speed real not null default 1.0 check (tts_speed between 0.7 and 1.4),
    silence_threshold_ms integer not null default 3500 check (silence_threshold_ms between 2500 and 5000),
    spoken_feedback boolean not null default true,
    chrome_enabled boolean not null default true,
    settings_enabled boolean not null default true,
    files_enabled boolean not null default true,
    whatsapp_enabled boolean not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

-- Table B: task_sessions
create table public.task_sessions (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users(id) on delete cascade,
    app_package text,
    status text not null check (status in (
        'ACTIVE', 'PAUSED', 'COMPLETED', 'FAILED', 'CANCELLED', 'INTERRUPTED', 'UNKNOWN'
    )),
    final_outcome text check (
        final_outcome is null or final_outcome in (
            'SUCCESS', 'FAILED', 'CANCELLED', 'INTERRUPTED', 'UNKNOWN'
        )
    ),
    started_at timestamptz not null default now(),
    ended_at timestamptz,
    unique (id, user_id)
);

-- Table C: task_events
create table public.task_events (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references auth.users(id) on delete cascade,
    session_id uuid,
    app_package text,
    workflow_id text,
    operation text not null,
    outcome text not null check (outcome in (
        'SUCCESS', 'FAILED', 'UNKNOWN', 'CANCELLED'
    )),
    error_code text,
    created_at timestamptz not null default now(),
    foreign key (session_id, user_id) references public.task_sessions(id, user_id) on delete cascade
);

-- Indexes
create index idx_task_sessions_user_started on public.task_sessions(user_id, started_at desc);
create index idx_task_events_user_created on public.task_events(user_id, created_at desc);
create index idx_task_events_session on public.task_events(session_id);

-- Automatic updated_at trigger for user_preferences
create or replace function public.set_updated_at()
returns trigger
language plpgsql
as $$
begin
    new.updated_at = now();
    return new;
end;
$$;

create trigger trg_user_preferences_updated_at
before update on public.user_preferences
for each row
execute function public.set_updated_at();

-- Enable Row Level Security on all tables
alter table public.user_preferences enable row level security;
alter table public.task_sessions enable row level security;
alter table public.task_events enable row level security;

-- Explicit permission revocations and least-privilege grants
revoke all on public.user_preferences from anon, authenticated;
revoke all on public.task_sessions from anon, authenticated;
revoke all on public.task_events from anon, authenticated;

grant select, insert, update, delete on public.user_preferences to authenticated;
grant select, insert, update, delete on public.task_sessions to authenticated;
grant select, insert, delete on public.task_events to authenticated;

-- RLS Policies: user_preferences
create policy "user_preferences_select_own"
on public.user_preferences
for select
to authenticated
using ((select auth.uid()) = user_id);

create policy "user_preferences_insert_own"
on public.user_preferences
for insert
to authenticated
with check ((select auth.uid()) = user_id);

create policy "user_preferences_update_own"
on public.user_preferences
for update
to authenticated
using ((select auth.uid()) = user_id)
with check ((select auth.uid()) = user_id);

create policy "user_preferences_delete_own"
on public.user_preferences
for delete
to authenticated
using ((select auth.uid()) = user_id);

-- RLS Policies: task_sessions
create policy "task_sessions_select_own"
on public.task_sessions
for select
to authenticated
using ((select auth.uid()) = user_id);

create policy "task_sessions_insert_own"
on public.task_sessions
for insert
to authenticated
with check ((select auth.uid()) = user_id);

create policy "task_sessions_update_own"
on public.task_sessions
for update
to authenticated
using ((select auth.uid()) = user_id)
with check ((select auth.uid()) = user_id);

create policy "task_sessions_delete_own"
on public.task_sessions
for delete
to authenticated
using ((select auth.uid()) = user_id);

-- RLS Policies: task_events
create policy "task_events_select_own"
on public.task_events
for select
to authenticated
using ((select auth.uid()) = user_id);

create policy "task_events_insert_own"
on public.task_events
for insert
to authenticated
with check ((select auth.uid()) = user_id);

create policy "task_events_delete_own"
on public.task_events
for delete
to authenticated
using ((select auth.uid()) = user_id);
