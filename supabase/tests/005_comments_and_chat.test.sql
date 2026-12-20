begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(65);

insert into auth.users (id) values
  ('40000000-0000-4000-8000-000000000001'),
  ('40000000-0000-4000-8000-000000000002'),
  ('40000000-0000-4000-8000-000000000003'),
  ('40000000-0000-4000-8000-000000000004');
update auth.users set email_confirmed_at = now() where id::text like '40000000%';
insert into social_private.members values
  ('40000000-0000-4000-8000-000000000001'),
  ('40000000-0000-4000-8000-000000000002'),
  ('40000000-0000-4000-8000-000000000003'),
  ('40000000-0000-4000-8000-000000000004');
update social_private.settings set enabled = true;
insert into social_private.profiles (user_id, alias, display_name, avatar) values
  ('40000000-0000-4000-8000-000000000001', 'conn_a', 'Alice', 'av_a'),
  ('40000000-0000-4000-8000-000000000002', 'conn_b', 'Bob', 'av_b'),
  ('40000000-0000-4000-8000-000000000003', 'conn_c', 'Carol', 'av_c'),
  ('40000000-0000-4000-8000-000000000004', 'conn_d', 'Dan', 'av_d');

-- Accepted friendships: A<->B and A<->C. B and C are NOT friends with each other. D is a stranger.
insert into social_private.friendships (user_low, user_high, requested_by, status, accepted_at) values
  ('40000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000002', '40000000-0000-4000-8000-000000000001', 'accepted', now()),
  ('40000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000003', '40000000-0000-4000-8000-000000000001', 'accepted', now());

-- Anonymous access denied on comments and chat RPCs.
set local role anon;
select throws_ok($$select daynu_list_comments('40000000-0000-4000-8000-000000000010')$$, '42501', null, 'anon comments denied');
select throws_ok($$select daynu_list_chats()$$, '42501', null, 'anon chats denied');
select throws_ok($$select daynu_set_comment_like(null, true)$$, '42501', null, 'anon likes denied');
select throws_ok($$select daynu_chat_post(null)$$, '42501', null, 'anon cannot open a shared post');
reset role;

set local role authenticated;
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select throws_ok($$select * from social_private.comments$$, '42501', null, 'private comments table denied');
select throws_ok($$select * from social_private.chat_messages$$, '42501', null, 'private chat table denied');
select is(daynu_get_profile('40000000-0000-4000-8000-000000000002')->>'avatar', 'av_b', 'accepted friend sees shared avatar');

-- A publishes a post.
select daynu_prepare_post('40000000-0000-4000-8000-000000000010', 'Finished 10k run', 'daily', 'friends', false) as ignored \gset
select daynu_publish_post('40000000-0000-4000-8000-000000000010') as ignored \gset

-- Stranger D cannot comment or read comments.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000004","role":"authenticated"}';
select is(daynu_list_comments('40000000-0000-4000-8000-000000000010')->>'available', 'false', 'stranger cannot read comments');
select is(daynu_get_profile('40000000-0000-4000-8000-000000000002')->>'avatar', null::text, 'stranger cannot see private avatar');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000101', '40000000-0000-4000-8000-000000000010', null, 'Hi')->>'status', 'unavailable', 'stranger cannot comment');

-- Friend B adds root comment + idempotent retry + conflicting retry rejected.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_add_comment('40000000-0000-4000-8000-000000000101', '40000000-0000-4000-8000-000000000010', null, 'Amazing job!')->>'status', 'created', 'friend B comments');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000101', '40000000-0000-4000-8000-000000000010', null, 'Amazing job!')->>'status', 'created', 'idempotent comment retry');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000101', '40000000-0000-4000-8000-000000000010', null, 'Different body')->>'status', 'unavailable', 'conflicting comment id rejected');

