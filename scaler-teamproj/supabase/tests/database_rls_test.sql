-- Azaad Database RLS & Grant Verification Tests
-- Run inside a transaction in Supabase SQL Editor or via psql:
--   psql "$DATABASE_URL" -v ON_ERROR_STOP=1 -f supabase/tests/database_rls_test.sql
-- Uses ROLLBACK at the end so test users and rows are not persisted.

begin;

-- Create two isolated test users in auth.users
insert into auth.users (
    id,
    instance_id,
    aud,
    role,
    email,
    encrypted_password,
    email_confirmed_at,
    created_at,
    updated_at
)
values
    (
        '11111111-1111-1111-1111-111111111111',
        '00000000-0000-0000-0000-000000000000',
        'authenticated',
        'authenticated',
        'owner-test@azaad.local',
        '$2a$10$aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        now(),
        now(),
        now()
    ),
    (
        '22222222-2222-2222-2222-222222222222',
        '00000000-0000-0000-0000-000000000000',
        'authenticated',
        'authenticated',
        'other-test@azaad.local',
        '$2a$10$aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
        now(),
        now(),
        now()
    )
on conflict (id) do nothing;

-- 1. Verify unauthenticated (anon) user cannot access any table
set local role anon;
select set_config('request.jwt.claims', '{}', true);

do $$
begin
    begin
        perform 1 from public.user_preferences;
        raise exception 'FAIL: anon should not be able to select user_preferences';
    exception when insufficient_privilege then
        null;
    end;

    begin
        perform 1 from public.task_sessions;
        raise exception 'FAIL: anon should not be able to select task_sessions';
    exception when insufficient_privilege then
        null;
    end;

    begin
        perform 1 from public.task_events;
        raise exception 'FAIL: anon should not be able to select task_events';
    exception when insufficient_privilege then
        null;
    end;
end $$;

-- 2. Verify authenticated owner can insert, select, update, and delete own records
set local role authenticated;
select set_config(
    'request.jwt.claims',
    '{"sub":"11111111-1111-1111-1111-111111111111","role":"authenticated"}',
    true
);

insert into public.user_preferences (user_id, theme, tts_speed)
values ('11111111-1111-1111-1111-111111111111', 'dark', 1.1);

insert into public.task_sessions (id, user_id, app_package, status)
values ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', '11111111-1111-1111-1111-111111111111', 'com.android.chrome', 'ACTIVE');

insert into public.task_events (id, user_id, session_id, app_package, workflow_id, operation, outcome)
values (
    'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb',
    '11111111-1111-1111-1111-111111111111',
    'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
    'com.android.chrome',
    'OPEN_APP',
    'OPEN_APP',
    'SUCCESS'
);

do $$
declare
    pref_count integer;
    session_count integer;
    event_count integer;
begin
    select count(*) into pref_count from public.user_preferences where user_id = '11111111-1111-1111-1111-111111111111';
    select count(*) into session_count from public.task_sessions where user_id = '11111111-1111-1111-1111-111111111111';
    select count(*) into event_count from public.task_events where user_id = '11111111-1111-1111-1111-111111111111';

    if pref_count <> 1 or session_count <> 1 or event_count <> 1 then
        raise exception 'FAIL: authenticated owner could not read own rows';
    end if;
end $$;

update public.user_preferences
set spoken_feedback = false
where user_id = '11111111-1111-1111-1111-111111111111';

-- 3. Verify another user cannot insert with owner's user_id
select set_config(
    'request.jwt.claims',
    '{"sub":"22222222-2222-2222-2222-222222222222","role":"authenticated"}',
    true
);

do $$
begin
    begin
        insert into public.user_preferences (user_id)
        values ('11111111-1111-1111-1111-111111111111');
        raise exception 'FAIL: user 2 inserted user_preferences for user 1';
    exception when insufficient_privilege then
        null;
    end;

    begin
        insert into public.task_sessions (user_id, status)
        values ('11111111-1111-1111-1111-111111111111', 'ACTIVE');
        raise exception 'FAIL: user 2 inserted task_sessions for user 1';
    exception when insufficient_privilege then
        null;
    end;

    begin
        insert into public.task_events (user_id, session_id, operation, outcome)
        values (
            '11111111-1111-1111-1111-111111111111',
            'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa',
            'OPEN_APP',
            'SUCCESS'
        );
        raise exception 'FAIL: user 2 inserted task_events for user 1';
    exception when insufficient_privilege then
        null;
    end;
end $$;

-- 4. Verify another user cannot read, update, or delete owner's records
do $$
declare
    visible_prefs integer;
    visible_sessions integer;
    visible_events integer;
    affected_rows integer;
begin
    select count(*) into visible_prefs from public.user_preferences;
    select count(*) into visible_sessions from public.task_sessions;
    select count(*) into visible_events from public.task_events;

    if visible_prefs <> 0 or visible_sessions <> 0 or visible_events <> 0 then
        raise exception 'FAIL: user 2 observed rows belonging to user 1';
    end if;

    update public.user_preferences
    set theme = 'light'
    where user_id = '11111111-1111-1111-1111-111111111111';
    get diagnostics affected_rows = row_count;
    if affected_rows <> 0 then
        raise exception 'FAIL: user 2 updated user 1 user_preferences';
    end if;

    update public.task_sessions
    set status = 'CANCELLED'
    where id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
    get diagnostics affected_rows = row_count;
    if affected_rows <> 0 then
        raise exception 'FAIL: user 2 updated user 1 task_sessions';
    end if;

    delete from public.user_preferences
    where user_id = '11111111-1111-1111-1111-111111111111';
    get diagnostics affected_rows = row_count;
    if affected_rows <> 0 then
        raise exception 'FAIL: user 2 deleted user 1 user_preferences';
    end if;

    delete from public.task_events
    where id = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
    get diagnostics affected_rows = row_count;
    if affected_rows <> 0 then
        raise exception 'FAIL: user 2 deleted user 1 task_events';
    end if;
end $$;

-- 5. Verify owner can delete own records cleanly
select set_config(
    'request.jwt.claims',
    '{"sub":"11111111-1111-1111-1111-111111111111","role":"authenticated"}',
    true
);

delete from public.task_events where id = 'bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb';
delete from public.task_sessions where id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa';
delete from public.user_preferences where user_id = '11111111-1111-1111-1111-111111111111';

rollback;
