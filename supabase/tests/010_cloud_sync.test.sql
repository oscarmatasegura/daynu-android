begin;
select plan(10);

-- Unauthenticated calls must fail
reset role;
set local role anon;
select throws_ok(
    $$select public.daynu_sync_pull(0, 50)$$,
    '42501',
    null,
    'anon cannot pull personal sync records'
);

-- Create two test users
reset role;
insert into auth.users (id, email)
values
    ('aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1', 'sync-a@example.test'),
    ('bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2', 'sync-b@example.test')
on conflict (id) do nothing;

-- User A pushes two records
set local role authenticated;
select set_config('request.jwt.claim.sub', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1', true);

select is(
    (public.daynu_sync_push(jsonb_build_array(
        jsonb_build_object(
            'entity_type', 'day',
            'entity_key', '2026-12-02',
            'payload', jsonb_build_object('date', '2026-12-02', 'note', 'Great day'),
            'payload_hash', '1111111111111111',
            'deleted', false,
            'client_updated_at', 1000
        ),
        jsonb_build_object(
            'entity_type', 'goal',
            'entity_key', 'goal-1',
            'payload', jsonb_build_object('id', 'goal-1', 'title', 'Walk'),
            'payload_hash', '2222222222222222',
            'deleted', false,
            'client_updated_at', 1000
        )
    ))->>'applied')::int,
    2,
    'User A pushes 2 records'
);

-- Stale client_updated_at is skipped (LWW conflict protection)
select is(
    (public.daynu_sync_push(jsonb_build_array(
        jsonb_build_object(
            'entity_type', 'goal',
            'entity_key', 'goal-1',
            'payload', jsonb_build_object('id', 'goal-1', 'title', 'Stale'),
            'payload_hash', '3333333333333333',
            'deleted', false,
            'client_updated_at', 500
        )
    ))->>'skipped')::int,
    1,
    'Older client_updated_at mutation is skipped'
);

-- Newer client_updated_at overwrites
select is(
    (public.daynu_sync_push(jsonb_build_array(
        jsonb_build_object(
            'entity_type', 'goal',
            'entity_key', 'goal-1',
            'payload', jsonb_build_object('id', 'goal-1', 'title', 'Walk 5km'),
            'payload_hash', '4444444444444444',
            'deleted', false,
            'client_updated_at', 2000
        )
    ))->>'applied')::int,
    1,
    'Newer client_updated_at mutation is applied'
);

-- User A pulls both records
select is(
    jsonb_array_length(public.daynu_sync_pull(0, 50)->'records'),
    2,
    'User A pulls 2 records from cursor 0'
);

-- Incremental pull after current server_seq returns 0 records
select is(
    jsonb_array_length(
        public.daynu_sync_pull((public.daynu_sync_status()->>'latest_seq')::bigint, 50)->'records'
    ),
    0,
    'Incremental pull after latest_seq returns 0 records'
);

-- Photo registration and quota tracking
select is(
    (public.daynu_sync_register_photo('11111111-1111-4111-8111-111111111111', 123456, 'abcdef1234567890')->>'quota_used_bytes')::bigint,
    123456::bigint,
    'User A registers private photo metadata'
);

select ok(
    public.daynu_sync_delete_photo('11111111-1111-4111-8111-111111111111'),
    'User A can mark photo deleted'
);

select is(
    (public.daynu_sync_status()->>'quota_used_bytes')::bigint,
    0::bigint,
    'Deleted photo frees quota'
);

-- User B is strictly isolated from User A
select set_config('request.jwt.claim.sub', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2', true);
select is(
    jsonb_array_length(public.daynu_sync_pull(0, 50)->'records'),
    0,
    'User B cannot see User A sync records'
);

select * from finish();
rollback;