-- Friend C (not friend with B, but friend with A) can read B comment and reply (1 level only).
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(jsonb_array_length(daynu_list_comments('40000000-0000-4000-8000-000000000010')->'items'), 1, 'friend C sees friend B comment on A post');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000102', '40000000-0000-4000-8000-000000000010', '40000000-0000-4000-8000-000000000101', 'Totally agree!')->>'status', 'created', 'friend C replies to root');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000103', '40000000-0000-4000-8000-000000000010', '40000000-0000-4000-8000-000000000102', 'Nested reply')->>'status', 'unavailable', 'second level reply denied');
select is(daynu_edit_comment('40000000-0000-4000-8000-000000000101', 0, 'Hacked'), 'unavailable', 'cannot edit someone else comment');
select is(daynu_set_comment_like('40000000-0000-4000-8000-000000000101', true), true, 'visible comment can be liked');
select is(daynu_set_comment_like('40000000-0000-4000-8000-000000000101', true), true, 'repeated like is idempotent');
select is(daynu_list_comments('40000000-0000-4000-8000-000000000010')->'items'->0->'likes', '{"count":1,"mine":true}'::jsonb, 'like count includes viewer once');
select is(daynu_set_comment_like('40000000-0000-4000-8000-000000000101', false), true, 'viewer may remove their like');

-- B edits own comment (optimistic revision check), reports C reply, and gets reply notification.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_activity_inbox()->'items'->0->>'kind', 'comment_reply', 'B notified of reply');
select ok(length(daynu_activity_inbox()->'items'->0->>'post_title') between 1 and 120, 'reply notification includes bounded post_title');
select is(daynu_activity_post((daynu_activity_inbox()->'items'->0->>'id')::uuid)->>'comment_root_id', '40000000-0000-4000-8000-000000000101', 'reply notification points to root thread');
select is(daynu_comment_thread('40000000-0000-4000-8000-000000000010', '40000000-0000-4000-8000-000000000101')->'items'->0->'replies'->0->>'id', '40000000-0000-4000-8000-000000000102', 'exact thread includes reply');
select is(daynu_edit_comment('40000000-0000-4000-8000-000000000101', 0, 'Amazing job!!'), 'updated', 'author edits own comment');
select is(daynu_edit_comment('40000000-0000-4000-8000-000000000101', 0, 'Stale edit'), 'conflict', 'stale revision rejected');
select is(daynu_report_comment('40000000-0000-4000-8000-000000000102', 'spam'), true, 'report visible comment');

-- A receives comment activity, disables comments, and moderates B root (kept as neutral placeholder while C reply exists).
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_activity_inbox()->'items'->0->>'kind', 'comment', 'post author notified of comment');
select ok(length(daynu_activity_inbox()->'items'->0->>'post_title') between 1 and 120, 'comment notification includes bounded post_title');
select is(daynu_set_post_comments_enabled('40000000-0000-4000-8000-000000000010', false), true, 'author disables comments');
select is(daynu_add_comment('40000000-0000-4000-8000-000000000104', '40000000-0000-4000-8000-000000000010', null, 'Closed')->>'status', 'unavailable', 'new comment denied when disabled');
select is(daynu_remove_comment('40000000-0000-4000-8000-000000000101'), true, 'post author moderates comment');
select is(daynu_list_comments('40000000-0000-4000-8000-000000000010')->'items'->0->>'state', 'removed_by_post_author', 'removed root kept neutral while reply exists');
select is(daynu_list_comments('40000000-0000-4000-8000-000000000010')->'items'->0->'likes', '{"count":0,"mine":false}'::jsonb, 'removed root hides likes');

-- CHAT: Stranger D cannot chat with A.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000004","role":"authenticated"}';
select is(daynu_set_comment_like('40000000-0000-4000-8000-000000000102', true), false, 'stranger cannot like private reply');
select is(daynu_send_message('40000000-0000-4000-8000-000000000201', '40000000-0000-4000-8000-000000000001', 'Hello', null, null)->>'status', 'unavailable', 'stranger cannot send chat');

-- A sends text message + post_ref to friend B; idempotent retry works; B reads, replies with quote, marks read, mutes.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_send_message('40000000-0000-4000-8000-000000000201', '40000000-0000-4000-8000-000000000002', 'Hey Bob!', null, null)->>'status', 'sent', 'A sends chat to B');
select is(daynu_send_message('40000000-0000-4000-8000-000000000201', '40000000-0000-4000-8000-000000000002', 'Hey Bob!', null, null)->>'status', 'sent', 'idempotent chat retry');
select is(daynu_send_message('40000000-0000-4000-8000-000000000202', '40000000-0000-4000-8000-000000000002', 'Look at this', null, '40000000-0000-4000-8000-000000000010')->>'status', 'sent', 'A shares visible post ref in chat');

