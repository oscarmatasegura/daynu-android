create table social_private.posts (
  id uuid primary key,
  author_id uuid not null references social_private.profiles on delete cascade,
  body text not null check (char_length(trim(body)) between 1 and 500),
  goal_kind text not null check (goal_kind in ('daily', 'weekly', 'monthly')),
  audience text not null check (audience in ('friends', 'daynu')),
  state text not null default 'draft' check (state in ('draft', 'published', 'withdrawn')),
  wants_photo boolean not null,
  created_at timestamptz not null default now(),
  published_at timestamptz,
  check (state <> 'published' or published_at is not null)
);
create index posts_published_author on social_private.posts (author_id, published_at desc, id desc)
  where state = 'published';
create index posts_expired_drafts on social_private.posts (created_at) where state = 'draft';

create table social_private.post_media (
  post_id uuid primary key references social_private.posts on delete cascade,
  lease uuid not null,
  upload_until timestamptz not null,
  photo_bytes integer check (photo_bytes between 1 and 1048576),
  thumbnail_bytes integer check (thumbnail_bytes between 1 and 262144),
  check ((photo_bytes is null) = (thumbnail_bytes is null))
);

create table social_private.reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid references auth.users on delete set null,
  subject_id uuid references social_private.profiles on delete set null,
  post_id uuid references social_private.posts on delete set null,
  reason text not null check (reason in ('harassment', 'privacy', 'unsafe', 'spam', 'other')),
  created_at timestamptz not null default now(),
  resolved_at timestamptz
);

create table social_private.cleanup_jobs (
  kind text check (kind in ('media', 'account')),
  target_id uuid,
  owner_id uuid not null,
  available_at timestamptz not null default now(),
  primary key (kind, target_id)
);
create index cleanup_due on social_private.cleanup_jobs (available_at);
create index cleanup_owner on social_private.cleanup_jobs (owner_id, kind);

alter table social_private.posts enable row level security;
alter table social_private.post_media enable row level security;
alter table social_private.reports enable row level security;
alter table social_private.cleanup_jobs enable row level security;
grant select, update on social_private.reports to service_role;

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('daynu-social', 'daynu-social', false, 1048576, array['image/jpeg']);
-- Guard against wider bucket policies added by unrelated features.
create policy daynu_social_service_only on storage.objects as restrictive for all to anon, authenticated
  using (bucket_id <> 'daynu-social') with check (bucket_id <> 'daynu-social');

create function social_private.limit_profile_visibility() returns trigger
language plpgsql set search_path = '' as $$
begin
  if new.visibility = 'private' and old.visibility = 'public' then
    update social_private.posts set audience = 'friends' where author_id = new.user_id and audience = 'daynu';
  end if;
  return new;
end;
$$;
create trigger profiles_reduce_post_audience after update of visibility on social_private.profiles
  for each row execute function social_private.limit_profile_visibility();

create function social_private.can_read_post(viewer uuid, item social_private.posts) returns boolean
language sql stable set search_path = '' as $$
  select item.state = 'published' and social_private.eligible(viewer)
    and exists (select from social_private.profiles where user_id = viewer)
    and social_private.eligible(item.author_id)
    and not social_private.blocked(viewer, item.author_id)
    and (
      viewer = item.author_id or social_private.friends(viewer, item.author_id)
      or (item.audience = 'daynu' and exists (
        select from social_private.profiles where user_id = item.author_id and visibility = 'public'
      ))
    )
$$;

create function public.daynu_prepare_post(
  p_id uuid, p_body text, p_goal_kind text, p_audience text, p_photo boolean
) returns text language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare visibility_now text;
declare old_item social_private.posts;
begin
  -- Profile first, then post. A concurrent privacy change cannot publish a broader audience.
  select visibility into visibility_now from social_private.profiles where user_id = viewer and not deleting for update;
  if not found then return 'unavailable'; end if;
  select * into old_item from social_private.posts where id = p_id;
  if found then
    if old_item.author_id <> viewer then return 'unavailable'; end if;
    return old_item.state;
  end if;
  if not social_private.consume(viewer, 'post', 5) then return 'rate_limited'; end if;
  if p_audience = 'daynu' and visibility_now <> 'public' then return 'audience_changed'; end if;
  insert into social_private.posts (id, author_id, body, goal_kind, audience, wants_photo)
    values (p_id, viewer, trim(p_body), p_goal_kind, p_audience, p_photo)
    on conflict (id) do nothing;
  if not found then return 'unavailable'; end if;
  return 'draft';
