-- Collect only recent, still-visible unread events and claim them once per installation.
create table social_private.push_deliveries (
  owner_id uuid not null,
  installation_id uuid not null,
  category text not null check (category in ('messages', 'activity')),
  event_id uuid not null,
  claimed_at timestamptz not null default now(),
  primary key (owner_id, installation_id, category, event_id),
  foreign key (owner_id, installation_id) references social_private.push_installations on delete cascade
);
alter table social_private.push_deliveries enable row level security;
revoke all on social_private.push_deliveries from public, anon, authenticated;
create index push_deliveries_claimed_at on social_private.push_deliveries (claimed_at);

create function public.daynu_claim_social_push()
returns table(recipient uuid, installation uuid, category text, token text)
language plpgsql security definer set search_path = '' as $$
begin
  delete from social_private.push_deliveries d where d.claimed_at < now() - interval '1 day';

  return query
  with candidates as (
    select i.owner_id, i.installation_id, 'activity'::text as kind, a.id as event_id, a.created_at
    from social_private.push_installations i
    join social_private.activity a on a.recipient_id = i.owner_id
    where i.activity and a.read_at is null and a.created_at > now() - interval '5 minutes'
      and a.created_at >= i.refreshed_at and social_private.eligible(i.owner_id)
      and social_private.activity_visible(i.owner_id, a)
    union all
    select i.owner_id, i.installation_id, 'messages'::text, m.id, m.created_at
    from social_private.push_installations i
    join social_private.chat_members cm on cm.user_id = i.owner_id
    join social_private.chat_conversations c on c.id = cm.conversation_id
    join social_private.chat_messages m on m.conversation_id = c.id and m.stage = c.stage
    where i.messages and not cm.muted and m.state = 'active' and m.sender_id <> i.owner_id
      and m.seq > cm.last_read_seq and m.created_at > now() - interval '5 minutes'
      and m.created_at >= i.refreshed_at
      and social_private.eligible(i.owner_id) and social_private.eligible(m.sender_id)
      and social_private.friends(i.owner_id, m.sender_id) and not social_private.blocked(i.owner_id, m.sender_id)
  ), claimed as (
    insert into social_private.push_deliveries (owner_id, installation_id, category, event_id)
    select c.owner_id, c.installation_id, c.kind, c.event_id
    from candidates c
    where not exists (
      select from social_private.push_deliveries d
      where d.owner_id = c.owner_id and d.installation_id = c.installation_id
        and d.category = c.kind and d.event_id = c.event_id
    )
    order by c.created_at, c.event_id
    limit 25
    on conflict do nothing
    returning push_deliveries.owner_id, push_deliveries.installation_id, push_deliveries.category
  )
  select distinct c.owner_id, c.installation_id, c.category, i.token
  from claimed c join social_private.push_installations i
    on (i.owner_id, i.installation_id) = (c.owner_id, c.installation_id);
end;
$$;

create function public.daynu_discard_push_token(p_token text) returns void
language sql security definer set search_path = '' as $$
  delete from social_private.push_installations where token = p_token
$$;

revoke execute on function public.daynu_claim_social_push(), public.daynu_discard_push_token(text)
  from public, anon, authenticated;
grant execute on function public.daynu_claim_social_push(), public.daynu_discard_push_token(text)
  to service_role;
