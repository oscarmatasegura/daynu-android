begin;
select plan(4);

-- Verify entity_type check constraint accepts 'routine' and 'routine_skip' after 20261213190000_cloud_sync_routines.sql
select ok(
    exists (
        select 1
        from pg_constraint con
        join pg_class rel on rel.oid = con.conrelid
        join pg_namespace nsp on nsp.oid = rel.relnamespace
        where nsp.nspname = 'sync_private'
          and rel.relname = 'records'
          and con.conname = 'records_entity_type_check'
          and pg_get_constraintdef(con.oid) like '%''routine''%'
          and pg_get_constraintdef(con.oid) like '%''routine_skip''%'
    ),
    'records_entity_type_check includes routine and routine_skip'
);

do $$
declare
    v_uid uuid := gen_random_uuid();
begin
    insert into auth.users (id, email) values (v_uid, 'routine-sync@example.invalid');
    perform set_config('request.jwt.claim.sub', v_uid::text, true);
    perform set_config('request.jwt.claims', json_build_object('sub', v_uid::text, 'role', 'authenticated')::text, true);
    perform set_config('role', 'authenticated', true);
end
$$;

select is(
    (public.daynu_sync_push(jsonb_build_array(
        jsonb_build_object(
            'entity_type', 'routine',
            'entity_key', 'r-1',
            'payload', jsonb_build_object('id', 'r-1', 'title', 'Leer', 'daysMask', 127, 'active', true, 'createdAt', 100),
            'payload_hash', '11111111111111111111111111111111',
            'deleted', false,
            'client_updated_at', 1000
        ),
        jsonb_build_object(
            'entity_type', 'routine_skip',
            'entity_key', 'r-1:2026-12-13',
            'payload', jsonb_build_object('routineId', 'r-1', 'day', '2026-12-13'),
            'payload_hash', '22222222222222222222222222222222',
            'deleted', false,
            'client_updated_at', 1001
        )
    ))->>'applied')::int,
    2,
    'daynu_sync_push accepts routine and routine_skip records'
);

select is(
    jsonb_array_length(public.daynu_sync_pull(0, 100)->'records'),
    2,
    'daynu_sync_pull returns pushed routine and routine_skip records'
);

select throws_ok(
    $$select public.daynu_sync_push(jsonb_build_array(
        jsonb_build_object(
            'entity_type', 'invalid_type',
            'entity_key', 'x',
            'payload', '{}'::jsonb,
            'payload_hash', '33333333333333333333333333333333',
            'deleted', false,
            'client_updated_at', 1002
        )
    ))$$,
    '23514',
    null,
    'unknown entity_type still rejected by check constraint'
);

select * from finish();
rollback;
