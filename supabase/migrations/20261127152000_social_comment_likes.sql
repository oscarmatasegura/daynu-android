-- Add comment likes and allow Activity to open the relevant visible thread.
create table social_private.comment_likes (
  comment_id uuid not null references social_private.comments on delete cascade,
  user_id uuid not null references social_private.profiles on delete cascade,
  primary key (comment_id, user_id)
);

alter table social_private.comment_likes enable row level security;
create index comment_likes_user on social_private.comment_likes (user_id);
revoke all on social_private.comment_likes from public, anon, authenticated;

create function social_private.comment_likes_summary(
  viewer uuid, comment_id uuid, post social_private.posts
) returns jsonb language sql stable set search_path = '' as $$
  select jsonb_build_object('count', count(*), 'mine', coalesce(bool_or(l.user_id = viewer), false))
  from social_private.comment_likes l
  join social_private.comments c on c.id = l.comment_id
  where l.comment_id = $2 and c.state = 'active'
    and social_private.can_read_post(l.user_id, post)
    and social_private.can_read_comment(l.user_id, c, post)
    and not social_private.blocked(viewer, l.user_id)
$$;

create function public.daynu_set_comment_like(p_comment uuid, p_enabled boolean) returns boolean
language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare comment social_private.comments;
declare parent social_private.comments;
declare post social_private.posts;
begin
  select * into comment from social_private.comments where id = p_comment;
  if not found or comment.state <> 'active' or comment.author_id = viewer or p_enabled is null then
    return false;
  end if;
  select * into post from social_private.posts where id = comment.post_id;
  if not found or not social_private.can_read_comment(viewer, comment, post) then
    return false;
  end if;
  if comment.parent_id is not null then
    select * into parent from social_private.comments where id = comment.parent_id;
    if not found or not social_private.can_read_comment(viewer, parent, post) then
      return false;
    end if;
  end if;
  if p_enabled then
    insert into social_private.comment_likes (comment_id, user_id) values (p_comment, viewer)
      on conflict do nothing;
  else
    delete from social_private.comment_likes where comment_id = p_comment and user_id = viewer;
  end if;
  return true;
end;
$$;

create function social_private.list_comments_page(
  p_post uuid, p_after_at timestamptz, p_after_id uuid, p_root uuid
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
          'edited_at', rep.edited_at,
          'likes', social_private.comment_likes_summary(viewer, rep.id, item)
        ) order by rep.created_at asc, rep.id asc), '[]'::jsonb)
        from social_private.comments rep
        join social_private.profiles rp on rp.user_id = rep.author_id
        where rep.parent_id = r.id and rep.state = 'active'
          and social_private.can_read_comment(viewer, rep, item)
      ) as replies
    from social_private.comments r
    where r.post_id = p_post and r.parent_id is null
      and social_private.can_read_comment(viewer, r, item)
      and (p_root is null or r.id = p_root)
      and (p_after_at is null or (r.created_at, r.id) > (p_after_at, p_after_id))
  ),
  filtered as (
    select vr.id, vr.author_id,
      case when vr.state = 'active' then ap.alias end as alias,
      case when vr.state = 'active' then ap.display_name end as display_name,
      case when vr.state = 'active' and (ap.visibility = 'public' or vr.author_id = viewer or social_private.friends(viewer, vr.author_id)) then ap.avatar end as avatar,
      vr.body, vr.state, vr.revision, vr.created_at, vr.edited_at, vr.replies,
      social_private.comment_likes_summary(viewer, vr.id, item) as likes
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

create or replace function public.daynu_list_comments(
  p_post uuid, p_after_at timestamptz default null, p_after_id uuid default null
) returns jsonb language sql stable security definer set search_path = '' as $$
  select social_private.list_comments_page(p_post, p_after_at, p_after_id, null)
$$;

create function public.daynu_comment_thread(p_post uuid, p_root uuid) returns jsonb
language sql stable security definer set search_path = '' as $$
  select social_private.list_comments_page(p_post, null, null, p_root)
  where p_root is not null
$$;

create or replace function public.daynu_activity_post(p_event uuid) returns jsonb
language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare result jsonb;
begin
  select jsonb_build_object('id', p.id, 'author_id', p.author_id, 'display_name', author.display_name,
    'alias', author.alias, 'avatar', author.avatar, 'body', p.body, 'goal_kind', p.goal_kind,
    'audience', p.audience, 'published_at', p.published_at, 'has_photo', p.wants_photo,
    'comments_enabled', p.comments_enabled,
    'comment_id', c.id, 'comment_root_id', coalesce(c.parent_id, c.id))
  into result
  from social_private.activity a join social_private.posts p on p.id = a.post_id
  left join social_private.comments c on c.id = a.comment_id
  join social_private.profiles author on author.user_id = p.author_id
  where a.id = p_event and a.recipient_id = viewer and a.kind in ('cheer', 'comment', 'comment_reply')
    and social_private.activity_visible(viewer, a);
  return result;
end;
$$;

revoke execute on function social_private.comment_likes_summary(uuid, uuid, social_private.posts),
  social_private.list_comments_page(uuid, timestamptz, uuid, uuid) from public, anon, authenticated;
revoke execute on function public.daynu_set_comment_like(uuid, boolean),
  public.daynu_comment_thread(uuid, uuid) from public, anon, authenticated;
grant execute on function public.daynu_set_comment_like(uuid, boolean),
  public.daynu_comment_thread(uuid, uuid) to authenticated;
