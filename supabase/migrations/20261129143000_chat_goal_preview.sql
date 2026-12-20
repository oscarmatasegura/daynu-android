-- Include a compact preview (title, target_date, effective status) for goal_card messages
-- in daynu_list_messages so the chat renders a readable preview box without extra round-trips.

create or replace function public.daynu_list_messages(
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
      )) as ref_unavailable,
      case when msg.state = 'active' and msg.kind = 'goal_card' then (
        select jsonb_build_object(
          'title', left(r.title, 60),
          'target_date', r.target_date,
          'status', social_private.shared_goal_effective_status(g, r)
        )
        from social_private.shared_goals g
        join social_private.shared_goal_revisions r on r.goal_id = g.id and r.revision = g.revision
        where g.id = msg.id and g.conversation_id = conv.id and g.status <> 'revoked'
      ) end as goal_preview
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
    'muted', coalesce(member.muted, false),
    'last_seq', conv.last_seq,
    'last_read_seq', coalesce(member.last_read_seq, 0),
    'items', items,
    'more', more
  );
end;
$$;
