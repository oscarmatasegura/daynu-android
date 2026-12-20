-- DAYNU-SOCIAL-CHAT (v0.11 — Daynu Connect):
-- 1:1 private conversations between accepted friends with canonical pairs, block-reset stages,
-- cursor pagination, quotes, post references with revalidated visibility, muting, unread counts,
-- and goal_card discriminator prepared for v0.12.

create table social_private.chat_conversations (
  id uuid primary key default gen_random_uuid(),
  user_low uuid not null references social_private.profiles on delete cascade,
  user_high uuid not null references social_private.profiles on delete cascade,
  stage integer not null default 1 check (stage >= 1),
  last_seq bigint not null default 0 check (last_seq >= 0),
  last_message_at timestamptz,
  created_at timestamptz not null default now(),
  unique (user_low, user_high),
  check (user_low < user_high)
);

create table social_private.chat_members (
  conversation_id uuid not null references social_private.chat_conversations on delete cascade,
  user_id uuid not null references social_private.profiles on delete cascade,
  last_read_seq bigint not null default 0 check (last_read_seq >= 0),
  muted boolean not null default false,
  primary key (conversation_id, user_id)
);

create table social_private.chat_messages (
  id uuid primary key,
  conversation_id uuid not null references social_private.chat_conversations on delete cascade,
  stage integer not null check (stage >= 1),
  seq bigint not null check (seq >= 1),
  sender_id uuid not null references social_private.profiles on delete cascade,
  kind text not null default 'text' check (kind in ('text', 'post_ref', 'goal_card')),
  body text not null default '',
  reply_to_id uuid references social_private.chat_messages on delete set null,
  ref_post_id uuid references social_private.posts on delete set null,
  state text not null default 'active' check (state in ('active', 'withdrawn')),
  created_at timestamptz not null default now(),
  unique (conversation_id, stage, seq),
  check (
    state <> 'active'
    or (kind = 'post_ref' and ref_post_id is not null and char_length(trim(body)) <= 500)
    or (kind <> 'post_ref' and char_length(trim(body)) between 1 and 1000)
  )
);

alter table social_private.chat_conversations enable row level security;
alter table social_private.chat_members enable row level security;
alter table social_private.chat_messages enable row level security;

create index chat_conv_low on social_private.chat_conversations (user_low, last_message_at desc);
create index chat_conv_high on social_private.chat_conversations (user_high, last_message_at desc);
create index chat_messages_page on social_private.chat_messages (conversation_id, stage, seq desc);
create index chat_messages_sender on social_private.chat_messages (sender_id);

alter table social_private.reports
  add column message_id uuid references social_private.chat_messages on delete set null;

-- Permanently close the active chat stage on block (future friendship opens a clean stage).
create function social_private.close_pair_chat_stage(first_user uuid, second_user uuid) returns void
language plpgsql set search_path = '' as $$
declare conv_id uuid;
begin
  select id into conv_id from social_private.chat_conversations
    where user_low = least(first_user, second_user) and user_high = greatest(first_user, second_user)
    for update;
  if not found then return; end if;
  delete from social_private.chat_messages where conversation_id = conv_id;
  update social_private.chat_conversations
    set stage = stage + 1, last_seq = 0, last_message_at = null
    where id = conv_id;
  update social_private.chat_members set last_read_seq = 0 where conversation_id = conv_id;
end;
$$;

create or replace function public.daynu_set_block(p_user uuid, p_blocked boolean) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if p_user is null or viewer = p_user then return false; end if;
  perform social_private.lock_pair(viewer, p_user);
  if p_blocked then
    if not exists (select from social_private.profiles where user_id = p_user) then return false; end if;
    insert into social_private.blocks (blocker_id, blocked_id) values (viewer, p_user) on conflict do nothing;
    delete from social_private.friendships where user_low = least(viewer, p_user) and user_high = greatest(viewer, p_user);
    perform social_private.clear_pair_cheers(viewer, p_user);
    perform social_private.close_pair_chat_stage(viewer, p_user);
  else
    delete from social_private.blocks where blocker_id = viewer and blocked_id = p_user;
  end if;
  return true;
end;
$$;

