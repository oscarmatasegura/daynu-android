begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(22);

insert into auth.users (id, email_confirmed_at) values
  ('60000000-0000-4000-8000-000000000001', now()),
  ('60000000-0000-4000-8000-000000000002', now());
insert into social_private.profiles (user_id, alias, display_name) values
  ('60000000-0000-4000-8000-000000000001', 'push_a', 'Alice'),
  ('60000000-0000-4000-8000-000000000002', 'push_b', 'Bob');
update social_private.settings set enabled = true, invited_only = false;

set local role anon;
select throws_ok($$select daynu_register_push_installation(null, null, true, true)$$, '42501', null, 'anonymous registration denied');
select throws_ok($$select daynu_revoke_push_installation(null)$$, '42501', null, 'anonymous revocation denied');

set local role authenticated;
set local request.jwt.claims = '{"sub":"60000000-0000-4000-8000-000000000001","role":"authenticated"}';
select throws_ok($$select * from social_private.push_installations$$, '42501', null, 'tokens hidden from authenticated role');
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000010', 'token_a', false, false), false, 'registration requires consent for a category');
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000010', 'bad token', true, true), false, 'whitespace in token rejected');
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000010', 'token_a', true, false), true, 'register messages for owner');
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000010', 'token_a_new', false, true), true, 'rotate token and update category');

set local request.jwt.claims = '{"sub":"60000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000011', 'token_a_new', true, true), false, 'cannot claim existing token for another account');
select is(daynu_revoke_push_installation('60000000-0000-4000-8000-000000000010'), true, 'revoking another installation reveals no ownership');
reset role;
select is((select token from social_private.push_installations where owner_id = '60000000-0000-4000-8000-000000000001'), 'token_a_new', 'other account did not remove owner token');
select is((select activity and not messages from social_private.push_installations where token = 'token_a_new'), true, 'rotation stores requested category');

insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at) values
  ('60000000-0000-4000-8000-000000000001', '60000000-0000-4000-8000-000000000002', '60000000-0000-4000-8000-000000000001', 'accepted', now());
set local role authenticated;
set local request.jwt.claims = '{"sub":"60000000-0000-4000-8000-000000000001","role":"authenticated"}';
select throws_ok($$select * from daynu_claim_social_push()$$, '42501', null, 'client cannot claim delivery tokens');
select is(daynu_register_push_installation('60000000-0000-4000-8000-000000000010', 'token_a_new', true, true), true, 'owner enables both categories');
set local request.jwt.claims = '{"sub":"60000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_send_message('60000000-0000-4000-8000-000000000020', '60000000-0000-4000-8000-000000000001', 'Hola')->>'status', 'sent', 'friend sends unread message');
reset role;
set local role service_role;
select results_eq('select * from daynu_claim_social_push()',
  $$values ('60000000-0000-4000-8000-000000000001'::uuid, '60000000-0000-4000-8000-000000000010'::uuid, 'messages'::text, 'token_a_new'::text)$$,
  'dispatcher claims only recipient installation');
select is((select count(*) from daynu_claim_social_push()), 0::bigint, 'claim deduplicates delivery');
reset role;
update social_private.chat_members set muted = true where user_id = '60000000-0000-4000-8000-000000000001';
set local role authenticated;
select is(daynu_send_message('60000000-0000-4000-8000-000000000021', '60000000-0000-4000-8000-000000000001', 'Muted')->>'status', 'sent', 'muted conversation still receives chat messages');
reset role;
set local role service_role;
select is((select count(*) from daynu_claim_social_push()), 0::bigint, 'muted chat is excluded from push');
reset role;
insert into social_private.activity (recipient_id, actor_id, kind) values
  ('60000000-0000-4000-8000-000000000001', '60000000-0000-4000-8000-000000000002', 'friend_accepted');
set local role service_role;
select results_eq('select * from daynu_claim_social_push()',
  $$values ('60000000-0000-4000-8000-000000000001'::uuid, '60000000-0000-4000-8000-000000000010'::uuid, 'activity'::text, 'token_a_new'::text)$$,
  'dispatcher claims visible unread activity');
reset role;

update social_private.settings set enabled = false;
set local role authenticated;
set local request.jwt.claims = '{"sub":"60000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_revoke_push_installation('60000000-0000-4000-8000-000000000010'), true, 'owner can revoke after losing eligibility');
select is(daynu_revoke_push_installation('60000000-0000-4000-8000-000000000010'), true, 'revoke can be retried');
reset role;
select is((select count(*) from social_private.push_installations), 0::bigint, 'no delivery destination remains');

select * from finish();
rollback;
