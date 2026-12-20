-- Fix daynu_activity_inbox regression from 20261129140000_activity_post_title.sql:
-- social_private.posts stores the achievement text in `body` (not `title`) and uses
-- state = 'published' (not 'active'). Return a concise preview (max 120 chars) under
-- the `post_title` key while preserving signature, pagination, and activity_visible checks.

create or replace function public.daynu_activity_inbox(
  p_before_at timestamptz default null, p_before_id uuid default null, p_summary boolean default false
) returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare unseen integer;
declare items jsonb := '[]'::jsonb;
declare more boolean := false;
begin
  select count(*) into unseen from (
    select from social_private.activity a
    where a.recipient_id = viewer and a.read_at is null and a.created_at >= now() - interval '30 days'
      and social_private.activity_visible(viewer, a)
    limit 100
  ) unread;

  if not p_summary then
    with page as (
      select a.id, a.kind, a.created_at, a.actor_id, a.read_at is null as unread, p.display_name,
        case when p.visibility = 'public' or social_private.friends(viewer, a.actor_id) then p.avatar end as avatar,
        case when post.id is not null then left(post.body, 120) end as post_title
      from social_private.activity a
      join social_private.profiles p on p.user_id = a.actor_id
      left join social_private.posts post on post.id = a.post_id and post.state = 'published'
      where a.recipient_id = viewer and a.created_at >= now() - interval '30 days'
        and (p_before_at is null or (a.created_at, a.id) < (p_before_at, p_before_id))
        and social_private.activity_visible(viewer, a)
      order by a.created_at desc, a.id desc limit 21
    )
    select count(*) > 20, coalesce((
      select jsonb_agg(to_jsonb(rows) order by rows.created_at desc, rows.id desc)
      from (select * from page order by created_at desc, id desc limit 20) rows
    ), '[]'::jsonb)
    into more, items from page;
  end if;
  return jsonb_build_object('unread', unseen, 'items', items, 'more', more);
end;
$$;
