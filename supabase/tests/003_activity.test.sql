begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(28);

insert into auth.users (id) values
  ('30000000-0000-4000-8000-000000000001'), ('30000000-0000-4000-8000-000000000002'),
  ('30000000-0000-4000-8000-000000000003');
update auth.users set email_confirmed_at = now() where id::text like '30000000%';
insert into social_private.members values
  ('30000000-0000-4000-8000-000000000001'), ('30000000-0000-4000-8000-000000000002');
update social_private.settings set enabled = true;
insert into social_private.profiles (user_id, alias, display_name, avatar) values
  ('30000000-0000-4000-8000-000000000001', 'activity_a', 'A', 'private_a'),
  ('30000000-0000-4000-8000-000000000002', 'activity_b', 'B', 'private_b');

set local role anon;
select throws_ok($$select daynu_activity_inbox()$$, '42501', null, 'anonymous inbox denied');
reset role;
set local role authenticated;
set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000003","role":"authenticated"}';
select throws_ok($$select daynu_activity_inbox()$$, '42501', 'social_unavailable', 'nonmember denied');
set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000002","role":"authenticated"}';
select throws_ok($$select * from social_private.activity$$, '42501', null, 'private table denied');
select is(daynu_request_friend('30000000-0000-4000-8000-000000000001'), 'pending', 'request');
select is(daynu_request_friend('30000000-0000-4000-8000-000000000001'), 'pending', 'retry request');
select is(daynu_activity_inbox()->>'unread', '0', 'no activity for own action');

set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_activity_inbox()->>'unread', '1', 'single request event');
select is(daynu_activity_inbox()->'items'->0->>'avatar', null, 'pending private avatar hidden');
select daynu_mark_activity((daynu_activity_inbox()->'items'->0->>'id')::uuid) as ignored \gset
select is(daynu_activity_inbox()->>'unread', '0', 'individual mark');
select is(daynu_change_friend('30000000-0000-4000-8000-000000000002','accept'), true, 'accept request');
select is(daynu_activity_inbox()->'items', '[]'::jsonb, 'obsolete request gone');
select daynu_prepare_post('30000000-0000-4000-8000-000000000010','Example goal','daily','friends',false) as ignored \gset
select daynu_publish_post('30000000-0000-4000-8000-000000000010') as ignored \gset

set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_activity_inbox()->'items'->0->>'kind', 'friend_accepted', 'requester sees acceptance');
select is(daynu_activity_inbox()->'items'->0->>'post_title', null, 'non-post activity has null post_title');
select is(daynu_set_cheer('30000000-0000-4000-8000-000000000010', true), 'cheered', 'first cheer');
select is(daynu_set_cheer('30000000-0000-4000-8000-000000000010', true), 'cheered', 'retry cheer');

set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_activity_inbox()->>'unread', '1', 'one cheer event');
select is(daynu_activity_inbox()->'items'->0->>'post_title', 'Example goal', 'cheer activity includes post_title preview');
select set_config('test.activity.event', daynu_activity_inbox()->'items'->0->>'id', true) as ignored \gset
select is(daynu_activity_post(current_setting('test.activity.event')::uuid)->>'body', 'Example goal', 'resolve exact visible post');
select daynu_mark_activity() as ignored \gset
select is(daynu_activity_inbox(p_summary => true)->>'unread', '0', 'mark all reflected in summary');

set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_activity_post(current_setting('test.activity.event')::uuid), null::jsonb, 'actor cannot resolve recipient event');
select daynu_set_block('30000000-0000-4000-8000-000000000001', true) as ignored \gset
select is(daynu_activity_inbox()->'items', '[]'::jsonb, 'block revokes acceptance');

set local request.jwt.claims = '{"sub":"30000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_activity_post(current_setting('test.activity.event')::uuid), null::jsonb, 'block revokes reference');
select is(daynu_activity_inbox()->'items', '[]'::jsonb, 'block revokes visible cheer');

reset role;
delete from social_private.blocks;
insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at) values
  ('30000000-0000-4000-8000-000000000001','30000000-0000-4000-8000-000000000002',
   '30000000-0000-4000-8000-000000000002','accepted',now());
with fixtures as (
  insert into social_private.posts (id, author_id, body, goal_kind, audience, state, published_at, wants_photo)
  select gen_random_uuid(), '30000000-0000-4000-8000-000000000001', 'Page fixture', 'daily', 'friends', 'published', now(), false
  from generate_series(1,22) returning id
)
insert into social_private.cheers (post_id, user_id)
select id, '30000000-0000-4000-8000-000000000002' from fixtures;
update social_private.activity set created_at = now() - interval '31 days'
where id = (select id from social_private.activity where kind = 'cheer' and post_id <> '30000000-0000-4000-8000-000000000010' order by id limit 1);

set local role authenticated;
select is(jsonb_array_length(daynu_activity_inbox()->'items'), 20, 'bounded first page');
select is(daynu_activity_inbox()->>'more', 'true', 'has next page');
select is(daynu_activity_inbox()->>'unread', '21', 'expired activity excluded from count');
select set_config('test.activity.cursor', (daynu_activity_inbox()->'items'->19)::text, true) as ignored \gset
select is(jsonb_array_length(daynu_activity_inbox(
  (current_setting('test.activity.cursor')::jsonb->>'created_at')::timestamptz,
  (current_setting('test.activity.cursor')::jsonb->>'id')::uuid
)->'items'), 1, 'cursor handles equal timestamps');
reset role;
set local role service_role;
select daynu_cleanup_batch() as ignored \gset
reset role;
select is((select count(*)::int from social_private.activity where created_at < now() - interval '30 days'), 0, 'maintenance purges expired activity');
select * from finish();
rollback;