create or replace function public.daynu_begin_account_delete(p_user uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare item uuid;
begin
  update social_private.profiles set deleting = true where user_id = p_user;
  delete from social_private.cheers where user_id = p_user;
  update social_private.comments set state = 'withdrawn', body = '', edited_at = now() where author_id = p_user;
  delete from social_private.chat_messages m
    using social_private.chat_conversations c
    where m.conversation_id = c.id and p_user in (c.user_low, c.user_high);
  update social_private.chat_conversations
    set stage = stage + 1, last_seq = 0, last_message_at = null
    where p_user in (user_low, user_high);
  update social_private.posts set state = 'withdrawn' where author_id = p_user;
  for item in select id from social_private.posts where author_id = p_user loop
    perform social_private.queue_media(item, p_user);
  end loop;
  insert into social_private.cleanup_jobs (kind, target_id, owner_id)
    values ('account', p_user, p_user) on conflict do nothing;
end;
$$;

create function social_private.ensure_chat(first_user uuid, second_user uuid)
returns social_private.chat_conversations
language plpgsql set search_path = '' as $$
declare low_id uuid := least(first_user, second_user);
declare high_id uuid := greatest(first_user, second_user);
declare conv social_private.chat_conversations;
begin
  insert into social_private.chat_conversations (user_low, user_high)
    values (low_id, high_id)
    on conflict (user_low, user_high) do nothing;
  select * into conv from social_private.chat_conversations
    where user_low = low_id and user_high = high_id for update;
  insert into social_private.chat_members (conversation_id, user_id)
    values (conv.id, low_id), (conv.id, high_id)
    on conflict (conversation_id, user_id) do nothing;
  return conv;
end;
$$;

create function public.daynu_open_chat(p_peer uuid) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare conv social_private.chat_conversations;
declare member social_private.chat_members;
begin
  if p_peer is null or p_peer = viewer then return null; end if;
  perform social_private.lock_pair(viewer, p_peer);
  if not social_private.friends(viewer, p_peer) or social_private.blocked(viewer, p_peer)
    or not social_private.eligible(p_peer)
  then return null; end if;
  conv := social_private.ensure_chat(viewer, p_peer);
  select * into member from social_private.chat_members where conversation_id = conv.id and user_id = viewer;
  return jsonb_build_object(
    'id', conv.id,
    'peer_id', p_peer,
    'stage', conv.stage,
    'last_seq', conv.last_seq,
    'last_read_seq', member.last_read_seq,
    'muted', member.muted
  );
end;
$$;

create function public.daynu_list_chats() returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(to_jsonb(row_data) order by row_data.last_message_at desc nulls last, row_data.peer_id asc), '[]'::jsonb)
  from (
    select
      c.id,
      peer.user_id as peer_id,
      peer.alias,
      peer.display_name,
      peer.avatar,
      c.stage,
      c.last_seq,
      c.last_message_at,
      m.last_read_seq,
      m.muted,
      (
        select count(*)::integer from social_private.chat_messages msg
        where msg.conversation_id = c.id and msg.stage = c.stage
          and msg.seq > m.last_read_seq and msg.sender_id <> auth.uid() and msg.state = 'active'
      ) as unread_count,
      (
        select jsonb_build_object(
          'id', last_msg.id,
          'sender_id', last_msg.sender_id,
          'kind', last_msg.kind,
          'body', case when last_msg.state = 'active' then last_msg.body else '' end,
          'state', last_msg.state,
          'created_at', last_msg.created_at
        )
        from social_private.chat_messages last_msg
        where last_msg.conversation_id = c.id and last_msg.stage = c.stage
        order by last_msg.seq desc limit 1
      ) as last_message
    from social_private.chat_conversations c
    join social_private.chat_members m on m.conversation_id = c.id and m.user_id = auth.uid()
    join social_private.profiles peer on peer.user_id = case when c.user_low = auth.uid() then c.user_high else c.user_low end
    where social_private.eligible(auth.uid())
      and auth.uid() in (c.user_low, c.user_high)
      and not peer.deleting and social_private.eligible(peer.user_id)
      and social_private.friends(auth.uid(), peer.user_id)
      and not social_private.blocked(auth.uid(), peer.user_id)
      and c.last_seq > 0
  ) row_data
$$;

