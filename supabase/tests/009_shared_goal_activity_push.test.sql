begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(1);

do $$
declare
  a constant uuid := '90000000-0000-4000-8000-000000000001';
  b constant uuid := '90000000-0000-4000-8000-000000000002';
  goal_id constant uuid := '90000000-0000-4000-8000-000000000010';
  general_post constant uuid := '90000000-0000-4000-8000-000000000011';
  inbox jsonb;
begin
  insert into auth.users (id, email_confirmed_at) values (a, now()), (b, now());
  insert into social_private.members values (a), (b);
  update social_private.settings set enabled = true;
  insert into social_private.profiles (user_id, alias, display_name)
    values (a, 'notif_a', 'Alex'), (b, 'notif_b', 'Maya');
  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (a, b, a, 'accepted', now());

  -- General friend post must NOT create an activity notification for friend B.
  insert into social_private.posts (id, author_id, body, goal_kind, audience, state, wants_photo, published_at)
    values (general_post, a, 'Publicación general', 'daily', 'friends', 'published', false, now());
  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  inbox := daynu_activity_inbox();
  assert (inbox ->> 'unread')::int = 0;

  -- A proposes a shared goal, B accepts -> A receives shared_goal_update activity with title.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  assert daynu_propose_chat_goal(b, goal_id, 'Paseo al atardecer', '', 1) = 'sent';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  assert daynu_change_chat_goal(a, goal_id, 1, 'accept') = 'updated';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  inbox := daynu_activity_inbox();
  assert (inbox ->> 'unread')::int = 1;
  assert inbox #>> '{items,0,kind}' = 'shared_goal_update';
  assert inbox #>> '{items,0,post_title}' = 'Paseo al atardecer';

  -- B completes their side -> A receives shared_goal_completed activity.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  assert daynu_change_chat_goal(a, goal_id, 2, 'complete') = 'updated';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  inbox := daynu_activity_inbox();
  assert (inbox ->> 'unread')::int = 2;
  assert inbox #>> '{items,0,kind}' = 'shared_goal_completed';
  assert inbox #>> '{items,0,post_title}' = 'Paseo al atardecer';

  -- Muted chat suppresses push eligibility for shared goal activity.
  insert into social_private.push_installations (owner_id, installation_id, token, messages, activity, refreshed_at)
    values (a, gen_random_uuid(), 'tok-notif-a', true, true, now() - interval '1 minute');
  assert social_private.has_pending_social_push();
  update social_private.chat_members set muted = true where user_id = a;
  assert not social_private.has_pending_social_push();
end;
$$;

select ok(true, 'shared goal activity notifications, general-post exclusion, and mute handling verified');
select * from finish();
rollback;
