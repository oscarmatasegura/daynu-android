-- Daynu Cloud Sync extension for soft recurring routines (P1 D+1 retention).
-- Idempotent migration: extends sync_private.records.entity_type CHECK constraint
-- to accept 'routine' and 'routine_skip' while preserving all existing records and RLS.

do $$
declare
    v_constraint text;
begin
    for v_constraint in
        select con.conname
        from pg_constraint con
        join pg_class rel on rel.oid = con.conrelid
        join pg_namespace nsp on nsp.oid = rel.relnamespace
        where nsp.nspname = 'sync_private'
          and rel.relname = 'records'
          and con.contype = 'c'
          and pg_get_constraintdef(con.oid) like '%entity_type%'
    loop
        execute format('alter table sync_private.records drop constraint %I', v_constraint);
    end loop;

    alter table sync_private.records
        add constraint records_entity_type_check check (
            entity_type in (
                'cut_rule',
                'preferences',
                'personal_profile',
                'reminder_settings',
                'day',
                'goal',
                'period_goal',
                'photo',
                'month_cover',
                'highlight',
                'routine',
                'routine_skip'
            )
        );
end
$$;
