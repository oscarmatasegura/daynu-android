-- Friend profile bio, configurable shared statistics & enriched profile summary.
-- Privacy-first defaults: stats sharing is opt-in (false by default).
-- Disabling a stat immediately clears its stored value on the server.
-- Even on public profiles, personal statistics are visible only to self and accepted friends.

alter table social_private.profiles
  add column if not exists bio text not null default '' check (char_length(bio) <= 160),
  add column if not exists share_streak boolean not null default false,
  add column if not exists share_active_days boolean not null default false,
  add column if not exists share_completed_goals boolean not null default false,
  add column if not exists current_streak integer check (current_streak is null or current_streak between 0 and 100000),
  add column if not exists best_streak integer check (best_streak is null or best_streak between 0 and 100000),
  add column if not exists active_days integer check (active_days is null or active_days between 0 and 100000),
  add column if not exists completed_goals integer check (completed_goals is null or completed_goals between 0 and 10000000),
  add column if not exists stats_updated_at timestamptz;

create or replace function public.daynu_update_profile_sharing(
  p_bio text default null,
  p_share_streak boolean default null,
  p_share_active_days boolean default null,
  p_share_completed_goals boolean default null
) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean_bio text := case when p_bio is null then null else left(trim(p_bio), 160) end;
declare updated social_private.profiles;
begin
  update social_private.profiles p
  set
    bio = coalesce(clean_bio, p.bio),
    share_streak = coalesce(p_share_streak, p.share_streak),
    share_active_days = coalesce(p_share_active_days, p.share_active_days),
    share_completed_goals = coalesce(p_share_completed_goals, p.share_completed_goals),
    current_streak = case when coalesce(p_share_streak, p.share_streak) then p.current_streak else null end,
    best_streak = case when coalesce(p_share_streak, p.share_streak) then p.best_streak else null end,
    active_days = case when coalesce(p_share_active_days, p.share_active_days) then p.active_days else null end,
    completed_goals = case when coalesce(p_share_completed_goals, p.share_completed_goals) then p.completed_goals else null end
  where p.user_id = viewer and not p.deleting
  returning * into updated;

  if not found then
    raise exception 'profile_unavailable' using errcode = '42501';
  end if;

  return jsonb_build_object(
    'bio', nullif(updated.bio, ''),
    'share_streak', updated.share_streak,
    'share_active_days', updated.share_active_days,
    'share_completed_goals', updated.share_completed_goals
  );
end;
$$;

create or replace function public.daynu_sync_profile_stats(
  p_current_streak integer,
  p_best_streak integer,
  p_active_days integer,
  p_completed_goals integer
) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare safe_current integer := case when p_current_streak is null then null else greatest(0, least(p_current_streak, 100000)) end;
declare safe_best integer := case when p_best_streak is null then null else greatest(coalesce(safe_current, 0), least(p_best_streak, 100000)) end;
declare safe_active integer := case when p_active_days is null then null else greatest(0, least(p_active_days, 100000)) end;
declare safe_completed integer := case when p_completed_goals is null then null else greatest(0, least(p_completed_goals, 10000000)) end;
begin
  update social_private.profiles p
  set
    current_streak = case when p.share_streak then safe_current else null end,
    best_streak = case when p.share_streak then safe_best else null end,
    active_days = case when p.share_active_days then safe_active else null end,
    completed_goals = case when p.share_completed_goals then safe_completed else null end,
    stats_updated_at = case
      when p.share_streak or p.share_active_days or p.share_completed_goals then now()
      else null
    end
  where p.user_id = viewer and not p.deleting;

  return found;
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
    'bio', nullif(p.bio, ''),
    'avatar', p.avatar,
    'visibility', p.visibility,
    'discoverable', case when viewer = p.user_id then p.discoverable end,
    'share_streak', case when viewer = p.user_id then p.share_streak end,
    'share_active_days', case when viewer = p.user_id then p.share_active_days end,
    'share_completed_goals', case when viewer = p.user_id then p.share_completed_goals end,
    'current_streak', case when p.share_streak and (viewer = p.user_id or social_private.friends(viewer, p.user_id)) then p.current_streak end,
    'best_streak', case when p.share_streak and (viewer = p.user_id or social_private.friends(viewer, p.user_id)) then p.best_streak end,
    'active_days', case when p.share_active_days and (viewer = p.user_id or social_private.friends(viewer, p.user_id)) then p.active_days end,
    'completed_goals', case when p.share_completed_goals and (viewer = p.user_id or social_private.friends(viewer, p.user_id)) then p.completed_goals end,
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
    ),
    'memories_count', (
      select count(*)::integer from social_private.posts post
      join social_private.post_media media on media.post_id = post.id
      where post.author_id = p.user_id and post.state = 'published'
        and media.photo_bytes is not null
        and social_private.can_read_post(viewer, post)
    ),
    'shared_goals_count', case
      when viewer <> p.user_id and social_private.friends(viewer, p.user_id) then (
        select count(*)::integer
        from social_private.shared_goals g
        join social_private.chat_messages m on m.id = g.id
        join social_private.chat_conversations c on c.id = g.conversation_id
        where (c.user_low, c.user_high) = (least(viewer, p.user_id), greatest(viewer, p.user_id))
          and g.status in ('active', 'completed')
          and m.stage = c.stage and m.state = 'active'
          and social_private.shared_pair_open(viewer, p.user_id)
      )
      else 0
    end
  )
  into result from social_private.profiles p
  where p.user_id = p_user and not p.deleting and social_private.eligible(p.user_id)
    and not social_private.blocked(viewer, p.user_id)
    and (p.user_id = viewer or p.visibility = 'public' or social_private.friends(viewer, p.user_id));
  return result;
end;
$$;

revoke execute on function public.daynu_update_profile_sharing(text, boolean, boolean, boolean),
  public.daynu_sync_profile_stats(integer, integer, integer, integer)
  from public, anon;

grant execute on function public.daynu_update_profile_sharing(text, boolean, boolean, boolean),
  public.daynu_sync_profile_stats(integer, integer, integer, integer)
  to authenticated;
