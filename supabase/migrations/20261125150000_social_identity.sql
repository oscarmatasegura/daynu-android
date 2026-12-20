create schema social_private;
revoke all on schema social_private from public, anon, authenticated;
grant usage on schema social_private to service_role;

create table social_private.settings (
  singleton boolean primary key default true check (singleton),
  enabled boolean not null default false,
  invited_only boolean not null default true
);
insert into social_private.settings default values;

create table social_private.members (
  user_id uuid primary key references auth.users on delete cascade
);

create table social_private.profiles (
  user_id uuid primary key references auth.users on delete cascade,
  alias text not null unique check (alias ~ '^[a-z0-9_]{3,24}$'),
  display_name text not null check (char_length(trim(display_name)) between 1 and 60),
  avatar text check (char_length(avatar) <= 1000),
  visibility text not null default 'private' check (visibility in ('private', 'public')),
  discoverable boolean not null default true,
  deleting boolean not null default false,
  created_at timestamptz not null default now()
);

create table social_private.friendships (
  user_low uuid references social_private.profiles on delete cascade,
  user_high uuid references social_private.profiles on delete cascade,
  requested_by uuid not null,
  status text not null default 'pending' check (status in ('pending', 'accepted')),
  created_at timestamptz not null default now(),
  accepted_at timestamptz,
  primary key (user_low, user_high),
  check (user_low < user_high and requested_by in (user_low, user_high)),
  check ((status = 'accepted') = (accepted_at is not null))
);
create index friendships_high_status on social_private.friendships (user_high, status);

create table social_private.blocks (
  blocker_id uuid references social_private.profiles on delete cascade,
  blocked_id uuid references social_private.profiles on delete cascade,
  created_at timestamptz not null default now(),
  primary key (blocker_id, blocked_id),
  check (blocker_id <> blocked_id)
);
create index blocks_blocked_id on social_private.blocks (blocked_id, blocker_id);

create table social_private.invitations (
  id uuid primary key default gen_random_uuid(),
  issuer_id uuid not null references social_private.profiles on delete cascade,
  code_hash bytea not null unique,
  expires_at timestamptz not null default now() + interval '7 days',
  consumed_at timestamptz,
  revoked_at timestamptz
);
create index invitations_issuer on social_private.invitations (issuer_id, expires_at);

create table social_private.rate_limits (
  user_id uuid references auth.users on delete cascade,
  action text,
  window_day date,
  attempts integer not null check (attempts > 0),
  primary key (user_id, action, window_day)
);

alter table social_private.settings enable row level security;
alter table social_private.members enable row level security;
alter table social_private.profiles enable row level security;
alter table social_private.friendships enable row level security;
alter table social_private.blocks enable row level security;
alter table social_private.invitations enable row level security;
alter table social_private.rate_limits enable row level security;
grant select, update on social_private.settings to service_role;
grant select, insert, delete on social_private.members to service_role;

create function social_private.eligible(viewer uuid) returns boolean
language sql stable set search_path = '' as $$
  select exists (select from auth.users where id = viewer) and exists (
    select from social_private.settings s
    where s.enabled and (not s.invited_only or exists (
      select from social_private.members m where m.user_id = viewer
    ))
  ) and not exists (select from social_private.profiles where user_id = viewer and deleting)
$$;

create function social_private.actor(needs_profile boolean default true) returns uuid
language plpgsql stable set search_path = '' as $$
declare viewer uuid := auth.uid();
begin
  if not social_private.eligible(viewer) then
    raise exception 'social_unavailable' using errcode = '42501';
  end if;
  if needs_profile and not exists (select from social_private.profiles where user_id = viewer) then
    raise exception 'profile_required' using errcode = '42501';
  end if;
  return viewer;
end;
$$;

create function social_private.consume(viewer uuid, operation text, maximum integer) returns boolean
language plpgsql set search_path = '' as $$
declare accepted integer;
begin
  insert into social_private.rate_limits (user_id, action, window_day, attempts)
    values (viewer, operation, (now() at time zone 'UTC')::date, 1)
    on conflict (user_id, action, window_day) do update
      set attempts = social_private.rate_limits.attempts + 1
      where social_private.rate_limits.attempts < maximum
    returning attempts into accepted;
  return accepted is not null;
end;
$$;

create function social_private.blocked(first_user uuid, second_user uuid) returns boolean
language sql stable set search_path = '' as $$
  select exists (select from social_private.blocks where
    (blocker_id, blocked_id) in ((first_user, second_user), (second_user, first_user)))
$$;

