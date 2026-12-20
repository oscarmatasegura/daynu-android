-- Store notification destinations separately from social profiles and sessions.
create table social_private.push_installations (
  owner_id uuid not null references social_private.profiles on delete cascade,
  installation_id uuid not null,
  token text not null unique check (char_length(token) between 1 and 2048 and token !~ '[[:space:]]'),
  messages boolean not null,
  activity boolean not null,
  refreshed_at timestamptz not null default now(),
  check (messages or activity),
  primary key (owner_id, installation_id)
);

alter table social_private.push_installations enable row level security;
revoke all on social_private.push_installations from public, anon, authenticated;

create function public.daynu_register_push_installation(
  p_installation uuid, p_token text, p_messages boolean, p_activity boolean
) returns boolean language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if p_installation is null or p_token is null or char_length(p_token) not between 1 and 2048
    or p_token ~ '[[:space:]]' or p_messages is null or p_activity is null
    or not (p_messages or p_activity)
  then return false; end if;

  if not social_private.consume(viewer, 'push_register', 60) then return false; end if;

  insert into social_private.push_installations (owner_id, installation_id, token, messages, activity)
    values (viewer, p_installation, p_token, p_messages, p_activity)
  on conflict (owner_id, installation_id) do update set
    token = excluded.token, messages = excluded.messages, activity = excluded.activity, refreshed_at = now();
  return true;
exception when unique_violation then
  return false;
end;
$$;

create function public.daynu_revoke_push_installation(p_installation uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := auth.uid();
begin
  if viewer is null or p_installation is null then return false; end if;
  -- Revocation also works if the account has lost eligibility since registration.
  delete from social_private.push_installations
    where owner_id = viewer and installation_id = p_installation;
  return true;
end;
$$;

revoke execute on function public.daynu_register_push_installation(uuid,text,boolean,boolean),
  public.daynu_revoke_push_installation(uuid) from public, anon, authenticated;
grant execute on function public.daynu_register_push_installation(uuid,text,boolean,boolean),
  public.daynu_revoke_push_installation(uuid) to authenticated;
