begin;

create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(84);

insert into auth.users (id, email) values
  ('20000000-0000-4000-8000-000000000001', 'social-a@example.test'),
  ('20000000-0000-4000-8000-000000000002', 'social-b@example.test'),
  ('20000000-0000-4000-8000-000000000003', 'social-c@example.test');
update auth.users set email_confirmed_at = now() where id::text like '20000000%';
insert into social_private.members values
  ('20000000-0000-4000-8000-000000000001'), ('20000000-0000-4000-8000-000000000002');

set local role anon;
select is(daynu_social_status()->>'enabled', 'false', 'social disabled on deployment');
select is(daynu_social_status()->>'invited_only', 'true', 'pilot starts invited_only');
select throws_ok($$select daynu_list_posts(null)$$, '42501', null, 'anonymous feed denied');
select throws_ok($$select daynu_find_alias('social_a')$$, '42501', null, 'anonymous lookup denied');
reset role;
update social_private.settings set enabled = true;

set local role authenticated;
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_social_status()->>'eligible', 'false', 'pilot requires membership');
select throws_ok($$select daynu_save_profile('social_c','C',null,'private',false)$$, '42501', 'social_unavailable', 'non-member cannot onboard');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_save_profile('social_a','A','avatar_a_private','private',false)::text, auth.uid()::text, 'onboard A');
select throws_ok($$select * from social_private.profiles$$, '42501', null, 'table access denied');
select throws_ok($$select * from social_private.cheers$$, '42501', null, 'cheers table access denied');
select throws_ok($$select daynu_reserve_media(auth.uid(), gen_random_uuid())$$, '42501', null, 'only server can reserve media');
select throws_ok($$select daynu_begin_account_delete(auth.uid())$$, '42501', null, 'only verified Edge flow can delete account');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000010','A goal','daily','daynu',false), 'audience_changed', 'private profile cannot post to Daynu');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000010','A goal','daily','friends',false), 'draft', 'create private draft');
select is(daynu_list_posts(auth.uid()), '[]'::jsonb, 'draft invisible');
select is(daynu_publish_post('20000000-0000-4000-8000-000000000010'), 'published', 'publish explicitly');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000010','mutated retry','daily','friends',false), 'published', 'retry idempotent');
select is(daynu_list_posts(auth.uid())->0->>'body', 'A goal', 'retry preserves snapshot');
select ok(daynu_create_invitation() ~ '^[a-f0-9]{32}$', 'create single-use invite');
select set_config('test.daynu.code', daynu_create_invitation(), true) as ignored \gset

set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_save_profile('social_b','B','avatar_b_private','private',true)::text, auth.uid()::text, 'onboard B');
select is(daynu_find_alias('social_a')->>'status', 'unavailable', 'opt-out exact alias is hidden');
select is(daynu_request_friend('20000000-0000-4000-8000-000000000001'), 'unavailable', 'cannot bypass opt-out by account ID');
select is(daynu_get_profile('20000000-0000-4000-8000-000000000001'), null::jsonb, 'private profile hidden');
select is(daynu_list_posts('20000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'stranger cannot read friends post');
select is(daynu_redeem_invitation(current_setting('test.daynu.code')), 'pending', 'an invite can reach an undiscoverable profile');
select is(daynu_redeem_invitation(current_setting('test.daynu.code')), 'unavailable', 'invite cannot be reused');
select is(daynu_list_friends()->0->>'avatar', null, 'pending friend request does not expose private avatar');
select is(daynu_change_friend('20000000-0000-4000-8000-000000000001', 'accept'), false, 'sender cannot accept own request');

set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_find_alias('social')->>'status', 'unavailable', 'lookup is exact');
select is(daynu_find_alias('SOCIAL_B')->>'status', 'found', 'normalized full alias lookup');
select is(daynu_find_alias('SOCIAL_B')->>'avatar', null, 'alias lookup does not expose private avatar before friendship');
select is(daynu_list_friends()->0->>'avatar', null, 'incoming pending request does not expose private avatar');
select is(daynu_change_friend('20000000-0000-4000-8000-000000000002', 'accept'), true, 'recipient accepts');
select is(daynu_list_friends()->0->>'avatar', 'avatar_b_private', 'accepted friend exposes avatar');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000011','Weekly','weekly','friends',true), 'draft', 'photo draft starts private');
select is(daynu_publish_post('20000000-0000-4000-8000-000000000011'), 'photo_pending', 'photo must be finalized first');
reset role;

set local role service_role;
select is(daynu_reserve_media('20000000-0000-4000-8000-000000000002','20000000-0000-4000-8000-000000000011'), null::jsonb, 'another user cannot upload');
select set_config('test.daynu.lease', daynu_reserve_media('20000000-0000-4000-8000-000000000001','20000000-0000-4000-8000-000000000011')->>'lease', true) as ignored \gset
select ok(daynu_complete_media('20000000-0000-4000-8000-000000000011', current_setting('test.daynu.lease')::uuid, 100, 70), 'complete lease');
reset role;
set local role authenticated;
select is(daynu_publish_post('20000000-0000-4000-8000-000000000011'), 'published', 'publish after media complete');

-- Cheer idempotency, privacy, and permanent removal on unfriend
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(jsonb_array_length(daynu_list_posts(null)), 2, 'friend sees posts in chronological feed');
select is(daynu_get_profile('20000000-0000-4000-8000-000000000001')->>'relation', 'friends', 'profile includes friendship relation');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'cheered', 'friend can cheer visible post');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'cheered', 'set_cheer true is idempotent');
select is((daynu_list_posts(null)->0->>'cheered_by_me')::boolean, true, 'viewer sees own cheer state');
select is(jsonb_array_length(daynu_list_posts(null)->0->'cheers'), 0, 'third parties do not see cheer counts or list');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'unavailable', 'author cannot cheer own post');
select is(jsonb_array_length(daynu_list_posts(auth.uid())->0->'cheers'), 1, 'author sees who cheered');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(jsonb_array_length(daynu_list_posts('20000000-0000-4000-8000-000000000001',
  (daynu_list_posts(null)->0->>'published_at')::timestamptz, (daynu_list_posts(null)->0->>'id')::uuid)), 1, 'cursor does not repeat items');
