-- Unscheduled, two-person goals. The chat message is a reference, never a copy of the terms.
create table social_private.shared_goals (
  id uuid primary key references social_private.chat_messages on delete cascade,
  conversation_id uuid not null references social_private.chat_conversations on delete cascade,
  version int not null default 1,
  revision int not null default 1,
  status text not null default 'pending'
    check (status in ('pending', 'active', 'completed', 'rejected', 'cancelled', 'abandoned', 'revoked')),
  low_done boolean not null default false,
  high_done boolean not null default false
);
create index shared_goals_conversation on social_private.shared_goals (conversation_id);

create table social_private.shared_goal_revisions (
  goal_id uuid references social_private.shared_goals on delete cascade,
  revision int not null,
  author_id uuid not null,
  title text not null check (char_length(title) between 1 and 120),
  description text not null check (char_length(description) <= 500),
  primary key (goal_id, revision)
);

alter table social_private.shared_goals enable row level security;
alter table social_private.shared_goal_revisions enable row level security;
revoke all on social_private.shared_goals, social_private.shared_goal_revisions from public, anon, authenticated;

create function social_private.shared_pair_open(viewer uuid, peer uuid) returns boolean
language sql stable set search_path = '' as $$
  select peer is not null and viewer <> peer and social_private.eligible(viewer)
    and social_private.eligible(peer) and social_private.friends(viewer, peer)
    and not social_private.blocked(viewer, peer)
$$;

create function social_private.revoke_pair_goals() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if old.status = 'accepted' then
    update social_private.shared_goals g set status = 'revoked', version = g.version + 1
      from social_private.chat_conversations c
      where g.conversation_id = c.id and (c.user_low, c.user_high) = (old.user_low, old.user_high)
        and g.status <> 'revoked';
  end if;
  return old;
end;
$$;
create trigger revoke_pair_goals after delete on social_private.friendships
  for each row execute function social_private.revoke_pair_goals();

-- Auth deletes friendships by cascade as supabase_auth_admin. The activity
-- trigger needs its owner's access to clean up the corresponding private rows.
alter function social_private.activity_friend_change() security definer;
revoke execute on function social_private.activity_friend_change() from public, anon, authenticated;

-- Also serves as a capability probe for APKs connected to servers without this migration.
create function public.daynu_chat_goal(p_peer uuid, p_id uuid default null) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare payload jsonb;
begin
  if not social_private.shared_pair_open(viewer, p_peer) then return null; end if;
  if p_id is null then
    return jsonb_build_object('status', 'ready', 'stage', coalesce((
      select stage from social_private.chat_conversations
      where (user_low, user_high) = (least(viewer, p_peer), greatest(viewer, p_peer))
    ), 1));
  end if;
  select jsonb_build_object(
    'status', g.status, 'version', g.version, 'revision', g.revision,
    'title', r.title, 'description', r.description, 'revision_mine', r.author_id = viewer,
    'my_done', case when viewer = c.user_low then g.low_done else g.high_done end,
    'peer_done', case when viewer = c.user_low then g.high_done else g.low_done end
  ) into payload
  from social_private.shared_goals g
  join social_private.chat_messages m on m.id = g.id
  join social_private.chat_conversations c on c.id = g.conversation_id
  join social_private.shared_goal_revisions r on r.goal_id = g.id and r.revision = g.revision
  where g.id = p_id and g.status <> 'revoked' and m.stage = c.stage and m.state = 'active'
    and (c.user_low, c.user_high) = (least(viewer, p_peer), greatest(viewer, p_peer));
  return payload;
end;
$$;

