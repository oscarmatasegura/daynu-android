-- Notify participants on shared goal responses, updates, and peer completion via
-- the existing social_private.activity + daynu_claim_social_push pipeline.
-- General friend posts remain excluded from activity & push notifications.
-- Respects chat muting (chat_members.muted) for shared goal push notifications.

alter table social_private.activity
  add column if not exists goal_id uuid references social_private.shared_goals on delete cascade;

alter table social_private.activity drop constraint if exists activity_kind_check;
alter table social_private.activity
  add constraint activity_kind_check
  check (kind in (
    'friend_request', 'friend_accepted', 'cheer', 'comment', 'comment_reply',
    'shared_goal_update', 'shared_goal_completed'
  ));

create index if not exists activity_goal_id on social_private.activity (goal_id) where goal_id is not null;

create or replace function social_private.activity_visible(viewer uuid, event social_private.activity) returns boolean
language sql stable set search_path = '' as $$
  select event.recipient_id = viewer and event.created_at >= now() - interval '30 days'
    and social_private.eligible(event.actor_id) and not social_private.blocked(viewer, event.actor_id)
    and case
      when event.kind = 'friend_request' then exists (
        select from social_private.friendships f
        where (f.user_low, f.user_high) = (least(viewer, event.actor_id), greatest(viewer, event.actor_id))
          and f.status = 'pending' and f.requested_by = event.actor_id
      )
      when event.kind = 'friend_accepted' then social_private.friends(viewer, event.actor_id)
      when event.kind = 'cheer' then exists (
        select from social_private.posts p
        join social_private.cheers c on c.post_id = p.id and c.user_id = event.actor_id
        where p.id = event.post_id and p.author_id = viewer and social_private.can_read_post(viewer, p)
      )
      when event.kind in ('comment', 'comment_reply') then exists (
        select from social_private.comments cm
        join social_private.posts p on p.id = cm.post_id
        where cm.id = event.comment_id and cm.author_id = event.actor_id
          and cm.state = 'active' and social_private.can_read_post(viewer, p)
          and (cm.author_id = p.author_id or social_private.friends(p.author_id, cm.author_id))
      )
      when event.kind in ('shared_goal_update', 'shared_goal_completed') then social_private.friends(viewer, event.actor_id)
        and exists (
          select from social_private.shared_goals g
          join social_private.chat_messages m on m.id = g.id
          join social_private.chat_conversations c on c.id = g.conversation_id
          where g.id = event.goal_id
            and g.status <> 'revoked'
            and m.stage = c.stage and m.state = 'active'
            and (c.user_low, c.user_high) = (least(viewer, event.actor_id), greatest(viewer, event.actor_id))
        )
      else false
    end
$$;

create or replace function social_private.activity_shared_goal_change() returns trigger
language plpgsql set search_path = '' as $$
declare
  actor uuid := auth.uid();
  conv social_private.chat_conversations;
  recipient uuid;
  event_kind text;
begin
  if actor is null or new.status = 'revoked' then
    return new;
  end if;

  select * into conv from social_private.chat_conversations where id = new.conversation_id;
  if not found or actor not in (conv.user_low, conv.user_high) then
    return new;
  end if;
  recipient := case when actor = conv.user_low then conv.user_high else conv.user_low end;

  if (actor = conv.user_low and not old.low_done and new.low_done)
    or (actor = conv.user_high and not old.high_done and new.high_done) then
    event_kind := 'shared_goal_completed';
  elsif new.revision <> old.revision or new.status <> old.status then
    event_kind := 'shared_goal_update';
  else
    return new;
  end if;

  insert into social_private.activity (recipient_id, actor_id, kind, goal_id)
  values (recipient, actor, event_kind, new.id);
  return new;
end;
$$;

drop trigger if exists activity_shared_goal_change on social_private.shared_goals;
create trigger activity_shared_goal_change
after update of status, revision, low_done, high_done on social_private.shared_goals
for each row execute function social_private.activity_shared_goal_change();

create or replace function public.daynu_activity_inbox(
  p_before_at timestamptz default null, p_before_id uuid default null, p_summary boolean default false
) returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare unseen integer;
declare items jsonb := '[]'::jsonb;
declare more boolean := false;
begin
  select count(*) into unseen from (
    select from social_private.activity a
    where a.recipient_id = viewer and a.read_at is null and a.created_at >= now() - interval '30 days'
      and social_private.activity_visible(viewer, a)
    limit 100
  ) unread;

  if not p_summary then
    with page as (
      select a.id, a.kind, a.created_at, a.actor_id, a.read_at is null as unread, p.display_name,
        p.alias as actor_alias,
        case when p.visibility = 'public' or social_private.friends(viewer, a.actor_id) then p.avatar end as avatar,
        coalesce(
          case when post.id is not null then left(post.body, 120) end,
          case when gr.title is not null then left(gr.title, 120) end
        ) as post_title
      from social_private.activity a
      join social_private.profiles p on p.user_id = a.actor_id
      left join social_private.posts post on post.id = a.post_id and post.state = 'published'
      left join social_private.shared_goals g on g.id = a.goal_id
      left join social_private.shared_goal_revisions gr on gr.goal_id = g.id and gr.revision = g.revision
      where a.recipient_id = viewer and a.created_at >= now() - interval '30 days'
        and (p_before_at is null or (a.created_at, a.id) < (p_before_at, p_before_id))
        and social_private.activity_visible(viewer, a)
      order by a.created_at desc, a.id desc limit 21
    )
    select count(*) > 20, coalesce((
      select jsonb_agg(to_jsonb(rows) order by rows.created_at desc, rows.id desc)
      from (select * from page order by created_at desc, id desc limit 20) rows
    ), '[]'::jsonb)
    into more, items from page;
  end if;
  return jsonb_build_object('unread', unseen, 'items', items, 'more', more);