end;
$$;

create function public.daynu_publish_post(p_id uuid) returns text
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
begin
  perform 1 from social_private.profiles where user_id = viewer and not deleting for update;
  if not found then return 'unavailable'; end if;
  select * into item from social_private.posts where id = p_id and author_id = viewer for update;
  if not found then return 'unavailable'; end if;
  if item.state <> 'draft' then return item.state; end if;
  if item.created_at <= now() - interval '24 hours' then return 'expired'; end if;
  if item.wants_photo and not exists (
    select from social_private.post_media where post_id = p_id and photo_bytes is not null
  ) then return 'photo_pending'; end if;
  update social_private.posts set state = 'published', published_at = now() where id = p_id;
  return 'published';
end;
$$;

create function social_private.queue_media(p_id uuid, owner uuid) returns void
language sql set search_path = '' as $$
  insert into social_private.cleanup_jobs (kind, target_id, owner_id, available_at)
  select 'media', p_id, owner, greatest(now(), m.upload_until)
  from social_private.post_media m where m.post_id = p_id
  on conflict (kind, target_id) do nothing
$$;

create function public.daynu_withdraw_post(p_id uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  update social_private.posts set state = 'withdrawn' where id = p_id and author_id = viewer;
  if not found then return false; end if;
  perform social_private.queue_media(p_id, viewer);
  return true;
end;
$$;

create function public.daynu_list_posts(
  p_author uuid, p_before_at timestamptz default null, p_before_id uuid default null
) returns jsonb language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(to_jsonb(page) order by page.published_at desc, page.id desc), '[]'::jsonb)
  from (
    select p.id, p.author_id, a.alias, a.display_name, p.body, p.goal_kind, p.audience,
      p.published_at, p.wants_photo as has_photo
    from social_private.posts p join social_private.profiles a on a.user_id = p.author_id
    where p.state = 'published' and social_private.can_read_post(auth.uid(), p)
      and (
        (p_author is not null and p.author_id = p_author)
        or (p_author is null and social_private.friends(auth.uid(), p.author_id))
      )
      and (p_before_at is null or (p.published_at, p.id) < (p_before_at, p_before_id))
    order by p.published_at desc, p.id desc
    limit 20
  ) page
$$;

create function public.daynu_report(p_user uuid, p_post uuid, p_reason text) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
declare subject uuid := p_user;
begin
  if not social_private.consume(viewer, 'report', 10) then return false; end if;
  if p_post is not null then
    select * into item from social_private.posts where id = p_post;
    if not found or not social_private.can_read_post(viewer, item) then return false; end if;
    subject := item.author_id;
  elsif public.daynu_get_profile(p_user) is null and not exists (
    select from social_private.friendships where user_low = least(viewer, p_user)
      and user_high = greatest(viewer, p_user)
  ) then return false;
  end if;
  if subject is null or subject = viewer then return false; end if;
  insert into social_private.reports (reporter_id, subject_id, post_id, reason)
    values (viewer, subject, p_post, p_reason);
  return true;
end;
$$;

-- The Edge handler supplies the verified user id. These functions are service-role only.
create function public.daynu_reserve_media(p_viewer uuid, p_id uuid) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare item social_private.posts;
declare media social_private.post_media;
declare upload_id uuid := gen_random_uuid();
begin
  select * into item from social_private.posts where id = p_id and author_id = p_viewer for update;
  if not found or not social_private.eligible(p_viewer) or item.state <> 'draft'
    or not item.wants_photo or item.created_at <= now() - interval '24 hours'
  then return null; end if;
  select * into media from social_private.post_media where post_id = p_id;
  if media.photo_bytes is not null then return jsonb_build_object('ready', true); end if;
  if media.upload_until > now() then return jsonb_build_object('busy', true); end if;
  insert into social_private.post_media (post_id, lease, upload_until)
    values (p_id, upload_id, now() + interval '5 minutes')
    on conflict (post_id) do update set lease = excluded.lease, upload_until = excluded.upload_until;
  return jsonb_build_object('lease', upload_id);
end;
$$;

create function public.daynu_complete_media(p_id uuid, p_lease uuid, p_photo integer, p_thumbnail integer) returns boolean
language plpgsql security definer set search_path = '' as $$
begin
  perform 1 from social_private.posts where id = p_id and state = 'draft' for update;
  if not found then return false; end if;
  update social_private.post_media set photo_bytes = p_photo, thumbnail_bytes = p_thumbnail
    where post_id = p_id and lease = p_lease and upload_until > now();
  return found;
