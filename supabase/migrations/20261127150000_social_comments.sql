-- DAYNU-SOCIAL-COMMENTS (v0.11 — Daynu Connect):
-- Friends-only comments with one level of replies, editing with optimistic revision checks,
-- author & post-author moderation, per-post toggle, activity notifications, and reporting.

alter table social_private.posts
  add column comments_enabled boolean not null default true;

create table social_private.comments (
  id uuid primary key,
  post_id uuid not null references social_private.posts on delete cascade,
  author_id uuid not null references social_private.profiles on delete cascade,
  parent_id uuid references social_private.comments on delete cascade,
  body text not null default '',
  state text not null default 'active' check (state in ('active', 'withdrawn', 'removed_by_post_author')),
  revision integer not null default 0 check (revision >= 0),
  created_at timestamptz not null default now(),
  edited_at timestamptz,
  check (state <> 'active' or char_length(trim(body)) between 1 and 500)
);

alter table social_private.comments enable row level security;
create index comments_post_roots on social_private.comments (post_id, created_at asc, id asc) where parent_id is null;
create index comments_parent_replies on social_private.comments (parent_id, created_at asc, id asc) where parent_id is not null;
create index comments_author on social_private.comments (author_id);

alter table social_private.reports
  add column comment_id uuid references social_private.comments on delete set null;

-- Extend activity table to support comment & comment_reply events (deduplicated per comment + recipient).
alter table social_private.activity
  add column comment_id uuid references social_private.comments on delete cascade;

alter table social_private.activity drop constraint if exists activity_kind_check;
alter table social_private.activity
  add constraint activity_kind_check
  check (kind in ('friend_request', 'friend_accepted', 'cheer', 'comment', 'comment_reply'));

alter table social_private.activity drop constraint if exists activity_check1;
alter table social_private.activity
  add constraint activity_source_check
  check (
    (kind in ('friend_request', 'friend_accepted') and post_id is null and comment_id is null)
    or (kind = 'cheer' and post_id is not null and comment_id is null)
    or (kind in ('comment', 'comment_reply') and post_id is not null and comment_id is not null)
  );

create unique index activity_comment_once
  on social_private.activity (comment_id, recipient_id)
  where comment_id is not null;

create function social_private.can_read_comment(
  viewer uuid, c social_private.comments, p social_private.posts
) returns boolean
language sql stable set search_path = '' as $$
  select social_private.can_read_post(viewer, p)
    and social_private.eligible(c.author_id)
    and not social_private.blocked(viewer, c.author_id)
    and (c.author_id = p.author_id or social_private.friends(c.author_id, p.author_id))
$$;

create or replace function social_private.activity_visible(viewer uuid, event social_private.activity) returns boolean
language sql stable set search_path = '' as $$
  select event.recipient_id = viewer and event.created_at >= now() - interval '30 days'
    and social_private.eligible(event.actor_id) and not social_private.blocked(viewer, event.actor_id)
    and case event.kind
      when 'friend_request' then exists (
        select from social_private.friendships f
        where (f.user_low, f.user_high) = (least(viewer, event.actor_id), greatest(viewer, event.actor_id))
          and f.status = 'pending' and f.requested_by = event.actor_id
      )
      when 'friend_accepted' then social_private.friends(viewer, event.actor_id)
      when 'cheer' then exists (
        select from social_private.posts p
        join social_private.cheers c on c.post_id = p.id and c.user_id = event.actor_id
        where p.id = event.post_id and p.author_id = viewer
          and social_private.can_read_post(viewer, p) and social_private.can_read_post(event.actor_id, p)
      )
      when 'comment' then exists (
        select from social_private.posts p
        join social_private.comments c on c.id = event.comment_id and c.post_id = p.id
        where p.id = event.post_id and p.author_id = viewer
          and c.state = 'active' and c.author_id = event.actor_id
          and social_private.can_read_comment(viewer, c, p)
      )
      when 'comment_reply' then exists (
        select from social_private.posts p
        join social_private.comments c on c.id = event.comment_id and c.post_id = p.id
        join social_private.comments r on r.id = c.parent_id and r.author_id = viewer
        where p.id = event.post_id
          and c.state = 'active' and c.author_id = event.actor_id
          and r.state = 'active'
          and social_private.can_read_comment(viewer, r, p)
          and social_private.can_read_comment(viewer, c, p)
      )
      else false
    end
