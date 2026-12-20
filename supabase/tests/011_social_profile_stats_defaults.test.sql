begin;
select plan(6);

reset role;
insert into auth.users (id, email)
values
    ('cccccccc-cccc-4ccc-8ccc-ccccccccccc1', 'stats-new@example.test'),
    ('dddddddd-dddd-4ddd-8ddd-ddddddddddd2', 'stats-stranger@example.test')
on conflict (id) do nothing;

-- New profile gets friend-visible stats enabled by default
set local role authenticated;
select set_config('request.jwt.claim.sub', 'cccccccc-cccc-4ccc-8ccc-ccccccccccc1', true);

select ok(
    public.daynu_save_profile('statsnew', 'Stats New', 'avatar-v1', 'public', true) is not null,
    'New user creates social profile'
);

select is(
    (public.daynu_get_profile('cccccccc-cccc-4ccc-8ccc-ccccccccccc1')->>'share_streak')::boolean,
    true,
    'share_streak defaults to true for new profiles'
);

select is(
    (public.daynu_get_profile('cccccccc-cccc-4ccc-8ccc-ccccccccccc1')->>'share_active_days')::boolean,
    true,
    'share_active_days defaults to true for new profiles'
);

select is(
    (public.daynu_get_profile('cccccccc-cccc-4ccc-8ccc-ccccccccccc1')->>'share_completed_goals')::boolean,
    true,
    'share_completed_goals defaults to true for new profiles'
);

-- Sync stats and verify a non-friend cannot see them even on a public profile
select ok(
    public.daynu_sync_profile_stats(7, 14, 30, 42),
    'Owner syncs aggregate stats'
);

select set_config('request.jwt.claim.sub', 'dddddddd-dddd-4ddd-8ddd-ddddddddddd2', true);
select is(
    (public.daynu_get_profile('cccccccc-cccc-4ccc-8ccc-ccccccccccc1')->>'current_streak'),
    null,
    'Non-friend cannot see stats even when profile is public'
);

select * from finish();
rollback;