select ok(daynu_change_friend('20000000-0000-4000-8000-000000000001','remove'), 'unfriend removes connection');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'unavailable', 'unfriended user cannot cheer friends post');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(jsonb_array_length(daynu_list_posts(auth.uid())->0->'cheers'), 0, 'unfriend hides and clears cheer from author');
select set_config('test.daynu.code2', daynu_create_invitation(), true) as ignored \gset
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_redeem_invitation(current_setting('test.daynu.code2')), 'pending', 're-invite after unfriend');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_change_friend('20000000-0000-4000-8000-000000000002', 'accept'), true, 're-accept after unfriend');
select is(jsonb_array_length(daynu_list_posts(auth.uid())->0->'cheers'), 0, 'old cheers stay permanently deleted after re-friending');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is((daynu_list_posts(null)->0->>'cheered_by_me')::boolean, false, 'cheered_by_me stays false after re-friending');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'cheered', 'friend can cheer again after re-friending');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', false), 'uncheered', 'friend can remove cheer');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', false), 'uncheered', 'set_cheer false is idempotent');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000011', true), 'cheered', 're-cheer before block test');
select ok(daynu_set_block('20000000-0000-4000-8000-000000000001',true), 'block removes connection and clears cheers');
select is(daynu_list_blocks()->0 ? 'avatar', false, 'block list does not expose blocked user avatar');
select is(daynu_list_posts('20000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'blocked profile posts hidden');
reset role;
set local role service_role;
select is(daynu_authorize_media('20000000-0000-4000-8000-000000000002','20000000-0000-4000-8000-000000000011'), false, 'block revokes photo access');
reset role;

-- Pilot restriction: invited_only=true blocks 'daynu' posts even on public profiles
insert into social_private.members values ('20000000-0000-4000-8000-000000000003');
set local role authenticated;
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(jsonb_array_length(daynu_list_posts(auth.uid())->0->'cheers'), 0, 'blocked user cheer cleared from author');
select lives_ok($$select daynu_save_profile('social_a','A','avatar_a_public','public',true)$$, 'A enables wider profile visibility');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000012','Public','monthly','daynu',false), 'audience_changed', 'pilot invited_only restricts posts to friends in backend');
reset role;

-- Open registration permits new profiles while retaining friends-only posts.
update social_private.settings set invited_only = false;
set local role authenticated;
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000012','Public','monthly','daynu',false), 'audience_changed', 'wider post rejected when invited_only is false');
select is(daynu_prepare_post('20000000-0000-4000-8000-000000000012','Shared','monthly','friends',false), 'draft', 'prepare friends-only post in open mode');
select is(daynu_publish_post('20000000-0000-4000-8000-000000000012'), 'published', 'publish friends-only post');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_list_posts('20000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'an account without a profile cannot see posts');
select lives_ok($$select daynu_save_profile('social_c','C','avatar_c','private',false)$$, 'onboard C');
select is(daynu_find_alias('social_a')->>'avatar', 'avatar_a_public', 'public profile avatar visible on lookup');
select is(jsonb_array_length(daynu_list_posts('20000000-0000-4000-8000-000000000001')), 0, 'public profile does not expose posts to strangers');
select is(daynu_set_cheer('20000000-0000-4000-8000-000000000012', true), 'unavailable', 'stranger cannot cheer post in open mode');
select is(daynu_list_posts(null), '[]'::jsonb, 'public strangers stay out of the feed');
select is(daynu_withdraw_post('20000000-0000-4000-8000-000000000012'), false, 'a viewer cannot withdraw another post');
select is(daynu_request_friend('20000000-0000-4000-8000-000000000001'), 'pending', 'send request in open mode');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_change_friend('20000000-0000-4000-8000-000000000003','accept'), true, 'accept in open mode');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_report('20000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-000000000012', 'privacy'), true, 'visible content can be reported');
select is(daynu_change_friend('20000000-0000-4000-8000-000000000001','remove'), true, 'remove friendship in open mode');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000001","role":"authenticated"}';
select lives_ok($$select daynu_save_profile('social_a','A','avatar_a_private','private',false)$$, 'owner can narrow visibility');
select is(jsonb_array_length(daynu_list_posts(auth.uid())->0->'cheers'), 0, 'narrowing visibility hides stranger cheer from author');
select lives_ok($$select daynu_save_profile('social_a','A','avatar_a_public','public',false)$$, 'owner can make profile public again');
set local request.jwt.claims = '{"sub":"20000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_list_posts('20000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'reopening profile does not widen old posts');
reset role;
update social_private.settings set enabled = false, invited_only = true;
set local role authenticated;
select is(daynu_list_posts('20000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'switch off revokes reads');
reset role;

select * from finish();
rollback;
