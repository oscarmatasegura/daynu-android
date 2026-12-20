begin;

create extension if not exists pgtap with schema extensions;
set local search_path = public, extensions;
select plan(12);

create table public.daynu_rls_reference (
  owner_id uuid primary key,
  value text not null
);
alter table public.daynu_rls_reference enable row level security;
grant select, insert, update, delete on public.daynu_rls_reference to anon, authenticated;
create policy own_record on public.daynu_rls_reference
  for all to authenticated
  using (owner_id = (select auth.uid()))
  with check (owner_id = (select auth.uid()));

insert into public.daynu_rls_reference values
  ('10000000-0000-4000-8000-000000000001', 'first'),
  ('10000000-0000-4000-8000-000000000002', 'second');

insert into storage.buckets (id, name, public)
values ('daynu-test-reference', 'daynu-test-reference', false);
insert into storage.objects (bucket_id, name)
values
  ('daynu-test-reference', '10000000-0000-4000-8000-000000000001/test.jpg'),
  ('daynu-test-reference', '10000000-0000-4000-8000-000000000002/test.jpg');

create policy daynu_test_private_objects on storage.objects
  for select to authenticated
  using (
    bucket_id = 'daynu-test-reference'
    and (storage.foldername(name))[1] = (select auth.uid())::text
  );

select is((select public from storage.buckets where id = 'daynu-test-reference'), false, 'reference bucket is private');

set local role anon;
select is((select count(*) from public.daynu_rls_reference), 0::bigint, 'anon cannot read reference records');
select is((select count(*) from storage.objects where bucket_id = 'daynu-test-reference'), 0::bigint, 'anon cannot list reference media');
reset role;

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000001","role":"authenticated"}';
select results_eq('select value from public.daynu_rls_reference', array['first'], 'A reads only their own record');
select lives_ok($$update public.daynu_rls_reference set value = 'changed'$$, 'A can update their record');
select results_eq('select value from public.daynu_rls_reference', array['changed'], 'own update succeeded');
select throws_ok(
  $$insert into public.daynu_rls_reference values ('10000000-0000-4000-8000-000000000003', 'forged')$$,
  '42501', null, 'A cannot insert as another owner'
);
select results_eq(
  $$with removed as (delete from public.daynu_rls_reference
    where owner_id = '10000000-0000-4000-8000-000000000002' returning 1)
    select count(*) from removed$$, array[0::bigint], 'A cannot delete B record'
);
select results_eq(
  $$select name from storage.objects where bucket_id = 'daynu-test-reference'$$,
  array['10000000-0000-4000-8000-000000000001/test.jpg'], 'A sees only their media metadata'
);

set local request.jwt.claims = '{"sub":"10000000-0000-4000-8000-000000000002","role":"authenticated"}';
select results_eq('select value from public.daynu_rls_reference', array['second'], 'B sees only their unchanged record');
select results_eq(
  $$select name from storage.objects where bucket_id = 'daynu-test-reference'$$,
  array['10000000-0000-4000-8000-000000000002/test.jpg'], 'B sees only their media metadata'
);
select throws_ok(
  $$update public.daynu_rls_reference
    set owner_id = '10000000-0000-4000-8000-000000000001'$$,
  '42501', null, 'B cannot transfer their record to another owner'
);

reset role;
select * from finish();
rollback;
