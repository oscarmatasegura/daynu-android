-- Membership controls entry to Social. Publication audience remains friends-only in both modes.
create or replace function social_private.eligible(viewer uuid) returns boolean
language sql stable set search_path = '' as $$
  select exists (select from auth.users where id = viewer and email_confirmed_at is not null)
    and exists (
      select from social_private.settings s
      where s.enabled and (not s.invited_only or exists (
        select from social_private.members m where m.user_id = viewer
      ))
    ) and not exists (
      select from social_private.profiles where user_id = viewer and deleting
    )
$$;

create or replace function social_private.can_read_post(viewer uuid, item social_private.posts) returns boolean
language sql stable set search_path = '' as $$
  select item.state = 'published' and social_private.eligible(viewer)
    and exists (select from social_private.profiles where user_id = viewer)
    and social_private.eligible(item.author_id)
    and not social_private.blocked(viewer, item.author_id)
    and (viewer = item.author_id or social_private.friends(viewer, item.author_id))
$$;

create or replace function public.daynu_prepare_post(
  p_id uuid, p_body text, p_goal_kind text, p_audience text, p_photo boolean
) returns text language plpgsql security definer set search_path = '' as $$
declare viewer uuid := social_private.actor();
declare old_item social_private.posts;
begin
  perform 1 from social_private.profiles where user_id = viewer and not deleting for update;
  if not found then return 'unavailable'; end if;
  select * into old_item from social_private.posts where id = p_id;
  if found then
    if old_item.author_id <> viewer then return 'unavailable'; end if;
    return old_item.state;
  end if;
  if p_audience is distinct from 'friends' then return 'audience_changed'; end if;
  if not social_private.consume(viewer, 'post', 5) then return 'rate_limited'; end if;
  insert into social_private.posts (id, author_id, body, goal_kind, audience, wants_photo)
    values (p_id, viewer, trim(p_body), p_goal_kind, 'friends', p_photo)
    on conflict (id) do nothing;
  if not found then return 'unavailable'; end if;
  return 'draft';
end;
$$;
