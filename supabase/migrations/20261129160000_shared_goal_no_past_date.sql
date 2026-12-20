-- Reject past civil dates on new proposals and counteroffers. Existing revisions stay valid.

create or replace function public.daynu_propose_chat_goal(
  p_peer uuid,
  p_id uuid,
  p_title text,
  p_description text,
  p_stage int,
  p_target_date date default null,
  p_target_zone text default null,
  p_target_at timestamptz default null
) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean_title text := trim(coalesce(p_title, ''));
declare clean_description text := trim(coalesce(p_description, ''));
declare clean_zone text := nullif(trim(coalesce(p_target_zone, '')), '');
declare conv social_private.chat_conversations;
begin
  if p_peer is null or p_id is null or p_stage is null or viewer = p_peer
    or char_length(clean_title) not between 1 and 120 or clean_title ~ '^[[:space:]]*$' or char_length(clean_description) > 500
  then return 'unavailable'; end if;

  if p_target_date is null and (clean_zone is not null or p_target_at is not null) then
    return 'unavailable';
  end if;
  if p_target_date is not null and not social_private.valid_iana_zone(clean_zone) then
    return 'unavailable';
  end if;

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
        and r.target_date is not distinct from p_target_date
        and r.target_zone is not distinct from clean_zone
        and r.target_at is not distinct from p_target_at
        and (c.user_low, c.user_high) = (least(viewer, p_peer), greatest(viewer, p_peer))
    ) then return 'sent'; end if;
    return 'unavailable';
  end if;

  if p_target_date < (statement_timestamp() at time zone clean_zone)::date then
    return 'past_date';
  end if;
  if not social_private.consume(viewer, 'chat_msg', 200) then return 'rate_limited'; end if;
  conv := social_private.ensure_chat(viewer, p_peer);
  insert into social_private.chat_messages (id, conversation_id, stage, seq, sender_id, kind, body)
    values (p_id, conv.id, conv.stage, conv.last_seq + 1, viewer, 'goal_card', '…')
    on conflict (id) do nothing;
  if not found then return 'unavailable'; end if;

  insert into social_private.shared_goals (id, conversation_id) values (p_id, conv.id);
  insert into social_private.shared_goal_revisions (goal_id, revision, author_id, title, description, target_date, target_zone, target_at)
    values (p_id, 1, viewer, clean_title, clean_description, p_target_date, clean_zone, p_target_at);

  update social_private.chat_conversations set last_seq = conv.last_seq + 1, last_message_at = now() where id = conv.id;
  update social_private.chat_members set last_read_seq = greatest(last_read_seq, conv.last_seq + 1)
    where conversation_id = conv.id and user_id = viewer;
  return 'sent';
end;
$$;

create or replace function public.daynu_change_chat_goal(
  p_peer uuid,
  p_id uuid,
  p_version int,
  p_action text,
  p_title text default null,
  p_description text default null,
  p_target_date date default null,
  p_target_zone text default null,
  p_target_at timestamptz default null
) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean_title text := trim(coalesce(p_title, ''));
declare clean_description text := trim(coalesce(p_description, ''));
declare clean_zone text := nullif(trim(coalesce(p_target_zone, '')), '');
declare goal social_private.shared_goals;
declare rev social_private.shared_goal_revisions;
declare eff_status text;
declare mine_low boolean := viewer < p_peer;
begin
  if p_peer is null or p_id is null or p_version is null or viewer = p_peer then return 'unavailable'; end if;
  perform social_private.lock_pair(viewer, p_peer);
  perform 1 from social_private.profiles where user_id in (viewer, p_peer) order by user_id for share;
  if public.daynu_chat_goal(p_peer, p_id) is null then return 'unavailable'; end if;

  select * into goal from social_private.shared_goals where id = p_id for update;
  if goal.version <> p_version then return 'stale'; end if;
  select * into rev from social_private.shared_goal_revisions where goal_id = p_id and revision = goal.revision;
  eff_status := social_private.shared_goal_effective_status(goal, rev);

  if eff_status = 'expired' then
    update social_private.shared_goals set status = 'expired', version = goal.version + 1, updated_at = now() where id = p_id;
    return 'unavailable';
  end if;

  if eff_status = 'pending' and rev.author_id <> viewer and p_action = 'counteroffer'
    and char_length(clean_title) between 1 and 120 and clean_title !~ '^[[:space:]]*$' and char_length(clean_description) <= 500
  then
    if p_target_date is null and (clean_zone is not null or p_target_at is not null) then return 'unavailable'; end if;
    if p_target_date is not null and not social_private.valid_iana_zone(clean_zone) then return 'unavailable'; end if;
    if p_target_date < (statement_timestamp() at time zone clean_zone)::date then
      return 'past_date';
    end if;
    if not social_private.consume(viewer, 'chat_msg', 200) then return 'rate_limited'; end if;
    goal.revision := goal.revision + 1;
    insert into social_private.shared_goal_revisions (goal_id, revision, author_id, title, description, target_date, target_zone, target_at)
      values (p_id, goal.revision, viewer, clean_title, clean_description, p_target_date, clean_zone, p_target_at);
  elsif eff_status = 'pending' and rev.author_id <> viewer and p_action in ('accept', 'reject') then
    goal.status := case p_action when 'accept' then 'active' else 'rejected' end;
    if p_action = 'accept' then goal.accepted_at := now(); end if;
  elsif eff_status = 'pending' and rev.author_id = viewer and p_action = 'withdraw' then
    goal.status := 'cancelled';
  elsif eff_status = 'active' and p_action = 'complete'
    and not (case when mine_low then goal.low_done else goal.high_done end)
  then
    goal.low_done := goal.low_done or mine_low;
    goal.high_done := goal.high_done or not mine_low;
    if goal.low_done and goal.high_done then
      goal.status := 'completed';
      goal.completed_at := now();
    end if;
  elsif eff_status in ('active', 'scheduled') and p_action = 'leave' then
    goal.status := 'abandoned';
  else
    return 'unavailable';
  end if;

  update social_private.shared_goals
    set status = goal.status, revision = goal.revision, version = goal.version + 1,
      low_done = goal.low_done, high_done = goal.high_done,
      accepted_at = goal.accepted_at, completed_at = goal.completed_at, updated_at = now()
    where id = p_id;
  return 'updated';
end;
$$;