create function public.daynu_propose_chat_goal(p_peer uuid, p_id uuid, p_title text, p_description text, p_stage int) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean_title text := trim(coalesce(p_title, ''));
declare clean_description text := trim(coalesce(p_description, ''));
declare conv social_private.chat_conversations;
begin
  if p_peer is null or p_id is null or p_stage is null or viewer = p_peer
    or char_length(clean_title) not between 1 and 120 or clean_title ~ '^[[:space:]]*$' or char_length(clean_description) > 500
  then return 'unavailable'; end if;
  perform social_private.lock_pair(viewer, p_peer);
  perform 1 from social_private.profiles where user_id in (viewer, p_peer) order by user_id for share;
  if not social_private.shared_pair_open(viewer, p_peer) then return 'unavailable'; end if;
  if (public.daynu_chat_goal(p_peer) ->> 'stage')::int <> p_stage then return 'stale'; end if;
  if exists (select from social_private.chat_messages where id = p_id) then
    if exists (
      select from social_private.shared_goals g
      join social_private.shared_goal_revisions r on r.goal_id = g.id and r.revision = 1
      join social_private.chat_conversations c on c.id = g.conversation_id
      where g.id = p_id and g.status <> 'revoked' and r.author_id = viewer
        and r.title = clean_title and r.description = clean_description
        and (c.user_low, c.user_high) = (least(viewer, p_peer), greatest(viewer, p_peer))
    ) then return 'sent'; end if;
    return 'unavailable';
  end if;
  if not social_private.consume(viewer, 'chat_msg', 200) then return 'rate_limited'; end if;
  conv := social_private.ensure_chat(viewer, p_peer);
  insert into social_private.chat_messages (id, conversation_id, stage, seq, sender_id, kind, body)
    values (p_id, conv.id, conv.stage, conv.last_seq + 1, viewer, 'goal_card', '…')
    on conflict (id) do nothing;
  if not found then return 'unavailable'; end if;
  insert into social_private.shared_goals (id, conversation_id) values (p_id, conv.id);
  insert into social_private.shared_goal_revisions values (p_id, 1, viewer, clean_title, clean_description);
  update social_private.chat_conversations set last_seq = conv.last_seq + 1, last_message_at = now() where id = conv.id;
  update social_private.chat_members set last_read_seq = greatest(last_read_seq, conv.last_seq + 1)
    where conversation_id = conv.id and user_id = viewer;
  return 'sent';
end;
$$;

create function public.daynu_change_chat_goal(
  p_peer uuid, p_id uuid, p_version int, p_action text, p_title text default null, p_description text default null
) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean_title text := trim(coalesce(p_title, ''));
declare clean_description text := trim(coalesce(p_description, ''));
declare goal social_private.shared_goals;
declare author uuid;
declare mine_low boolean := viewer < p_peer;
begin
  if p_peer is null or p_id is null or p_version is null or viewer = p_peer then return 'unavailable'; end if;
  perform social_private.lock_pair(viewer, p_peer);
  perform 1 from social_private.profiles where user_id in (viewer, p_peer) order by user_id for share;
  if public.daynu_chat_goal(p_peer, p_id) is null then return 'unavailable'; end if;
  select * into goal from social_private.shared_goals where id = p_id for update;
  if goal.version <> p_version then return 'stale'; end if;
  select author_id into author from social_private.shared_goal_revisions where goal_id = p_id and revision = goal.revision;
  if goal.status = 'pending' and author <> viewer and p_action = 'counteroffer'
    and char_length(clean_title) between 1 and 120 and clean_title !~ '^[[:space:]]*$' and char_length(clean_description) <= 500
  then
    if not social_private.consume(viewer, 'chat_msg', 200) then return 'rate_limited'; end if;
    goal.revision := goal.revision + 1;
    insert into social_private.shared_goal_revisions values (p_id, goal.revision, viewer, clean_title, clean_description);
  elsif goal.status = 'pending' and author <> viewer and p_action in ('accept', 'reject') then
    goal.status := case p_action when 'accept' then 'active' else 'rejected' end;
  elsif goal.status = 'pending' and author = viewer and p_action = 'withdraw' then
    goal.status := 'cancelled';
  elsif goal.status = 'active' and p_action = 'complete'
    and not (case when mine_low then goal.low_done else goal.high_done end)
  then
    goal.low_done := goal.low_done or mine_low;
    goal.high_done := goal.high_done or not mine_low;
    if goal.low_done and goal.high_done then goal.status := 'completed'; end if;
  elsif goal.status = 'active' and p_action = 'leave' then
    goal.status := 'abandoned';
  else
    return 'unavailable';
  end if;
  update social_private.shared_goals
    set status = goal.status, revision = goal.revision, version = goal.version + 1,
      low_done = goal.low_done, high_done = goal.high_done
    where id = p_id;
  return 'updated';
end;
$$;

create or replace function public.daynu_withdraw_message(p_id uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  update social_private.chat_messages
    set state = 'withdrawn', body = '', ref_post_id = null
    where id = p_id and sender_id = viewer and state = 'active' and kind <> 'goal_card';
  return found;
end;
$$;

revoke execute on function social_private.shared_pair_open(uuid,uuid), social_private.revoke_pair_goals()
  from public, anon, authenticated;
revoke execute on function public.daynu_chat_goal(uuid,uuid), public.daynu_propose_chat_goal(uuid,uuid,text,text,int),
  public.daynu_change_chat_goal(uuid,uuid,int,text,text,text) from public, anon;
grant execute on function public.daynu_chat_goal(uuid,uuid), public.daynu_propose_chat_goal(uuid,uuid,text,text,int),
  public.daynu_change_chat_goal(uuid,uuid,int,text,text,text) to authenticated;
