create table social_private.activity (
  id uuid primary key default gen_random_uuid(),
  recipient_id uuid not null references social_private.profiles on delete cascade,
  actor_id uuid not null references social_private.profiles on delete cascade,
  kind text not null check (kind in ('friend_request', 'friend_accepted', 'cheer')),
  post_id uuid references social_private.posts on delete cascade,
  created_at timestamptz not null default now(),
  read_at timestamptz,
  check (recipient_id <> actor_id),
  check ((kind = 'cheer') = (post_id is not null))
);

alter table social_private.activity enable row level security;
create index activity_inbox on social_private.activity (recipient_id, created_at desc, id desc);
create index activity_actor on social_private.activity (actor_id);
create index activity_expiry on social_private.activity (created_at);
create unique index activity_cheer_once on social_private.activity (post_id, actor_id) where kind = 'cheer';

create function social_private.activity_friend_change() returns trigger
language plpgsql set search_path = '' as $$
declare other uuid;
begin
  if tg_op = 'DELETE' then
    delete from social_private.activity a where a.kind in ('friend_request', 'friend_accepted')
      and a.recipient_id in (old.user_low, old.user_high) and a.actor_id in (old.user_low, old.user_high);
    return old;
  end if;

  other := case when new.requested_by = new.user_low then new.user_high else new.user_low end;
  if tg_op = 'INSERT' and new.status = 'pending' then
    insert into social_private.activity (recipient_id, actor_id, kind)
    values (other, new.requested_by, 'friend_request');
  elsif tg_op = 'UPDATE' and old.status = 'pending' and new.status = 'accepted' then
    delete from social_private.activity where recipient_id = other and actor_id = new.requested_by and kind = 'friend_request';
    insert into social_private.activity (recipient_id, actor_id, kind)
    values (new.requested_by, other, 'friend_accepted');
  end if;
  return new;
end;
$$;

create trigger activity_friend_change after insert or update of status or delete on social_private.friendships
for each row execute function social_private.activity_friend_change();

create function social_private.activity_cheer_insert() returns trigger
language plpgsql set search_path = '' as $$
begin
  insert into social_private.activity (recipient_id, actor_id, kind, post_id)
    select p.author_id, new.user_id, 'cheer', p.id from social_private.posts p
    where p.id = new.post_id and p.author_id <> new.user_id
    on conflict do nothing;
  return new;
end;
$$;

create trigger activity_cheer_insert after insert on social_private.cheers
for each row execute function social_private.activity_cheer_insert();

create function social_private.activity_visible(viewer uuid, event social_private.activity) returns boolean
language sql stable set search_path = '' as $$
  select event.recipient_id = viewer and event.created_at >= now() - interval '30 days'
    and social_private.eligible(event.actor_id) and not social_private.blocked(viewer, event.actor_id)
    and case event.kind
      when 'friend_request' then exists (
        select from social_private.friendships f
        where (f.user_low, f.user_high) = (least(viewer, event.actor_id), greatest(viewer, event.actor_id))
          and f.status = 'pending' and f.requested_by = event.actor_id
      )
      when 'friend_accepted' then social_private.friends(viewer, event.actor_id)
      when 'cheer' then exists (
        select from social_private.posts p
        join social_private.cheers c on c.post_id = p.id and c.user_id = event.actor_id
        where p.id = event.post_id and p.author_id = viewer
          and social_private.can_read_post(viewer, p) and social_private.can_read_post(event.actor_id, p)
      )
      else false
    end
$$;

create function public.daynu_activity_inbox(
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
        case when p.visibility = 'public' or social_private.friends(viewer, a.actor_id) then p.avatar end as avatar
      from social_private.activity a join social_private.profiles p on p.user_id = a.actor_id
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

create function public.daynu_mark_activity(p_event uuid default null) returns void
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  update social_private.activity a set read_at = now()
    where a.recipient_id = viewer and a.read_at is null and a.created_at >= now() - interval '30 days'
    and (p_event is null or a.id = p_event) and social_private.activity_visible(viewer, a);
end;
$$;

create function public.daynu_activity_post(p_event uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare result jsonb;
begin
  select jsonb_build_object('id', p.id, 'author_id', p.author_id, 'display_name', author.display_name,
    'alias', author.alias, 'avatar', author.avatar, 'body', p.body, 'goal_kind', p.goal_kind,
    'audience', p.audience, 'published_at', p.published_at, 'has_photo', p.wants_photo)
  into result
  from social_private.activity a join social_private.posts p on p.id = a.post_id
  join social_private.profiles author on author.user_id = p.author_id
  where a.id = p_event and a.recipient_id = viewer and a.kind = 'cheer'
    and social_private.activity_visible(viewer, a);
  return result;
end;
$$;

revoke execute on function social_private.activity_friend_change(), social_private.activity_cheer_insert(),
  social_private.activity_visible(uuid, social_private.activity) from public, anon, authenticated;
revoke execute on function public.daynu_activity_inbox(timestamptz,uuid,boolean),
  public.daynu_mark_activity(uuid), public.daynu_activity_post(uuid) from public, anon, authenticated;
grant execute on function public.daynu_activity_inbox(timestamptz,uuid,boolean),
  public.daynu_mark_activity(uuid), public.daynu_activity_post(uuid) to authenticated;

create or replace function public.daynu_cleanup_batch(p_owner uuid default null) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare item record;
declare result jsonb;
begin
  if p_owner is null then
    delete from social_private.activity where id in (
      select id from social_private.activity where created_at < now() - interval '30 days'
      order by created_at limit 2000
    );
    for item in
      update social_private.posts set state = 'withdrawn'
      where state = 'draft' and created_at <= now() - interval '24 hours'
      returning id, author_id
    loop
      perform social_private.queue_media(item.id, item.author_id);
    end loop;
    delete from social_private.posts p where p.state = 'withdrawn'
      and p.created_at < now() - interval '7 days'
      and not exists (select from social_private.post_media m where m.post_id = p.id);
    delete from social_private.rate_limits where window_day < (now() at time zone 'UTC')::date - 2;
    delete from social_private.invitations where expires_at < now() - interval '7 days';
  end if;
  select coalesce(jsonb_agg(to_jsonb(due)), '[]'::jsonb) into result
  from (
    select j.kind, j.target_id from social_private.cleanup_jobs j
    where j.available_at <= now() and (p_owner is null or j.owner_id = p_owner)
      and (j.kind = 'media' or not exists (
        select from social_private.cleanup_jobs m where m.owner_id = j.owner_id and m.kind = 'media'
      ))
    order by j.available_at, j.target_id
    limit 20
  ) due;
  return result;
end;
$$;
