begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(1);

do $$
declare
  a constant uuid := '80000000-0000-4000-8000-000000000001';
  b constant uuid := '80000000-0000-4000-8000-000000000002';
  stranger constant uuid := '80000000-0000-4000-8000-000000000003';
  p_photo constant uuid := '80000000-0000-4000-8000-000000000010';
  p_text constant uuid := '80000000-0000-4000-8000-000000000011';
  g_shared constant uuid := '80000000-0000-4000-8000-000000000012';
  prof jsonb;
begin
  assert not has_function_privilege('anon', 'public.daynu_update_profile_sharing(text,boolean,boolean,boolean)', 'EXECUTE');
  assert not has_function_privilege('anon', 'public.daynu_sync_profile_stats(integer,integer,integer,integer)', 'EXECUTE');

  insert into auth.users (id, email_confirmed_at) values (a, now()), (b, now()), (stranger, now());
  insert into social_private.members values (a), (b), (stranger);
  update social_private.settings set enabled = true;
  insert into social_private.profiles (user_id, alias, display_name, visibility)
    values (a, 'stats_a', 'Alex', 'public'), (b, 'stats_b', 'Maya', 'private'), (stranger, 'stats_c', 'Sam', 'private');
  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (a, b, a, 'accepted', now());

  -- Defaults are private: syncing stats while disabled stores nothing and exposes nothing.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  assert daynu_sync_profile_stats(5, 12, 30, 84);
  prof := daynu_get_profile(a);
  assert (prof ->> 'share_streak')::boolean = false;
  assert (prof ->> 'share_active_days')::boolean = false;
  assert (prof ->> 'share_completed_goals')::boolean = false;
  assert prof ->> 'current_streak' is null;
  assert prof ->> 'best_streak' is null;
  assert prof ->> 'active_days' is null;
  assert prof ->> 'completed_goals' is null;

  -- Enable streak & completed goals + set bio, keep active_days disabled.
  perform daynu_update_profile_sharing('Un poco más cada día.', true, false, true);
  assert daynu_sync_profile_stats(5, 12, 30, 84);

  -- Create one published post with photo and one text-only published post.
  insert into social_private.posts (id, author_id, body, goal_kind, audience, state, wants_photo, published_at)
    values
      (p_photo, a, 'Paseo al atardecer', 'daily', 'friends', 'published', true, now()),
      (p_text, a, 'Leer 20 páginas', 'daily', 'friends', 'published', false, now());
  insert into social_private.post_media (post_id, lease, upload_until, photo_bytes, thumbnail_bytes)
    values (p_photo, gen_random_uuid(), now() + interval '1 hour', 12000, 3000);

  -- Propose & accept one shared goal between A and B.
  assert daynu_propose_chat_goal(b, g_shared, 'Caminar juntos', '', 1) = 'sent';
  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  assert daynu_change_chat_goal(a, g_shared, 1, 'accept') = 'updated';

  -- Accepted friend B sees bio, enabled stats, posts/memories counts, and shared goals count, NOT active_days or privacy flags.
  prof := daynu_get_profile(a);
  assert prof ->> 'bio' = 'Un poco más cada día.';
  assert (prof ->> 'current_streak')::int = 5;
  assert (prof ->> 'best_streak')::int = 12;
  assert prof ->> 'active_days' is null;
  assert (prof ->> 'completed_goals')::int = 84;
  assert (prof ->> 'posts_count')::int = 2;
  assert (prof ->> 'memories_count')::int = 1;
  assert (prof ->> 'shared_goals_count')::int = 1;
  assert prof ->> 'share_streak' is null;

  -- Stranger can view A's public profile header/bio, but NEVER sees personal stats or shared_goals_count.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', stranger, 'role', 'authenticated')::text, true);
  prof := daynu_get_profile(a);
  assert prof ->> 'bio' = 'Un poco más cada día.';
  assert prof ->> 'current_streak' is null;
  assert prof ->> 'best_streak' is null;
  assert prof ->> 'completed_goals' is null;
  assert (prof ->> 'shared_goals_count')::int = 0;

  -- Turning share_streak off immediately clears stored streak columns on server.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  perform daynu_update_profile_sharing(null, false, null, null);
  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  prof := daynu_get_profile(a);
  assert prof ->> 'current_streak' is null;
  assert prof ->> 'best_streak' is null;
  assert (prof ->> 'completed_goals')::int = 84;

  -- Revoking friendship immediately hides all stats.
  assert daynu_change_friend(a, 'remove');
  prof := daynu_get_profile(a);
  assert prof ->> 'completed_goals' is null;
  assert (prof ->> 'shared_goals_count')::int = 0;
end;
$$;

select ok(true, 'friend profile bio, configurable stats and privacy controls verified');
select * from finish();
rollback;