end;
$$;

create function public.daynu_release_media(p_id uuid, p_lease uuid) returns void
language sql security definer set search_path = '' as $$
  update social_private.post_media set upload_until = now()
    where post_id = p_id and lease = p_lease and photo_bytes is null
$$;

create function public.daynu_authorize_media(p_viewer uuid, p_id uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
begin
  if not exists (
    select from social_private.posts p join social_private.post_media m on m.post_id = p.id
    where p.id = p_id and m.photo_bytes is not null and social_private.can_read_post(p_viewer, p)
  ) then return false; end if;
  return social_private.consume(p_viewer, 'media_read', 500);
end;
$$;

create function public.daynu_begin_account_delete(p_user uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare item uuid;
begin
  update social_private.profiles set deleting = true where user_id = p_user;
  update social_private.posts set state = 'withdrawn' where author_id = p_user;
  for item in select id from social_private.posts where author_id = p_user loop
    perform social_private.queue_media(item, p_user);
  end loop;
  insert into social_private.cleanup_jobs (kind, target_id, owner_id)
    values ('account', p_user, p_user) on conflict do nothing;
end;
$$;

create function public.daynu_cleanup_batch(p_owner uuid default null) returns jsonb
language plpgsql security definer set search_path = '' as $$
declare item record;
declare result jsonb;
begin
  if p_owner is null then
    for item in
      update social_private.posts set state = 'withdrawn'
      where state = 'draft' and created_at <= now() - interval '24 hours'
      returning id, author_id
    loop
      perform social_private.queue_media(item.id, item.author_id);
    end loop;
    delete from social_private.posts p where p.state = 'withdrawn'
      and p.created_at < now() - interval '7 days'
      and not exists (select from social_private.post_media m where m.post_id = p.id);
    delete from social_private.rate_limits where window_day < (now() at time zone 'UTC')::date - 2;
    delete from social_private.invitations where expires_at < now() - interval '7 days';
  end if;
  select coalesce(jsonb_agg(to_jsonb(due)), '[]'::jsonb) into result
  from (
    select j.kind, j.target_id from social_private.cleanup_jobs j
    where j.available_at <= now() and (p_owner is null or j.owner_id = p_owner)
      and (j.kind = 'media' or not exists (
        select from social_private.cleanup_jobs m where m.owner_id = j.owner_id and m.kind = 'media'
      ))
    order by j.available_at, j.target_id
    limit 20
  ) due;
  return result;
end;
$$;

create function public.daynu_finish_cleanup(p_kind text, p_id uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  delete from social_private.cleanup_jobs where kind = p_kind and target_id = p_id;
  if found and p_kind = 'media' then delete from social_private.post_media where post_id = p_id; end if;
end;
$$;

revoke execute on all functions in schema social_private from public, anon, authenticated;
revoke execute on function public.daynu_prepare_post(uuid,text,text,text,boolean), public.daynu_publish_post(uuid),
  public.daynu_withdraw_post(uuid), public.daynu_list_posts(uuid,timestamptz,uuid), public.daynu_report(uuid,uuid,text)
  from public, anon, authenticated;
grant execute on function public.daynu_prepare_post(uuid,text,text,text,boolean), public.daynu_publish_post(uuid),
  public.daynu_withdraw_post(uuid), public.daynu_list_posts(uuid,timestamptz,uuid), public.daynu_report(uuid,uuid,text)
  to authenticated;
revoke execute on function public.daynu_reserve_media(uuid,uuid), public.daynu_complete_media(uuid,uuid,integer,integer),
  public.daynu_release_media(uuid,uuid), public.daynu_authorize_media(uuid,uuid), public.daynu_begin_account_delete(uuid),
  public.daynu_cleanup_batch(uuid), public.daynu_finish_cleanup(text,uuid) from public, anon, authenticated;
grant execute on function public.daynu_reserve_media(uuid,uuid), public.daynu_complete_media(uuid,uuid,integer,integer),
  public.daynu_release_media(uuid,uuid), public.daynu_authorize_media(uuid,uuid), public.daynu_begin_account_delete(uuid),
  public.daynu_cleanup_batch(uuid), public.daynu_finish_cleanup(text,uuid) to service_role;
