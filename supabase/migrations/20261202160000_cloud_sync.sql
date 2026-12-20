-- DAYNU-CLOUD-SYNC: Optional private per-account cloud sync for Daynu personal data & photos.
-- Offline-first, owner-only RLS, incremental server_seq cursor, LWW conflict resolution, and photo quota tracking.
-- NOTE: Do NOT apply remotely without explicit owner authorization.

create schema if not exists sync_private;
revoke all on schema sync_private from public, anon, authenticated;

create sequence if not exists sync_private.record_seq;

create table if not exists sync_private.records (
    user_id uuid not null references auth.users(id) on delete cascade,
    entity_type text not null check (
        entity_type in (
            'cut_rule',
            'preferences',
            'personal_profile',
            'reminder_settings',
            'day',
            'goal',
            'period_goal',
            'photo',
            'month_cover',
            'highlight'
        )
    ),
    entity_key text not null check (char_length(entity_key) between 1 and 128),
    payload jsonb not null default '{}'::jsonb check (pg_column_size(payload) <= 32768),
    payload_hash text not null check (char_length(payload_hash) between 16 and 128),
    deleted boolean not null default false,
    client_updated_at bigint not null check (client_updated_at >= 0),
    server_seq bigint not null default nextval('sync_private.record_seq'),
    updated_at timestamptz not null default now(),
    primary key (user_id, entity_type, entity_key)
);

create index if not exists sync_records_user_seq_idx
    on sync_private.records (user_id, server_seq);

alter table sync_private.records enable row level security;
alter table sync_private.records force row level security;

create table if not exists sync_private.photo_objects (
    user_id uuid not null references auth.users(id) on delete cascade,
    photo_id uuid not null,
    storage_path text not null check (char_length(storage_path) between 1 and 256),
    size_bytes integer not null check (size_bytes > 0 and size_bytes <= 2097152),
    sha256 text not null check (char_length(sha256) between 16 and 128),
    deleted boolean not null default false,
    updated_at timestamptz not null default now(),
    primary key (user_id, photo_id)
);

create index if not exists sync_photo_objects_user_active_idx
    on sync_private.photo_objects (user_id)
    where not deleted;

alter table sync_private.photo_objects enable row level security;
alter table sync_private.photo_objects force row level security;

-- Private storage bucket for personal memory photos (owner-only RLS, max 2 MB per compressed JPEG).
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('daynu-personal', 'daynu-personal', false, 2097152, array['image/jpeg'])
on conflict (id) do update
set public = excluded.public,
    file_size_limit = excluded.file_size_limit,
    allowed_mime_types = excluded.allowed_mime_types;