create function public.daynu_list_messages(
  p_peer uuid, p_before_seq bigint default null
) returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare conv social_private.chat_conversations;
declare member social_private.chat_members;
declare items jsonb := '[]'::jsonb;
declare more boolean := false;
begin
  if p_peer is null or p_peer = viewer
    or not social_private.friends(viewer, p_peer)
    or social_private.blocked(viewer, p_peer)
    or not social_private.eligible(p_peer)
  then
    return jsonb_build_object('available', false, 'items', '[]'::jsonb, 'more', false);
  end if;

  select * into conv from social_private.chat_conversations
    where user_low = least(viewer, p_peer) and user_high = greatest(viewer, p_peer);
  if not found then
    return jsonb_build_object('available', true, 'muted', false, 'last_seq', 0, 'last_read_seq', 0, 'items', '[]'::jsonb, 'more', false);
  end if;
  select * into member from social_private.chat_members where conversation_id = conv.id and user_id = viewer;

  with page as (
    select
      msg.id,
      msg.seq,
      msg.sender_id,
      msg.kind,
      case when msg.state = 'active' then msg.body else '' end as body,
      msg.state,
      msg.created_at,
      case when msg.reply_to_id is not null then (
        select jsonb_build_object(
          'id', q.id,
          'sender_id', q.sender_id,
          'body', case when q.state = 'active' then left(q.body, 140) else '' end,
          'state', q.state
        )
        from social_private.chat_messages q
        where q.id = msg.reply_to_id and q.conversation_id = conv.id and q.stage = conv.stage
      ) end as reply_to,
      case when msg.state = 'active' and msg.kind = 'post_ref' and msg.ref_post_id is not null then (
        select jsonb_build_object(
          'id', rp.id,
          'author_id', rp.author_id,
          'display_name', ra.display_name,
          'alias', ra.alias,
          'body', left(rp.body, 160),
          'goal_kind', rp.goal_kind,
          'has_photo', rp.wants_photo
        )
        from social_private.posts rp
        join social_private.profiles ra on ra.user_id = rp.author_id
        where rp.id = msg.ref_post_id and social_private.can_read_post(viewer, rp)
      ) end as ref_post,
      (msg.state = 'active' and msg.kind = 'post_ref' and (
        msg.ref_post_id is null or not exists (
          select from social_private.posts rp where rp.id = msg.ref_post_id and social_private.can_read_post(viewer, rp)
        )
      )) as ref_unavailable
    from social_private.chat_messages msg
    where msg.conversation_id = conv.id and msg.stage = conv.stage
      and (p_before_seq is null or msg.seq < p_before_seq)
    order by msg.seq desc
    limit 31
  )
  select count(*) > 30, coalesce((
    select jsonb_agg(to_jsonb(rows) order by rows.seq asc)
    from (select * from page order by seq desc limit 30) rows
  ), '[]'::jsonb)
  into more, items from page;

  return jsonb_build_object(
    'available', true,
    'conversation_id', conv.id,
    'stage', conv.stage,
    'muted', coalesce(member.muted, false),
    'last_seq', conv.last_seq,
    'last_read_seq', coalesce(member.last_read_seq, 0),
    'items', items,
    'more', more
  );
end;
$$;

create function public.daynu_send_message(
  p_id uuid, p_peer uuid, p_body text default '', p_reply_to uuid default null, p_ref_post uuid default null
) returns jsonb language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean text := trim(coalesce(p_body, ''));
declare msg_kind text := case when p_ref_post is not null then 'post_ref' else 'text' end;
declare conv social_private.chat_conversations;
declare existing social_private.chat_messages;
declare post_row social_private.posts;
declare inserted social_private.chat_messages;
begin
  if p_id is null or p_peer is null or p_peer = viewer then
    return jsonb_build_object('status', 'unavailable');
  end if;
  if msg_kind = 'text' and char_length(clean) not between 1 and 1000 then
    return jsonb_build_object('status', 'unavailable');
  end if;
  if msg_kind = 'post_ref' and char_length(clean) > 500 then
    return jsonb_build_object('status', 'unavailable');
  end if;

  perform social_private.lock_pair(viewer, p_peer);

  select * into existing from social_private.chat_messages where id = p_id;
  if found then
    if existing.sender_id = viewer and existing.kind = msg_kind and existing.body = clean
      and existing.reply_to_id is not distinct from p_reply_to
      and existing.ref_post_id is not distinct from p_ref_post
    then
      return jsonb_build_object('status', 'sent', 'id', existing.id, 'seq', existing.seq, 'created_at', existing.created_at);
    end if;
    return jsonb_build_object('status', 'unavailable');
  end if;

  if not social_private.friends(viewer, p_peer) or social_private.blocked(viewer, p_peer)
    or not social_private.eligible(p_peer)
  then
    return jsonb_build_object('status', 'unavailable');
  end if;

  if p_ref_post is not null then
    select * into post_row from social_private.posts where id = p_ref_post;
    if not found or not social_private.can_read_post(viewer, post_row) or not social_private.can_read_post(p_peer, post_row) then
      return jsonb_build_object('status', 'unavailable');
    end if;
  end if;

  conv := social_private.ensure_chat(viewer, p_peer);

  if p_reply_to is not null and not exists (
    select from social_private.chat_messages q
    where q.id = p_reply_to and q.conversation_id = conv.id and q.stage = conv.stage
  ) then
    return jsonb_build_object('status', 'unavailable');
  end if;

  if not social_private.consume(viewer, 'chat_msg', 200) then
    return jsonb_build_object('status', 'rate_limited');
  end if;

  insert into social_private.chat_messages (id, conversation_id, stage, seq, sender_id, kind, body, reply_to_id, ref_post_id)
    values (p_id, conv.id, conv.stage, conv.last_seq + 1, viewer, msg_kind, clean, p_reply_to, p_ref_post)
    returning * into inserted;

  update social_private.chat_conversations
    set last_seq = inserted.seq, last_message_at = inserted.created_at
    where id = conv.id;
  update social_private.chat_members
    set last_read_seq = greatest(last_read_seq, inserted.seq)
    where conversation_id = conv.id and user_id = viewer;

  return jsonb_build_object('status', 'sent', 'id', inserted.id, 'seq', inserted.seq, 'created_at', inserted.created_at);
