begin;
create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(16);

insert into auth.users (id, email_confirmed_at) values
 ('40000000-0000-4000-8000-000000000001', now()),
 ('40000000-0000-4000-8000-000000000002', now()),
 ('40000000-0000-4000-8000-000000000003', null);
insert into social_private.members values ('40000000-0000-4000-8000-000000000001');
insert into social_private.profiles (user_id, alias, display_name, visibility) values
 ('40000000-0000-4000-8000-000000000001', 'legacy_author', 'Author', 'public');
insert into social_private.posts (id,author_id,body,goal_kind,audience,state,wants_photo,published_at) values
 ('40000000-0000-4000-8000-000000000010','40000000-0000-4000-8000-000000000001','Legacy post','daily','daynu','published',true,now());
update social_private.settings set enabled = true, invited_only = true;

set local role authenticated;
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_social_status()->>'eligible', 'false', 'verified nonmember excluded by invitation list');
reset role;
update social_private.settings set invited_only = false;
set local role authenticated;
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000003","role":"authenticated"}';
select is(daynu_social_status()->>'eligible', 'false', 'unverified identity excluded even with open registration');
select throws_ok($$select daynu_save_profile('unverified','Unverified',null,'private',false)$$,'42501','social_unavailable','unverified cannot create profile');
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_social_status()->>'eligible', 'true', 'verified nonmember can enter');
select is(daynu_save_profile('new_profile','New','test','private',true), auth.uid(), 'self-service profile');
select throws_ok($$insert into social_private.members values (auth.uid())$$,'42501',null,'client cannot grant membership');
select is(daynu_list_posts('40000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'legacy public post stays hidden from stranger');
select is(daynu_get_profile('40000000-0000-4000-8000-000000000001')->>'posts_count', '0', 'public profile count does not reveal posts');
select is(daynu_list_posts(null), '[]'::jsonb, 'feed has no strangers');
select is(daynu_request_friend('40000000-0000-4000-8000-000000000001'),'pending','self-service friend request');
select is(daynu_list_posts('40000000-0000-4000-8000-000000000001'), '[]'::jsonb, 'pending relationship stays private');
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000001","role":"authenticated"}';
select is(daynu_prepare_post('40000000-0000-4000-8000-000000000011','Public?','daily','daynu',false),
          'audience_changed','legacy client cannot create a global post');
select is(daynu_change_friend('40000000-0000-4000-8000-000000000002','accept'),true,'accept friendship');
set local request.jwt.claims = '{"sub":"40000000-0000-4000-8000-000000000002","role":"authenticated"}';
select is(daynu_list_posts(null)->0->>'body','Legacy post','accepted friend can read legacy post');
select is(daynu_change_friend('40000000-0000-4000-8000-000000000001','remove'),true,'remove friendship');
reset role;
update social_private.settings set enabled = false;
set local role authenticated;
select is(daynu_social_status()->>'eligible', 'false', 'stop switch works in open mode');

select * from finish();
rollback;
