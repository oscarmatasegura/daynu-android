-- Additive UI enrichment & pilot hardening for Daynu Social:
-- 1. Include avatars only when authorized (public profile or accepted friend), plus relation metadata.
-- 2. Enforce friends-only posts in backend while settings.invited_only = true (private pilot).
-- 3. Add idempotent, concurrency-safe cheers (daynu_set_cheer) visible only to the post author,
--    and permanently clear pair cheers on unfriend or block.

create table social_private.cheers (
  post_id uuid not null references social_private.posts on delete cascade,
  user_id uuid not null references social_private.profiles on delete cascade,
  created_at timestamptz not null default now(),
  primary key (post_id, user_id)
);
create index cheers_user_id on social_private.cheers (user_id);
alter table social_private.cheers enable row level security;

create function social_private.clear_pair_cheers(first_user uuid, second_user uuid) returns void
language sql set search_path = '' as $$
  delete from social_private.cheers c
  using social_private.posts p
  where c.post_id = p.id
    and (
      (c.user_id = first_user and p.author_id = second_user)
      or (c.user_id = second_user and p.author_id = first_user)
    )
$$;

create or replace function social_private.can_read_post(viewer uuid, item social_private.posts) returns boolean
language sql stable set search_path = '' as $$
  select item.state = 'published' and social_private.eligible(viewer)
    and exists (select from social_private.profiles where user_id = viewer)
    and social_private.eligible(item.author_id)
    and not social_private.blocked(viewer, item.author_id)
    and (
      viewer = item.author_id or social_private.friends(viewer, item.author_id)
      or (
        item.audience = 'daynu'
        and not exists (select from social_private.settings where invited_only)
        and exists (
          select from social_private.profiles where user_id = item.author_id and visibility = 'public'
        )
      )
    )
$$;

create or replace function public.daynu_social_status() returns jsonb
language sql stable security definer set search_path = '' as $$
  select jsonb_build_object(
    'enabled', coalesce((select enabled from social_private.settings), false),
    'invited_only', coalesce((select invited_only from social_private.settings), true),
    'eligible', social_private.eligible(auth.uid()),
    'has_profile', exists(select from social_private.profiles where user_id = auth.uid() and not deleting)
  )
$$;

create or replace function public.daynu_find_alias(p_alias text) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare matched jsonb;
begin
  if not social_private.consume(viewer, 'alias', 20) then
    return jsonb_build_object('status', 'rate_limited');
  end if;
  select jsonb_build_object(
      'status', 'found',
      'user_id', user_id,
      'alias', alias,
      'display_name', display_name,
      -- Never expose a private profile's avatar before friendship is accepted.
      'avatar', case when visibility = 'public' or social_private.friends(viewer, user_id) then avatar end
    )
    into matched from social_private.profiles
    where alias = lower(trim(p_alias)) and discoverable and not deleting and user_id <> viewer
    and social_private.eligible(user_id) and not social_private.blocked(viewer, user_id);
  return coalesce(matched, jsonb_build_object('status', 'unavailable'));
end;
$$;

create or replace function public.daynu_get_profile(p_user uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare result jsonb;
begin
  select jsonb_build_object(
    'user_id', p.user_id,
    'alias', p.alias,
    'display_name', p.display_name,
    'avatar', p.avatar,
    'visibility', p.visibility,
    'discoverable', case when viewer = p.user_id then p.discoverable end,
    'relation', case
      when viewer = p.user_id then 'self'
      else coalesce((
        select case
          when f.status = 'accepted' then 'friends'
          when f.requested_by = viewer then 'pending_out'
          else 'pending_in'
        end
        from social_private.friendships f
        where f.user_low = least(viewer, p.user_id) and f.user_high = greatest(viewer, p.user_id)
      ), 'none')
    end,
    'posts_count', (
      select count(*)::integer from social_private.posts post
      where post.author_id = p.user_id and post.state = 'published'
        and social_private.can_read_post(viewer, post)
    )
  )
  into result from social_private.profiles p
  where p.user_id = p_user and not p.deleting and social_private.eligible(p.user_id)
    and not social_private.blocked(viewer, p.user_id)
    and (p.user_id = viewer or p.visibility = 'public' or social_private.friends(viewer, p.user_id));
  return result;
end;
$$;

create or replace function public.daynu_list_friends() returns jsonb
language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(jsonb_build_object(
    'user_id', p.user_id,
    'alias', p.alias,
    'display_name', p.display_name,
    -- Pending requests do not expose private avatars until accepted.
    'avatar', case when f.status = 'accepted' or p.visibility = 'public' then p.avatar end,
    'status', f.status,
    'incoming', f.requested_by <> auth.uid()
  ) order by f.created_at desc), '[]'::jsonb)
  from social_private.friendships f
  join social_private.profiles p on p.user_id = case when f.user_low = auth.uid() then f.user_high else f.user_low end
  where social_private.eligible(auth.uid()) and auth.uid() in (f.user_low, f.user_high)
    and not p.deleting and social_private.eligible(p.user_id)
    and not social_private.blocked(auth.uid(), p.user_id)
