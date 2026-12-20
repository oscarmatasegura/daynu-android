begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(1);

do $$
declare
  a constant uuid := '70000000-0000-4000-8000-000000000001';
  b constant uuid := '70000000-0000-4000-8000-000000000002';
  stranger constant uuid := '70000000-0000-4000-8000-000000000003';
  goal constant uuid := '70000000-0000-4000-8000-000000000010';
  other_goal constant uuid := '70000000-0000-4000-8000-000000000011';
  blocked_goal constant uuid := '70000000-0000-4000-8000-000000000012';
  ordinary_message constant uuid := '70000000-0000-4000-8000-000000000013';
  cleanup_goal constant uuid := '70000000-0000-4000-8000-000000000014';
begin
  assert not has_function_privilege('anon', 'public.daynu_chat_goal(uuid,uuid)', 'EXECUTE');
  assert not has_table_privilege('authenticated', 'social_private.shared_goal_revisions', 'SELECT');
  insert into auth.users (id, email_confirmed_at) values (a, now()), (b, now()), (stranger, now());
  insert into social_private.members values (a), (b), (stranger);
  update social_private.settings set enabled = true;
  insert into social_private.profiles (user_id, alias, display_name)
    values (a, 'together_a', 'A'), (b, 'together_b', 'B'), (stranger, 'together_c', 'C');
  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (a, b, a, 'accepted', now()), (a, stranger, a, 'accepted', now());

  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  assert daynu_chat_goal(b) ->> 'status' = 'ready';
  assert daynu_propose_chat_goal(b, goal, E'\t\n', '', 1) = 'unavailable';
  assert daynu_propose_chat_goal(b, goal, 'Saturday', '', 1) = 'sent';
  assert daynu_propose_chat_goal(b, goal, 'Saturday', '', 1) = 'sent';
  assert daynu_propose_chat_goal(b, goal, 'Another title', '', 1) = 'unavailable';
  assert daynu_propose_chat_goal(stranger, goal, 'Saturday', '', 1) = 'unavailable';
  assert daynu_list_messages(b, null) #>> '{items,0,kind}' = 'goal_card';
  assert daynu_list_messages(b, null) #>> '{items,0,body}' = '…';
  assert not daynu_withdraw_message(goal);
  assert daynu_send_message(ordinary_message, b, 'Ordinary chat') ->> 'status' = 'sent';
  assert daynu_withdraw_message(ordinary_message);
  assert daynu_change_chat_goal(b, goal, 1, 'accept') = 'unavailable';
  assert daynu_change_chat_goal(b, goal, 1, 'complete') = 'unavailable';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', stranger, 'role', 'authenticated')::text, true);
  assert daynu_chat_goal(a, goal) is null;
  assert daynu_change_chat_goal(a, goal, 1, 'accept') = 'unavailable';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  assert daynu_chat_goal(a, goal) ->> 'title' = 'Saturday';
  assert daynu_change_chat_goal(a, goal, 1, 'counteroffer', 'Sunday', '') = 'updated';
  assert daynu_change_chat_goal(a, goal, 2, 'accept') = 'unavailable';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', a, 'role', 'authenticated')::text, true);
  assert daynu_change_chat_goal(b, goal, 1, 'accept') = 'stale';
  assert daynu_chat_goal(b, goal) ->> 'title' = 'Sunday';
  assert daynu_change_chat_goal(b, goal, 2, 'accept') = 'updated';
  assert daynu_change_chat_goal(b, goal, 3, 'complete') = 'updated';
  assert daynu_chat_goal(b, goal) ->> 'status' = 'active';
  assert daynu_change_chat_goal(b, goal, 4, 'complete') = 'unavailable';

  perform set_config('request.jwt.claims', jsonb_build_object('sub', b, 'role', 'authenticated')::text, true);
  assert daynu_chat_goal(a, goal) ->> 'peer_done' = 'true';
  assert daynu_change_chat_goal(a, goal, 4, 'complete') = 'updated';
  assert daynu_chat_goal(a, goal) ->> 'status' = 'completed';
  assert daynu_change_chat_goal(a, goal, 4, 'complete') = 'stale';
  assert daynu_propose_chat_goal(a, other_goal, 'Another goal', '', 1) = 'sent';
  assert daynu_change_friend(a, 'remove');
  assert daynu_chat_goal(a, other_goal) is null;
  assert daynu_change_chat_goal(a, other_goal, 1, 'withdraw') = 'unavailable';

  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (a, b, a, 'accepted', now());
  assert daynu_chat_goal(a, other_goal) is null;
  assert daynu_propose_chat_goal(a, blocked_goal, 'After reconnecting', '', 1) = 'sent';
  assert daynu_set_block(a, true);
  assert not exists (select from social_private.shared_goals where id = blocked_goal);
  assert not exists (select from social_private.shared_goal_revisions where goal_id = blocked_goal);
  assert daynu_set_block(a, false);
  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (a, b, b, 'accepted', now());
  assert daynu_chat_goal(a) ->> 'stage' = '2';
  assert daynu_propose_chat_goal(a, blocked_goal, 'After reconnecting', '', 1) = 'stale';
  assert daynu_propose_chat_goal(a, cleanup_goal, 'New goal', '', 2) = 'sent';
  perform daynu_begin_account_delete(b);
  assert not exists (select from social_private.shared_goals where id = cleanup_goal);
  assert not exists (select from social_private.shared_goal_revisions where goal_id = cleanup_goal);