end;
$$;

create or replace function social_private.activity_push_allowed(viewer uuid, event social_private.activity) returns boolean
language sql stable set search_path = '' as $$
  select case
    when event.kind in ('shared_goal_update', 'shared_goal_completed') then not exists (
      select 1
      from social_private.shared_goals g
      join social_private.chat_members cm on cm.conversation_id = g.conversation_id and cm.user_id = viewer
      where g.id = event.goal_id and cm.muted
    )
    else true
  end
$$;

create or replace function public.daynu_claim_social_push()
returns table(recipient uuid, installation uuid, category text, token text)
language plpgsql security definer set search_path = '' as $$
begin
  delete from social_private.push_deliveries d where d.claimed_at < now() - interval '1 day';

  return query
  with candidates as (
    select i.owner_id, i.installation_id, 'activity'::text as kind, a.id as event_id, a.created_at
    from social_private.push_installations i
    join social_private.activity a on a.recipient_id = i.owner_id
    where i.activity and a.read_at is null and a.created_at > now() - interval '5 minutes'
      and a.created_at >= i.refreshed_at and social_private.eligible(i.owner_id)
      and social_private.activity_visible(i.owner_id, a)
      and social_private.activity_push_allowed(i.owner_id, a)
    union all
    select i.owner_id, i.installation_id, 'messages'::text, m.id, m.created_at
    from social_private.push_installations i
    join social_private.chat_members cm on cm.user_id = i.owner_id
    join social_private.chat_conversations c on c.id = cm.conversation_id
    join social_private.chat_messages m on m.conversation_id = c.id and m.stage = c.stage
    where i.messages and not cm.muted and m.state = 'active' and m.sender_id <> i.owner_id
      and m.seq > cm.last_read_seq and m.created_at > now() - interval '5 minutes'
      and m.created_at >= i.refreshed_at
      and social_private.eligible(i.owner_id) and social_private.eligible(m.sender_id)
      and social_private.friends(i.owner_id, m.sender_id) and not social_private.blocked(i.owner_id, m.sender_id)
  ), claimed as (
    insert into social_private.push_deliveries (owner_id, installation_id, category, event_id)
    select c.owner_id, c.installation_id, c.kind, c.event_id
    from candidates c
    where not exists (
      select from social_private.push_deliveries d
      where d.owner_id = c.owner_id and d.installation_id = c.installation_id
        and d.category = c.kind and d.event_id = c.event_id
    )
    order by c.created_at, c.event_id
    limit 25
    on conflict do nothing
    returning push_deliveries.owner_id, push_deliveries.installation_id, push_deliveries.category
  )
  select distinct c.owner_id, c.installation_id, c.category, i.token
  from claimed c join social_private.push_installations i
    on (i.owner_id, i.installation_id) = (c.owner_id, c.installation_id);
end;
$$;

create or replace function social_private.has_pending_social_push() returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from social_private.activity a
    join social_private.push_installations i on i.owner_id = a.recipient_id
    where i.activity
      and a.read_at is null
      and a.created_at > now() - interval '5 minutes'
      and a.created_at >= i.refreshed_at
      and social_private.activity_push_allowed(i.owner_id, a)
      and not exists (
        select 1 from social_private.push_deliveries d
        where d.owner_id = i.owner_id
          and d.installation_id = i.installation_id
          and d.category = 'activity'
          and d.event_id = a.id
      )
  ) or exists (
    select 1
    from social_private.chat_messages m
    join social_private.chat_conversations c on c.id = m.conversation_id and m.stage = c.stage
    join social_private.chat_members cm on cm.conversation_id = c.id and cm.user_id <> m.sender_id
    join social_private.push_installations i on i.owner_id = cm.user_id
    where i.messages
      and not cm.muted
      and m.state = 'active'
      and m.seq > cm.last_read_seq
      and m.created_at > now() - interval '5 minutes'
      and m.created_at >= i.refreshed_at
      and not exists (
        select 1 from social_private.push_deliveries d
        where d.owner_id = i.owner_id
          and d.installation_id = i.installation_id
          and d.category = 'messages'
          and d.event_id = m.id
      )
  );
$$;

revoke execute on function social_private.activity_push_allowed(uuid, social_private.activity) from public, anon, authenticated;