create function social_private.friends(first_user uuid, second_user uuid) returns boolean
language sql stable set search_path = '' as $$
  select exists (select from social_private.friendships where
    user_low = least(first_user, second_user) and user_high = greatest(first_user, second_user)
    and status = 'accepted')
$$;

create function social_private.lock_pair(first_user uuid, second_user uuid) returns void
language sql set search_path = '' as $$
  select pg_catalog.pg_advisory_xact_lock(
    pg_catalog.hashtextextended(least(first_user, second_user)::text || greatest(first_user, second_user)::text, 0)
  )
$$;

create function public.daynu_social_status() returns jsonb
language sql stable security definer set search_path = '' as $$
  select jsonb_build_object(
    'enabled', coalesce((select enabled from social_private.settings), false),
    'eligible', social_private.eligible(auth.uid()),
    'has_profile', exists(select from social_private.profiles where user_id = auth.uid() and not deleting)
  )
$$;

create function public.daynu_save_profile(
  p_alias text, p_display_name text, p_avatar text, p_visibility text, p_discoverable boolean
) returns uuid
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor(false);
begin
  insert into social_private.profiles (user_id, alias, display_name, avatar, visibility, discoverable)
  values (viewer, lower(trim(p_alias)), trim(p_display_name), p_avatar, p_visibility, p_discoverable)
  on conflict (user_id) do update set alias = excluded.alias, display_name = excluded.display_name,
    avatar = excluded.avatar, visibility = excluded.visibility, discoverable = excluded.discoverable
  where not social_private.profiles.deleting;
  if not found then raise exception 'profile_unavailable' using errcode = '42501'; end if;
  return viewer;
end;
$$;

create function public.daynu_find_alias(p_alias text) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare matched jsonb;
begin
  if not social_private.consume(viewer, 'alias', 20) then
    return jsonb_build_object('status', 'rate_limited');
  end if;
  select jsonb_build_object('status', 'found', 'user_id', user_id, 'alias', alias)
    into matched from social_private.profiles
    where alias = lower(trim(p_alias)) and discoverable and not deleting and user_id <> viewer
    and social_private.eligible(user_id) and not social_private.blocked(viewer, user_id);
  return coalesce(matched, jsonb_build_object('status', 'unavailable'));
end;
$$;

create function public.daynu_get_profile(p_user uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare result jsonb;
begin
  select jsonb_build_object('user_id', user_id, 'alias', alias, 'display_name', display_name,
    'avatar', avatar, 'visibility', visibility, 'discoverable', case when viewer = user_id then discoverable end)
  into result from social_private.profiles
  where user_id = p_user and not deleting and social_private.eligible(user_id)
    and not social_private.blocked(viewer, user_id)
    and (user_id = viewer or visibility = 'public' or social_private.friends(viewer, user_id));
  return result;
end;
$$;

create function social_private.request_friend(viewer uuid, target uuid) returns text
language plpgsql set search_path = '' as $$
declare relation text;
begin
  if target is null or viewer = target then return 'unavailable'; end if;
  perform social_private.lock_pair(viewer, target);
  if social_private.blocked(viewer, target) or not social_private.eligible(target)
    or not exists (select from social_private.profiles where user_id = target and not deleting)
  then return 'unavailable'; end if;
  select status into relation from social_private.friendships
    where user_low = least(viewer, target) and user_high = greatest(viewer, target);
  if relation is not null then return relation; end if;
  insert into social_private.friendships (user_low, user_high, requested_by)
    values (least(viewer, target), greatest(viewer, target), viewer);
  return 'pending';
end;
$$;

create function public.daynu_request_friend(p_user uuid) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if not social_private.consume(viewer, 'request', 10) then return 'rate_limited'; end if;
  if not exists (select from social_private.profiles where user_id = p_user and discoverable) then
    return 'unavailable';
  end if;
  return social_private.request_friend(viewer, p_user);
end;
$$;

create function public.daynu_list_friends() returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(jsonb_build_object(
    'user_id', p.user_id, 'alias', p.alias, 'display_name', p.display_name,
    'status', f.status, 'incoming', f.requested_by <> auth.uid()
  ) order by f.created_at desc), '[]'::jsonb)
  from social_private.friendships f
  join social_private.profiles p on p.user_id = case when f.user_low = auth.uid() then f.user_high else f.user_low end
  where social_private.eligible(auth.uid()) and auth.uid() in (f.user_low, f.user_high)
    and not p.deleting and social_private.eligible(p.user_id)
    and not social_private.blocked(auth.uid(), p.user_id)
$$;

