-- A direct share is a copy addressed to one accepted friend. Its original chat
-- message controls recipient access and revocation.
alter table social_private.posts drop constraint posts_audience_check;
alter table social_private.posts add column direct_recipient uuid;
alter table social_private.posts add constraint posts_audience_check check (
  (audience in ('friends', 'daynu') and direct_recipient is null)
  or (audience = 'direct' and direct_recipient is not null and direct_recipient <> author_id)
);

create or replace function social_private.can_read_post(viewer uuid, item social_private.posts) returns boolean
language sql stable set search_path = '' as $$
  select item.state = 'published' and social_private.eligible(viewer)
    and exists (select from social_private.profiles where user_id = viewer)
    and social_private.eligible(item.author_id)
    and not social_private.blocked(viewer, item.author_id)
    and (
      viewer = item.author_id or (
        social_private.friends(viewer, item.author_id) and (
          item.audience <> 'direct' or (
            viewer = item.direct_recipient and exists (
              select from social_private.chat_messages m
              join social_private.chat_conversations c on c.id = m.conversation_id
              where m.id = item.id and m.ref_post_id = item.id and m.sender_id = item.author_id
                and m.stage = c.stage and m.state = 'active'
                and (c.user_low, c.user_high) = (least(viewer, item.author_id), greatest(viewer, item.author_id))
            )
          )
        )
      )
    )
$$;

create function public.daynu_prepare_direct_post(
  p_id uuid, p_peer uuid, p_body text, p_goal_kind text, p_photo boolean
) returns text language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
begin
  if p_id is null or p_peer is null or p_peer = viewer
    or not social_private.friends(viewer, p_peer)
    or social_private.blocked(viewer, p_peer) or not social_private.eligible(p_peer)
  then return 'unavailable'; end if;
  perform 1 from social_private.profiles where user_id = viewer and not deleting for update;
  if not found then return 'unavailable'; end if;
  select * into item from social_private.posts where id = p_id;
  if found then
    if item.author_id <> viewer or item.audience <> 'direct'
      or item.direct_recipient <> p_peer or item.body is distinct from trim(p_body)
      or item.goal_kind is distinct from p_goal_kind or item.wants_photo is distinct from p_photo
    then return 'unavailable'; end if;
    return item.state;
  end if;
  if not social_private.consume(viewer, 'post', 5) then return 'rate_limited'; end if;
  insert into social_private.posts (id, author_id, body, goal_kind, audience, direct_recipient, wants_photo)
    values (p_id, viewer, trim(p_body), p_goal_kind, 'direct', p_peer, p_photo) on conflict do nothing;
  if not found then return 'unavailable'; end if;
  return 'draft';
end;
$$;

create function public.daynu_send_direct_post(p_id uuid) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
declare peer uuid;
declare result text;
declare conv social_private.chat_conversations;
declare msg social_private.chat_messages;
begin
  select * into item from social_private.posts where id = p_id and author_id = viewer and audience = 'direct';
  if not found then return 'unavailable'; end if;
  peer := item.direct_recipient;
  perform social_private.lock_pair(viewer, peer);
  if not social_private.friends(viewer, peer) or social_private.blocked(viewer, peer)
    or not social_private.eligible(peer)
  then return 'unavailable'; end if;

  select * into msg from social_private.chat_messages where id = p_id;
  if found then
    if msg.sender_id = viewer and msg.ref_post_id = p_id and msg.state = 'active' then return 'sent'; end if;
    return 'unavailable';
  end if;
  if not social_private.consume(viewer, 'chat_msg', 200) then return 'rate_limited'; end if;

  result := public.daynu_publish_post(p_id);
  if result <> 'published' then return result; end if;
  conv := social_private.ensure_chat(viewer, peer);
  insert into social_private.chat_messages (id, conversation_id, stage, seq, sender_id, kind, body, ref_post_id)
    values (p_id, conv.id, conv.stage, conv.last_seq + 1, viewer, 'post_ref', '', p_id)
    returning * into msg;
  update social_private.chat_conversations
    set last_seq = msg.seq, last_message_at = msg.created_at where id = conv.id;
  update social_private.chat_members
    set last_read_seq = greatest(last_read_seq, msg.seq)
    where conversation_id = conv.id and user_id = viewer;
  return 'sent';