end;
$$;

create function public.daynu_withdraw_message(p_id uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if p_id is null then return false; end if;
  update social_private.chat_messages
    set state = 'withdrawn', body = '', ref_post_id = null
    where id = p_id and sender_id = viewer and state = 'active';
  return found;
end;
$$;

create function public.daynu_mark_chat_read(p_peer uuid, p_seq bigint) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare conv social_private.chat_conversations;
begin
  if p_peer is null or p_seq is null or p_seq < 0
    or not social_private.friends(viewer, p_peer) or social_private.blocked(viewer, p_peer)
  then return false; end if;
  select * into conv from social_private.chat_conversations
    where user_low = least(viewer, p_peer) and user_high = greatest(viewer, p_peer);
  if not found then return false; end if;
  update social_private.chat_members
    set last_read_seq = greatest(last_read_seq, least(p_seq, conv.last_seq))
    where conversation_id = conv.id and user_id = viewer;
  return found;
end;
$$;

create function public.daynu_set_chat_muted(p_peer uuid, p_muted boolean) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare conv social_private.chat_conversations;
begin
  if p_peer is null or p_muted is null or p_peer = viewer then return false; end if;
  perform social_private.lock_pair(viewer, p_peer);
  if not social_private.friends(viewer, p_peer) or social_private.blocked(viewer, p_peer) then return false; end if;
  conv := social_private.ensure_chat(viewer, p_peer);
  update social_private.chat_members set muted = p_muted where conversation_id = conv.id and user_id = viewer;
  return found;
end;
$$;

create function public.daynu_report_message(p_id uuid, p_reason text) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare msg social_private.chat_messages;
declare conv social_private.chat_conversations;
begin
  if p_id is null or p_reason not in ('harassment', 'privacy', 'unsafe', 'spam', 'other') then
    return false;
  end if;
  select * into msg from social_private.chat_messages where id = p_id;
  if not found or msg.state <> 'active' or msg.sender_id = viewer then return false; end if;
  select * into conv from social_private.chat_conversations where id = msg.conversation_id;
  if not found or conv.stage <> msg.stage or viewer not in (conv.user_low, conv.user_high) then return false; end if;
  if not social_private.friends(conv.user_low, conv.user_high) or social_private.blocked(conv.user_low, conv.user_high) then
    return false;
  end if;
  if not social_private.consume(viewer, 'report', 10) then return false; end if;
  insert into social_private.reports (reporter_id, subject_id, message_id, reason)
    values (viewer, msg.sender_id, msg.id, p_reason);
  return true;
end;
$$;

revoke execute on function social_private.close_pair_chat_stage(uuid, uuid),
  social_private.ensure_chat(uuid, uuid) from public, anon, authenticated;
revoke execute on function public.daynu_open_chat(uuid),
  public.daynu_list_chats(),
  public.daynu_list_messages(uuid, bigint),
  public.daynu_send_message(uuid, uuid, text, uuid, uuid),
  public.daynu_withdraw_message(uuid),
  public.daynu_mark_chat_read(uuid, bigint),
  public.daynu_set_chat_muted(uuid, boolean),
  public.daynu_report_message(uuid, text)
  from public, anon, authenticated;
grant execute on function public.daynu_open_chat(uuid),
  public.daynu_list_chats(),
  public.daynu_list_messages(uuid, bigint),
  public.daynu_send_message(uuid, uuid, text, uuid, uuid),
  public.daynu_withdraw_message(uuid),
  public.daynu_mark_chat_read(uuid, bigint),
  public.daynu_set_chat_muted(uuid, boolean),
  public.daynu_report_message(uuid, text)
  to authenticated;