set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_list_chats()->0->>'unread_count', '2', 'B sees 2 unread messages');
select is(daynu_mark_chat_read('40000000-0000-4000-8000-000000000001', 2), true, 'B marks chat read');
select is(daynu_list_chats()->0->>'unread_count', '0', 'B unread count is 0 after mark');
select is(daynu_set_chat_muted('40000000-0000-4000-8000-000000000001', true), true, 'B mutes chat');
select is(daynu_send_message('40000000-0000-4000-8000-000000000203', '40000000-0000-4000-8000-000000000001', 'Nice run!', '40000000-0000-4000-8000-000000000201', null)->>'status', 'sent', 'B replies with quote');
select is(daynu_chat_post('40000000-0000-4000-8000-000000000202')->>'body', 'Finished 10k run', 'recipient opens original shared post');

set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_prepare_direct_post('40000000-0000-4000-8000-000000000204', '40000000-0000-4000-8000-000000000002', 'Private weekly goal', 'weekly', true), 'draft', 'author prepares private copy for B');
select is(daynu_prepare_direct_post('40000000-0000-4000-8000-000000000204', '40000000-0000-4000-8000-000000000003', 'Private weekly goal', 'weekly', true), 'unavailable', 'retry cannot change recipient');
select is(daynu_send_direct_post('40000000-0000-4000-8000-000000000204'), 'photo_pending', 'private copy is not sent before its selected photo is ready');
reset role;
insert into social_private.post_media (post_id, lease, upload_until, photo_bytes, thumbnail_bytes)
values ('40000000-0000-4000-8000-000000000204', gen_random_uuid(), now(), 20, 10);
set local role authenticated;
select is(daynu_send_direct_post('40000000-0000-4000-8000-000000000204'), 'sent', 'private copy creates a chat message');
select is(daynu_send_direct_post('40000000-0000-4000-8000-000000000204'), 'sent', 'retry is idempotent');
select is(jsonb_array_length(daynu_list_posts('40000000-0000-4000-8000-000000000001')), 1, 'private share stays out of author publications');

set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_chat_post('40000000-0000-4000-8000-000000000204'), null::jsonb, 'another friend cannot open the message');
select is(daynu_list_comments('40000000-0000-4000-8000-000000000204')->>'available', 'false', 'another friend cannot open the private post by ID');
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_chat_post('40000000-0000-4000-8000-000000000204')->>'has_photo', 'true', 'recipient opens the private goal with its photo');
select is(jsonb_array_length(daynu_list_posts(null)), 1, 'private share is absent from recipient feed');
reset role;
select is(daynu_authorize_media('40000000-0000-4000-8000-000000000002', '40000000-0000-4000-8000-000000000204'), true, 'recipient can download private photo');
select is(daynu_authorize_media('40000000-0000-4000-8000-000000000003', '40000000-0000-4000-8000-000000000204'), false, 'another friend cannot download private photo');
set local role authenticated;
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_withdraw_message('40000000-0000-4000-8000-000000000204'), true, 'author can revoke the private copy');
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_chat_post('40000000-0000-4000-8000-000000000204'), null::jsonb, 'withdrawal revokes chat access');

-- A withdraws post -> post_ref in chat becomes ref_unavailable with no leaked text.
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select daynu_withdraw_post('40000000-0000-4000-8000-000000000010') as ignored \gset
select is(daynu_list_messages('40000000-0000-4000-8000-000000000002')->'items'->1->>'ref_unavailable', 'true', 'withdrawn post ref marked unavailable');

-- Unfriend hides chat; blocking permanently closes stage and wipes previous stage messages.
select is(daynu_change_friend('40000000-0000-4000-8000-000000000002', 'remove'), true, 'A removes friend B');
select is(daynu_list_messages('40000000-0000-4000-8000-000000000002')->>'available', 'false', 'unfriend hides chat history');
select is(daynu_set_block('40000000-0000-4000-8000-000000000002', true), true, 'A blocks B and closes chat stage');
select is(daynu_set_block('40000000-0000-4000-8000-000000000002', false), true, 'A unblocks B');

select * from finish();
rollback;