$$;

create or replace function public.daynu_activity_post(p_event uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare result jsonb;
begin
  select jsonb_build_object('id', p.id, 'author_id', p.author_id, 'display_name', author.display_name,
    'alias', author.alias, 'avatar', author.avatar, 'body', p.body, 'goal_kind', p.goal_kind,
    'audience', p.audience, 'published_at', p.published_at, 'has_photo', p.wants_photo,
    'comments_enabled', p.comments_enabled)
  into result
  from social_private.activity a join social_private.posts p on p.id = a.post_id
  join social_private.profiles author on author.user_id = p.author_id
  where a.id = p_event and a.recipient_id = viewer and a.kind in ('cheer', 'comment', 'comment_reply')
    and social_private.activity_visible(viewer, a);
  return result;
end;
$$;

create or replace function public.daynu_list_posts(
  p_author uuid, p_before_at timestamptz default null, p_before_id uuid default null
) returns jsonb language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(to_jsonb(page) order by page.published_at desc, page.id desc), '[]'::jsonb)
  from (
    select p.id, p.author_id, a.alias, a.display_name, a.avatar, p.body, p.goal_kind, p.audience,
      p.published_at, p.wants_photo as has_photo, p.comments_enabled,
      (
        select count(*)::integer from social_private.comments c
        left join social_private.comments r on r.id = c.parent_id
        where c.post_id = p.id and c.state = 'active'
          and social_private.can_read_comment(auth.uid(), c, p)
          and (c.parent_id is null or social_private.can_read_comment(auth.uid(), r, p))
      ) as comment_count,
      exists (
        select from social_private.cheers c where c.post_id = p.id and c.user_id = auth.uid()
      ) as cheered_by_me,
      case when p.author_id = auth.uid() then coalesce((
        select jsonb_agg(jsonb_build_object(
          'user_id', cp.user_id,
          'alias', cp.alias,
          'display_name', cp.display_name,
          'avatar', cp.avatar
        ) order by c.created_at desc)
        from social_private.cheers c
        join social_private.profiles cp on cp.user_id = c.user_id
        where c.post_id = p.id and not cp.deleting
          and social_private.can_read_post(cp.user_id, p)
      ), '[]'::jsonb) else '[]'::jsonb end as cheers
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

create function public.daynu_add_comment(
  p_id uuid, p_post uuid, p_parent uuid default null, p_body text default ''
) returns jsonb language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean text := trim(coalesce(p_body, ''));
declare item social_private.posts;
declare parent_row social_private.comments;
declare existing social_private.comments;
declare inserted social_private.comments;
begin
  if p_id is null or p_post is null or char_length(clean) not between 1 and 500 then
    return jsonb_build_object('status', 'unavailable');
  end if;

  select * into existing from social_private.comments where id = p_id;
  if found then
    if existing.author_id = viewer and existing.post_id = p_post
      and existing.parent_id is not distinct from p_parent and existing.body = clean
    then
      return jsonb_build_object('status', 'created', 'id', existing.id, 'revision', existing.revision, 'created_at', existing.created_at);
    end if;
    return jsonb_build_object('status', 'unavailable');
  end if;

  select * into item from social_private.posts where id = p_post;
  if not found then return jsonb_build_object('status', 'unavailable'); end if;
  if item.author_id <> viewer then
    perform social_private.lock_pair(viewer, item.author_id);
  end if;

  select * into item from social_private.posts where id = p_post;
  if not found or not item.comments_enabled or not social_private.can_read_post(viewer, item) then
    return jsonb_build_object('status', 'unavailable');
  end if;

  if p_parent is not null then
    select * into parent_row from social_private.comments where id = p_parent and post_id = p_post;
    if not found or parent_row.parent_id is not null or parent_row.state <> 'active'
      or not social_private.can_read_comment(viewer, parent_row, item)
    then
      return jsonb_build_object('status', 'unavailable');
    end if;
  end if;

  if not social_private.consume(viewer, 'comment', 60) then
    return jsonb_build_object('status', 'rate_limited');
  end if;

  insert into social_private.comments (id, post_id, author_id, parent_id, body)
    values (p_id, p_post, viewer, p_parent, clean)
    returning * into inserted;

  -- Notify post author (if not self) and root comment author (if reply, distinct from self and post author).
  if item.author_id <> viewer then
    insert into social_private.activity (recipient_id, actor_id, kind, post_id, comment_id)
      values (item.author_id, viewer, 'comment', p_post, inserted.id)
      on conflict do nothing;
  end if;
  if p_parent is not null and parent_row.author_id <> viewer and parent_row.author_id <> item.author_id then
    insert into social_private.activity (recipient_id, actor_id, kind, post_id, comment_id)
      values (parent_row.author_id, viewer, 'comment_reply', p_post, inserted.id)
      on conflict do nothing;
  end if;

  return jsonb_build_object('status', 'created', 'id', inserted.id, 'revision', inserted.revision, 'created_at', inserted.created_at);
end;
$$;

create function public.daynu_edit_comment(
  p_id uuid, p_expected_revision integer, p_body text
) returns text language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare clean text := trim(coalesce(p_body, ''));
declare c social_private.comments;
declare item social_private.posts;
begin
  if p_id is null or p_expected_revision is null or char_length(clean) not between 1 and 500 then
    return 'unavailable';
  end if;
  select * into c from social_private.comments where id = p_id for update;
  if not found or c.author_id <> viewer or c.state <> 'active' then return 'unavailable'; end if;
  select * into item from social_private.posts where id = c.post_id;
  if not found or not social_private.can_read_comment(viewer, c, item) then return 'unavailable'; end if;
  if c.revision <> p_expected_revision then return 'conflict'; end if;
  update social_private.comments
    set body = clean, revision = revision + 1, edited_at = now()
    where id = p_id;
  return 'updated';
end;
$$;

create function public.daynu_remove_comment(p_id uuid) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare c social_private.comments;
declare item social_private.posts;
begin
  if p_id is null then return false; end if;
  select * into c from social_private.comments where id = p_id for update;
  if not found or c.state <> 'active' then return false; end if;
  select * into item from social_private.posts where id = c.post_id;
  if not found then return false; end if;
  if c.author_id = viewer then
    update social_private.comments set state = 'withdrawn', body = '', edited_at = now() where id = p_id;
    return true;
  elsif item.author_id = viewer then
    update social_private.comments set state = 'removed_by_post_author', body = '', edited_at = now() where id = p_id;
    return true;
  end if;
  return false;
end;
$$;

create function public.daynu_set_post_comments_enabled(p_post uuid, p_enabled boolean) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
begin
  if p_post is null or p_enabled is null then return false; end if;
  update social_private.posts set comments_enabled = p_enabled
    where id = p_post and author_id = viewer and state = 'published';
  return found;
end;
$$;

create function public.daynu_list_comments(
  p_post uuid, p_after_at timestamptz default null, p_after_id uuid default null
) returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare item social_private.posts;
declare items jsonb := '[]'::jsonb;
declare more boolean := false;
begin
  select * into item from social_private.posts where id = p_post;
  if not found or not social_private.can_read_post(viewer, item) then
    return jsonb_build_object('available', false, 'comments_enabled', false, 'items', '[]'::jsonb, 'more', false);
  end if;

  with visible_roots as (
    select r.*,
      (
        select coalesce(jsonb_agg(jsonb_build_object(
          'id', rep.id,
          'parent_id', rep.parent_id,
          'author_id', rep.author_id,
          'alias', rp.alias,
          'display_name', rp.display_name,
          'avatar', case when rp.visibility = 'public' or rep.author_id = viewer or social_private.friends(viewer, rep.author_id) then rp.avatar end,
          'body', rep.body,
          'state', rep.state,
          'revision', rep.revision,
          'created_at', rep.created_at,
          'edited_at', rep.edited_at
        ) order by rep.created_at asc, rep.id asc), '[]'::jsonb)
        from social_private.comments rep
        join social_private.profiles rp on rp.user_id = rep.author_id
        where rep.parent_id = r.id and rep.state = 'active'
          and social_private.can_read_comment(viewer, rep, item)
      ) as replies
    from social_private.comments r
    where r.post_id = p_post and r.parent_id is null
      and social_private.can_read_comment(viewer, r, item)
      and (p_after_at is null or (r.created_at, r.id) > (p_after_at, p_after_id))
  ),
  filtered as (
    select vr.id, vr.author_id,
      case when vr.state = 'active' then ap.alias end as alias,
      case when vr.state = 'active' then ap.display_name end as display_name,
      case when vr.state = 'active' and (ap.visibility = 'public' or vr.author_id = viewer or social_private.friends(viewer, vr.author_id)) then ap.avatar end as avatar,
      vr.body, vr.state, vr.revision, vr.created_at, vr.edited_at, vr.replies
    from visible_roots vr
    join social_private.profiles ap on ap.user_id = vr.author_id
    where vr.state = 'active' or jsonb_array_length(vr.replies) > 0
    order by vr.created_at asc, vr.id asc
    limit 21
  )
  select count(*) > 20, coalesce((
    select jsonb_agg(to_jsonb(rows) order by rows.created_at asc, rows.id asc)
    from (select * from filtered order by created_at asc, id asc limit 20) rows
  ), '[]'::jsonb)
  into more, items from filtered;

  return jsonb_build_object(
    'available', true,
    'comments_enabled', item.comments_enabled,
    'items', items,
    'more', more
  );
end;
$$;

create function public.daynu_report_comment(p_comment uuid, p_reason text) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare c social_private.comments;
declare item social_private.posts;
begin
  if p_comment is null or p_reason not in ('harassment', 'privacy', 'unsafe', 'spam', 'other') then
    return false;
  end if;
  select * into c from social_private.comments where id = p_comment;
  if not found or c.state <> 'active' or c.author_id = viewer then return false; end if;
  select * into item from social_private.posts where id = c.post_id;
  if not found or not social_private.can_read_comment(viewer, c, item) then return false; end if;
  if not social_private.consume(viewer, 'report', 10) then return false; end if;
  insert into social_private.reports (reporter_id, subject_id, post_id, comment_id, reason)
    values (viewer, c.author_id, c.post_id, c.id, p_reason);
  return true;
end;
$$;

create or replace function public.daynu_begin_account_delete(p_user uuid) returns void
language plpgsql security definer set search_path = '' as $$
declare item uuid;
begin
  update social_private.profiles set deleting = true where user_id = p_user;
  delete from social_private.cheers where user_id = p_user;
  update social_private.comments set state = 'withdrawn', body = '', edited_at = now() where author_id = p_user;
  update social_private.posts set state = 'withdrawn' where author_id = p_user;
  for item in select id from social_private.posts where author_id = p_user loop
    perform social_private.queue_media(item, p_user);
  end loop;
  insert into social_private.cleanup_jobs (kind, target_id, owner_id)
    values ('account', p_user, p_user) on conflict do nothing;
end;
$$;

revoke execute on function social_private.can_read_comment(uuid, social_private.comments, social_private.posts)
  from public, anon, authenticated;
revoke execute on function public.daynu_add_comment(uuid, uuid, uuid, text),
  public.daynu_edit_comment(uuid, integer, text),
  public.daynu_remove_comment(uuid),
  public.daynu_set_post_comments_enabled(uuid, boolean),
  public.daynu_list_comments(uuid, timestamptz, uuid),
  public.daynu_report_comment(uuid, text)
  from public, anon, authenticated;
grant execute on function public.daynu_add_comment(uuid, uuid, uuid, text),
  public.daynu_edit_comment(uuid, integer, text),
  public.daynu_remove_comment(uuid),
  public.daynu_set_post_comments_enabled(uuid, boolean),
  public.daynu_list_comments(uuid, timestamptz, uuid),
  public.daynu_report_comment(uuid, text)
  to authenticated;
