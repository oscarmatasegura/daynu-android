-- Enable friend-visible profile statistics by default for new social profiles
-- while preserving voluntary opt-outs of all existing users.
-- Access remains strictly restricted to self and accepted friends in public.daynu_get_profile.

alter table social_private.profiles
  alter column share_streak set default true,
  alter column share_active_days set default true,
  alter column share_completed_goals set default true;