end;
$$;

create function social_private.revoke_direct_post() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if old.ref_post_id = old.id and (tg_op = 'DELETE' or new.state = 'withdrawn') then
    update social_private.posts set state = 'withdrawn'
      where id = old.id and audience = 'direct' and author_id = old.sender_id and state = 'published';
    if found then perform social_private.queue_media(old.id, old.sender_id); end if;
  end if;
  return null;
end;
$$;

create trigger revoke_direct_post after update of state or delete on social_private.chat_messages
for each row execute function social_private.revoke_direct_post();

create function public.daynu_chat_post(p_message uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare payload jsonb;
begin
  select jsonb_build_object(
    'id', p.id, 'author_id', p.author_id, 'alias', a.alias, 'display_name', a.display_name,
    'avatar', a.avatar, 'body', p.body, 'goal_kind', p.goal_kind, 'audience', p.audience,
    'published_at', p.published_at, 'has_photo', p.wants_photo, 'comments_enabled', p.comments_enabled,
    'cheered_by_me', exists (select from social_private.cheers ch where ch.post_id = p.id and ch.user_id = viewer)
  ) into payload
  from social_private.chat_messages m
  join social_private.chat_conversations c on c.id = m.conversation_id
  join social_private.posts p on p.id = m.ref_post_id
  join social_private.profiles a on a.user_id = p.author_id
  where m.id = p_message and m.kind = 'post_ref' and m.state = 'active' and m.stage = c.stage
    and viewer in (c.user_low, c.user_high)
    and social_private.friends(c.user_low, c.user_high) and not social_private.blocked(c.user_low, c.user_high)
    and social_private.eligible(c.user_low) and social_private.eligible(c.user_high)
    and social_private.can_read_post(viewer, p);
  return payload;
end;
$$;

create or replace function public.daynu_list_posts(
  p_author uuid, p_before_at timestamptz default null, p_before_id uuid default null
) returns jsonb language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(to_jsonb(page) order by page.published_at desc, page.id desc), '[]'::jsonb)
  from (
    select p.id, p.author_id, a.alias, a.display_name, a.avatar, p.body, p.goal_kind, p.audience,
      p.published_at, p.wants_photo as has_photo, p.comments_enabled,
      (
        select count(*)::integer from social_private.comments c
        left join social_private.comments r on r.id = c.parent_id
        where c.post_id = p.id and c.state = 'active'
          and social_private.can_read_comment(auth.uid(), c, p)
          and (c.parent_id is null or social_private.can_read_comment(auth.uid(), r, p))
      ) as comment_count,
      exists (
        select from social_private.cheers c where c.post_id = p.id and c.user_id = auth.uid()
      ) as cheered_by_me,
      case when p.author_id = auth.uid() then coalesce((
        select jsonb_agg(jsonb_build_object(
          'user_id', cp.user_id,
          'alias', cp.alias,
          'display_name', cp.display_name,
          'avatar', cp.avatar
        ) order by c.created_at desc)
        from social_private.cheers c
        join social_private.profiles cp on cp.user_id = c.user_id
        where c.post_id = p.id and not cp.deleting
          and social_private.can_read_post(cp.user_id, p)
      ), '[]'::jsonb) else '[]'::jsonb end as cheers
    from social_private.posts p join social_private.profiles a on a.user_id = p.author_id
    where p.state = 'published' and p.audience <> 'direct' and social_private.can_read_post(auth.uid(), p)
      and (
        (p_author is not null and p.author_id = p_author)
        or (p_author is null and social_private.friends(auth.uid(), p.author_id))
      )
      and (p_before_at is null or (p.published_at, p.id) < (p_before_at, p_before_id))
    order by p.published_at desc, p.id desc
    limit 20
  ) page
$$;

revoke execute on function social_private.revoke_direct_post() from public, anon, authenticated;
revoke execute on function public.daynu_prepare_direct_post(uuid,uuid,text,text,boolean),
  public.daynu_send_direct_post(uuid), public.daynu_chat_post(uuid) from public, anon, authenticated;
grant execute on function public.daynu_prepare_direct_post(uuid,uuid,text,text,boolean),
  public.daynu_send_direct_post(uuid), public.daynu_chat_post(uuid) to authenticated;
