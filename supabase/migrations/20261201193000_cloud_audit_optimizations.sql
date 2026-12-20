-- DAYNU-CLOUD-AUDIT optimizations P1 & P2:
-- 1. Partial indexes on recent unread activity and active chat messages to eliminate seq_scans
--    during push dispatch.
-- 2. Lightweight SQL pre-check function social_private.has_pending_social_push() so pg_cron
--    invokes the Edge Function daynu-social-push only when an undelivered event actually exists.

create index if not exists activity_unread_recent
  on social_private.activity (created_at desc)
  where read_at is null;

create index if not exists chat_messages_active_recent
  on social_private.chat_messages (created_at desc)
  where state = 'active';

create or replace function social_private.has_pending_social_push() returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (
    select 1
    from social_private.activity a
    join social_private.push_installations i on i.owner_id = a.recipient_id
    where i.activity
      and a.read_at is null
      and a.created_at > now() - interval '5 minutes'
      and a.created_at >= i.refreshed_at
      and not exists (
        select 1 from social_private.push_deliveries d
        where d.owner_id = i.owner_id
          and d.installation_id = i.installation_id
          and d.category = 'activity'
          and d.event_id = a.id
      )
  ) or exists (
    select 1
    from social_private.chat_messages m
    join social_private.chat_conversations c on c.id = m.conversation_id and m.stage = c.stage
    join social_private.chat_members cm on cm.conversation_id = c.id and cm.user_id <> m.sender_id
    join social_private.push_installations i on i.owner_id = cm.user_id
    where i.messages
      and not cm.muted
      and m.state = 'active'
      and m.seq > cm.last_read_seq
      and m.created_at > now() - interval '5 minutes'
      and m.created_at >= i.refreshed_at
      and not exists (
        select 1 from social_private.push_deliveries d
        where d.owner_id = i.owner_id
          and d.installation_id = i.installation_id
          and d.category = 'messages'
          and d.event_id = m.id
      )
  );
$$;

revoke execute on function social_private.has_pending_social_push() from public, anon, authenticated;
grant execute on function social_private.has_pending_social_push() to service_role;