$$;

create or replace function public.daynu_change_friend(p_user uuid, p_action text) returns boolean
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
    if p_action = 'remove' then
      perform social_private.clear_pair_cheers(viewer, p_user);
    end if;
    return true;
  end if;
  return false;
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
  else
    delete from social_private.blocks where blocker_id = viewer and blocked_id = p_user;
  end if;
  return true;
end;
$$;

create or replace function public.daynu_prepare_post(
  p_id uuid, p_body text, p_goal_kind text, p_audience text, p_photo boolean
) returns text language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare visibility_now text;
declare pilot_only boolean;
declare old_item social_private.posts;
begin
  select visibility into visibility_now from social_private.profiles where user_id = viewer and not deleting for update;
  if not found then return 'unavailable'; end if;
  select invited_only into pilot_only from social_private.settings;
  select * into old_item from social_private.posts where id = p_id;
  if found then
    if old_item.author_id <> viewer then return 'unavailable'; end if;
    return old_item.state;
  end if;
  if not social_private.consume(viewer, 'post', 5) then return 'rate_limited'; end if;
  if p_audience = 'daynu' and (coalesce(pilot_only, true) or visibility_now <> 'public') then
    return 'audience_changed';
  end if;
  insert into social_private.posts (id, author_id, body, goal_kind, audience, wants_photo)
    values (p_id, viewer, trim(p_body), p_goal_kind, p_audience, p_photo)
    on conflict (id) do nothing;
  if not found then return 'unavailable'; end if;
  return 'draft';
end;
$$;

create or replace function public.daynu_list_posts(
  p_author uuid, p_before_at timestamptz default null, p_before_id uuid default null
) returns jsonb language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(to_jsonb(page) order by page.published_at desc, page.id desc), '[]'::jsonb)
  from (
    select p.id, p.author_id, a.alias, a.display_name, a.avatar, p.body, p.goal_kind, p.audience,
      p.published_at, p.wants_photo as has_photo,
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
    where p.state = 'published' and social_private.can_read_post(auth.uid(), p)
      and (
        (p_author is not null and p.author_id = p_author)
        or (p_author is null and social_private.friends(auth.uid(), p.author_id))
      )
      and (p_before_at is null or (p.published_at, p.id) < (p_before_at, p_before_id))
    order by p.published_at desc, p.id desc
    limit 20
  ) page
$$;

create or replace function public.daynu_begin_account_delete(p_user uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare item uuid;
begin
  update social_private.profiles set deleting = true where user_id = p_user;
  delete from social_private.cheers where user_id = p_user;
  update social_private.posts set state = 'withdrawn' where author_id = p_user;
  for item in select id from social_private.posts where author_id = p_user loop
    perform social_private.queue_media(item, p_user);
  end loop;
  insert into social_private.cleanup_jobs (kind, target_id, owner_id)
    values ('account', p_user, p_user) on conflict do nothing;
end;
$$;

create function public.daynu_set_cheer(p_post uuid, p_enabled boolean) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
begin
  if p_post is null or p_enabled is null then return 'unavailable'; end if;
  select * into item from social_private.posts where id = p_post;
  if not found or item.author_id = viewer then return 'unavailable'; end if;
  -- Serialize against concurrent cheers, unfriend, and block on the same user pair.
  perform social_private.lock_pair(viewer, item.author_id);
  select * into item from social_private.posts where id = p_post;
  if not found or not social_private.can_read_post(viewer, item) then
    return 'unavailable';
  end if;
  if not p_enabled then
    delete from social_private.cheers where post_id = p_post and user_id = viewer;
    return 'uncheered';
  end if;
  if exists (select from social_private.cheers where post_id = p_post and user_id = viewer) then
    return 'cheered';
  end if;
  if not social_private.consume(viewer, 'cheer', 60) then return 'rate_limited'; end if;
  insert into social_private.cheers (post_id, user_id) values (p_post, viewer) on conflict do nothing;
  return 'cheered';
end;
$$;

revoke execute on function social_private.clear_pair_cheers(uuid,uuid) from public, anon, authenticated;
revoke execute on function public.daynu_set_cheer(uuid,boolean) from public, anon, authenticated;
grant execute on function public.daynu_set_cheer(uuid,boolean) to authenticated;