drop policy if exists daynu_personal_select_own on storage.objects;
create policy daynu_personal_select_own on storage.objects
    for select to authenticated
    using (
        bucket_id = 'daynu-personal'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists daynu_personal_insert_own on storage.objects;
create policy daynu_personal_insert_own on storage.objects
    for insert to authenticated
    with check (
        bucket_id = 'daynu-personal'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists daynu_personal_update_own on storage.objects;
create policy daynu_personal_update_own on storage.objects
    for update to authenticated
    using (
        bucket_id = 'daynu-personal'
        and (storage.foldername(name))[1] = auth.uid()::text
    )
    with check (
        bucket_id = 'daynu-personal'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

drop policy if exists daynu_personal_delete_own on storage.objects;
create policy daynu_personal_delete_own on storage.objects
    for delete to authenticated
    using (
        bucket_id = 'daynu-personal'
        and (storage.foldername(name))[1] = auth.uid()::text
    );

-- Helper: per-user photo storage quota (250 MB).
create or replace function sync_private.photo_quota_limit_bytes()
returns bigint
language sql
immutable
as $$
    select 262144000::bigint;
$$;

-- Incremental pull of personal records after a given server_seq cursor.
create or replace function public.daynu_sync_pull(
    p_after_seq bigint default 0,
    p_limit integer default 500
)
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public, sync_private
as $$
declare
    v_user uuid := auth.uid();
    v_limit integer := least(greatest(coalesce(p_limit, 500), 1), 1000);
    v_after bigint := greatest(coalesce(p_after_seq, 0), 0);
    v_records jsonb;
    v_max_seq bigint;
    v_count integer;
    v_has_more boolean;
    v_quota_used bigint;
begin
    if v_user is null then
        raise exception 'Authentication required' using errcode = '42501';
    end if;

    with batch as (
        select entity_type, entity_key, payload, payload_hash, deleted, client_updated_at, server_seq
        from sync_private.records
        where user_id = v_user
          and server_seq > v_after
        order by server_seq asc
        limit v_limit + 1
    ),
    page as (
        select * from batch order by server_seq asc limit v_limit
    )
    select
        coalesce(
            jsonb_agg(
                jsonb_build_object(
                    'entity_type', entity_type,
                    'entity_key', entity_key,
                    'payload', payload,
                    'payload_hash', payload_hash,
                    'deleted', deleted,
                    'client_updated_at', client_updated_at,
                    'server_seq', server_seq
                )
                order by server_seq asc
            ),
            '[]'::jsonb
        ),
        coalesce(max(server_seq), v_after),
        (select count(*) from batch) > v_limit
    into v_records, v_max_seq, v_has_more
    from page;

    select coalesce(sum(size_bytes), 0)
    into v_quota_used
    from sync_private.photo_objects
    where user_id = v_user and not deleted;

    return jsonb_build_object(
        'server_seq', v_max_seq,
        'has_more', coalesce(v_has_more, false),
        'records', v_records,
        'quota_used_bytes', v_quota_used,
        'quota_limit_bytes', sync_private.photo_quota_limit_bytes()
    );
end;
$$;

-- Incremental push of up to 200 mutations with server-side LWW conflict resolution.
create or replace function public.daynu_sync_push(
    p_mutations jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public, sync_private
as $$
declare
    v_user uuid := auth.uid();
    v_item jsonb;
    v_type text;
    v_key text;
    v_payload jsonb;
    v_hash text;
    v_deleted boolean;
    v_client_ts bigint;
    v_existing_ts bigint;
    v_applied integer := 0;
    v_skipped integer := 0;
    v_seq bigint := 0;
begin
    if v_user is null then
        raise exception 'Authentication required' using errcode = '42501';
    end if;

    if p_mutations is null or jsonb_typeof(p_mutations) <> 'array' then
        raise exception 'Mutations must be a JSON array' using errcode = '22023';
    end if;

    if jsonb_array_length(p_mutations) > 200 then
        raise exception 'Too many mutations in one batch (max 200)' using errcode = '22023';
    end if;

    for v_item in select value from jsonb_array_elements(p_mutations)
    loop
        v_type := trim(coalesce(v_item->>'entity_type', ''));
        v_key := trim(coalesce(v_item->>'entity_key', ''));
        v_payload := coalesce(v_item->'payload', '{}'::jsonb);
        v_hash := trim(coalesce(v_item->>'payload_hash', ''));
        v_deleted := coalesce((v_item->>'deleted')::boolean, false);
        v_client_ts := coalesce((v_item->>'client_updated_at')::bigint, 0);

        select client_updated_at
        into v_existing_ts
        from sync_private.records
        where user_id = v_user
          and entity_type = v_type
          and entity_key = v_key
        for update;

        if not found or v_client_ts >= v_existing_ts then
            insert into sync_private.records (
                user_id, entity_type, entity_key, payload, payload_hash, deleted, client_updated_at, server_seq, updated_at
            ) values (
                v_user, v_type, v_key, v_payload, v_hash, v_deleted, v_client_ts, nextval('sync_private.record_seq'), now()
            )
            on conflict (user_id, entity_type, entity_key) do update
            set payload = excluded.payload,
                payload_hash = excluded.payload_hash,
                deleted = excluded.deleted,
                client_updated_at = excluded.client_updated_at,
                server_seq = excluded.server_seq,
                updated_at = now()
            returning server_seq into v_seq;
            v_applied := v_applied + 1;
        else
            v_skipped := v_skipped + 1;
        end if;
    end loop;

    if v_seq = 0 then
        select coalesce(max(server_seq), 0)
        into v_seq
        from sync_private.records
        where user_id = v_user;
    end if;

    return jsonb_build_object(
        'applied', v_applied,
        'skipped', v_skipped,
        'server_seq', v_seq
    );
end;
$$;

-- Register an uploaded private photo and enforce per-user storage quota.
create or replace function public.daynu_sync_register_photo(
    p_photo_id uuid,
    p_size_bytes integer,
    p_sha256 text
)
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public, sync_private
as $$
declare
    v_user uuid := auth.uid();
    v_used bigint;
    v_existing integer := 0;
    v_limit bigint := sync_private.photo_quota_limit_bytes();
    v_path text;
begin
    if v_user is null then
        raise exception 'Authentication required' using errcode = '42501';
    end if;

    if p_photo_id is null or p_size_bytes is null or p_size_bytes <= 0 or p_size_bytes > 2097152 then
        raise exception 'Invalid photo metadata' using errcode = '22023';
    end if;

    select coalesce(sum(size_bytes), 0)
    into v_used
    from sync_private.photo_objects
    where user_id = v_user and not deleted;

    select coalesce(size_bytes, 0)
    into v_existing
    from sync_private.photo_objects
    where user_id = v_user and photo_id = p_photo_id and not deleted;

    if (v_used - coalesce(v_existing, 0) + p_size_bytes) > v_limit then
        raise exception 'Personal cloud photo quota exceeded' using errcode = '53100';
    end if;

    v_path := v_user::text || '/' || p_photo_id::text || '.jpg';

    insert into sync_private.photo_objects (user_id, photo_id, storage_path, size_bytes, sha256, deleted, updated_at)
    values (v_user, p_photo_id, v_path, p_size_bytes, trim(p_sha256), false, now())
    on conflict (user_id, photo_id) do update
    set storage_path = excluded.storage_path,
        size_bytes = excluded.size_bytes,
        sha256 = excluded.sha256,
        deleted = false,
        updated_at = now();

    return jsonb_build_object(
        'storage_path', v_path,
        'quota_used_bytes', v_used - coalesce(v_existing, 0) + p_size_bytes,
        'quota_limit_bytes', v_limit
    );
end;
$$;

-- Mark a private photo deleted in metadata (object is deleted via Storage API by owner).
create or replace function public.daynu_sync_delete_photo(
    p_photo_id uuid
)
returns boolean
language plpgsql
security definer
set search_path = pg_catalog, public, sync_private
as $$
declare
    v_user uuid := auth.uid();
begin
    if v_user is null then
        raise exception 'Authentication required' using errcode = '42501';
    end if;

    update sync_private.photo_objects
    set deleted = true, updated_at = now()
    where user_id = v_user and photo_id = p_photo_id;

    return true;
end;
$$;

-- Lightweight summary for Settings -> Cloud Sync status.
create or replace function public.daynu_sync_status()
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public, sync_private
as $$
declare
    v_user uuid := auth.uid();
    v_records bigint;
    v_latest_seq bigint;
    v_photos bigint;
    v_quota_used bigint;
begin
    if v_user is null then
        raise exception 'Authentication required' using errcode = '42501';
    end if;

    select count(*) filter (where not deleted), coalesce(max(server_seq), 0)
    into v_records, v_latest_seq
    from sync_private.records
    where user_id = v_user;

    select count(*), coalesce(sum(size_bytes), 0)
    into v_photos, v_quota_used
    from sync_private.photo_objects
    where user_id = v_user and not deleted;

    return jsonb_build_object(
        'record_count', coalesce(v_records, 0),
        'photo_count', coalesce(v_photos, 0),
        'latest_seq', coalesce(v_latest_seq, 0),
        'quota_used_bytes', coalesce(v_quota_used, 0),
        'quota_limit_bytes', sync_private.photo_quota_limit_bytes()
    );
end;
$$;

revoke all on function public.daynu_sync_pull(bigint, integer) from public, anon;
revoke all on function public.daynu_sync_push(jsonb) from public, anon;
revoke all on function public.daynu_sync_register_photo(uuid, integer, text) from public, anon;
revoke all on function public.daynu_sync_delete_photo(uuid) from public, anon;
revoke all on function public.daynu_sync_status() from public, anon;

grant execute on function public.daynu_sync_pull(bigint, integer) to authenticated;
grant execute on function public.daynu_sync_push(jsonb) to authenticated;
grant execute on function public.daynu_sync_register_photo(uuid, integer, text) to authenticated;
grant execute on function public.daynu_sync_delete_photo(uuid) to authenticated;
grant execute on function public.daynu_sync_status() to authenticated;