end;
$$;

do $$
declare
  u1 constant uuid := '71000000-0000-4000-8000-000000000001';
  u2 constant uuid := '71000000-0000-4000-8000-000000000002';
  future_goal constant uuid := '71000000-0000-4000-8000-000000000010';
  invalid_zone_goal constant uuid := '71000000-0000-4000-8000-000000000011';
  today_goal constant uuid := '71000000-0000-4000-8000-000000000012';
  zone constant text := 'Pacific/Kiritimati';
  local_today constant date := (statement_timestamp() at time zone zone)::date;
  future_date constant date := (now() at time zone 'UTC')::date + 5;
begin
  assert not has_function_privilege('anon', 'public.daynu_list_shared_goals()', 'EXECUTE');
  insert into auth.users (id, email_confirmed_at) values (u1, now()), (u2, now());
  insert into social_private.members values (u1), (u2);
  insert into social_private.profiles (user_id, alias, display_name)
    values (u1, 'sched_a', 'Sched A'), (u2, 'sched_b', 'Sched B');
  insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at)
    values (u1, u2, u1, 'accepted', now());

  perform set_config('request.jwt.claims', jsonb_build_object('sub', u1, 'role', 'authenticated')::text, true);
  -- Invalid IANA timezone rejected.
  assert daynu_propose_chat_goal(u2, invalid_zone_goal, 'Bad zone', '', 1, future_date, 'Mars/Olympus', null) = 'unavailable';
  assert daynu_propose_chat_goal(u2, today_goal, 'Today', '', 1, local_today - 1, zone) = 'past_date';
  assert not exists (select from social_private.chat_messages where id = today_goal);
  assert daynu_propose_chat_goal(u2, today_goal, 'Today', '', 1, local_today, zone) = 'sent';
  -- Valid scheduled proposal does NOT enter daynu_list_shared_goals before agreement.
  assert daynu_propose_chat_goal(u2, future_goal, 'Sunrise hike', 'Bring coffee', 1, future_date, 'Europe/Madrid', null) = 'sent';
  assert jsonb_array_length(daynu_list_shared_goals()) = 0;

  -- Peer accepts -> enters daynu_list_shared_goals as 'scheduled' and cannot be completed early.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', u2, 'role', 'authenticated')::text, true);
  assert daynu_change_chat_goal(u1, today_goal, 1, 'counteroffer', 'Yesterday', '', local_today - 1, zone) = 'past_date';
  assert daynu_chat_goal(u1, today_goal) ->> 'version' = '1';
  assert daynu_change_chat_goal(u1, today_goal, 1, 'counteroffer', 'Still today', '', local_today, zone) = 'updated';
  assert daynu_change_chat_goal(u1, future_goal, 1, 'accept') = 'updated';
  assert daynu_chat_goal(u1, future_goal) ->> 'status' = 'scheduled';
  assert daynu_chat_goal(u1, future_goal) ->> 'target_zone' = 'Europe/Madrid';
  assert daynu_change_chat_goal(u1, future_goal, 2, 'complete') = 'unavailable';
  assert jsonb_array_length(daynu_list_shared_goals()) = 1;
  assert daynu_list_shared_goals() -> 0 ->> 'status' = 'scheduled';

  -- Scheduled goal can be left before opening, removing it from daynu_list_shared_goals.
  assert daynu_change_chat_goal(u1, future_goal, 2, 'leave') = 'updated';
  assert jsonb_array_length(daynu_list_shared_goals()) = 0;
end;
$$;

select pass('Two-account shared goals protect consent, privacy, scheduling, completion and revocation');
select * from finish();
rollback;