create function public.daynu_change_friend(p_user uuid, p_action text) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare relation social_private.friendships;
begin
  if p_user is null or viewer = p_user then return false; end if;
  perform social_private.lock_pair(viewer, p_user);
  select * into relation from social_private.friendships
    where user_low = least(viewer, p_user) and user_high = greatest(viewer, p_user);
  if not found then return false; end if;
  if p_action = 'accept' and relation.status = 'pending' and relation.requested_by = p_user
    and social_private.eligible(p_user) and not social_private.blocked(viewer, p_user)
  then
    update social_private.friendships set status = 'accepted', accepted_at = now()
      where user_low = relation.user_low and user_high = relation.user_high;
    return true;
  elsif (p_action = 'remove' and relation.status = 'accepted')
    or (p_action = 'reject' and relation.status = 'pending' and relation.requested_by = p_user)
    or (p_action = 'cancel' and relation.status = 'pending' and relation.requested_by = viewer)
  then
    delete from social_private.friendships where user_low = relation.user_low and user_high = relation.user_high;
    return true;
  end if;
  return false;
end;
$$;

create function public.daynu_set_block(p_user uuid, p_blocked boolean) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if p_user is null or viewer = p_user then return false; end if;
  perform social_private.lock_pair(viewer, p_user);
  if p_blocked then
    if not exists (select from social_private.profiles where user_id = p_user) then return false; end if;
    insert into social_private.blocks (blocker_id, blocked_id) values (viewer, p_user) on conflict do nothing;
    delete from social_private.friendships where user_low = least(viewer, p_user) and user_high = greatest(viewer, p_user);
  else
    delete from social_private.blocks where blocker_id = viewer and blocked_id = p_user;
  end if;
  return true;
end;
$$;

create function public.daynu_list_blocks() returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(jsonb_build_object('user_id', p.user_id, 'alias', p.alias) order by p.alias), '[]'::jsonb)
  from social_private.blocks b join social_private.profiles p on p.user_id = b.blocked_id
  where b.blocker_id = auth.uid() and social_private.eligible(auth.uid())
$$;

create function public.daynu_create_invitation() returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare code text;
begin
  if not social_private.consume(viewer, 'invite', 10) then return null; end if;
  code := encode(extensions.gen_random_bytes(16), 'hex');
  insert into social_private.invitations (issuer_id, code_hash)
    values (viewer, sha256(convert_to(code, 'UTF8')));
  return code;
end;
$$;

create function public.daynu_redeem_invitation(p_code text) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare invitation social_private.invitations;
declare result text;
begin
  if not social_private.consume(viewer, 'request', 10) then return 'rate_limited'; end if;
  if p_code is null or lower(trim(p_code)) !~ '^[0-9a-f]{32}$' then return 'unavailable'; end if;
  select * into invitation from social_private.invitations
    where code_hash = sha256(convert_to(lower(trim(p_code)), 'UTF8'))
    and consumed_at is null and revoked_at is null and expires_at > now()
    for update;
  if not found then return 'unavailable'; end if;
  result := social_private.request_friend(viewer, invitation.issuer_id);
  if result in ('pending', 'accepted') then
    update social_private.invitations set consumed_at = now() where id = invitation.id;
  end if;
  return result;
end;
$$;

create function public.daynu_revoke_invitations() returns void
language sql security definer set search_path = '' as $$
  update social_private.invitations set revoked_at = now()
    where issuer_id = social_private.actor() and consumed_at is null and revoked_at is null
$$;

revoke execute on all functions in schema social_private from public, anon, authenticated;
revoke execute on function public.daynu_social_status() from public;
grant execute on function public.daynu_social_status() to anon, authenticated;
revoke execute on function public.daynu_save_profile(text,text,text,text,boolean),
  public.daynu_find_alias(text), public.daynu_get_profile(uuid), public.daynu_request_friend(uuid),
  public.daynu_list_friends(), public.daynu_change_friend(uuid,text), public.daynu_set_block(uuid,boolean),
  public.daynu_list_blocks(), public.daynu_create_invitation(), public.daynu_redeem_invitation(text),
  public.daynu_revoke_invitations() from public, anon, authenticated;
grant execute on function public.daynu_save_profile(text,text,text,text,boolean),
  public.daynu_find_alias(text), public.daynu_get_profile(uuid), public.daynu_request_friend(uuid),
  public.daynu_list_friends(), public.daynu_change_friend(uuid,text), public.daynu_set_block(uuid,boolean),
  public.daynu_list_blocks(), public.daynu_create_invitation(), public.daynu_redeem_invitation(text),
  public.daynu_revoke_invitations() to authenticated;
