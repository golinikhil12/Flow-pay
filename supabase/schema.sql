-- FlowPay schema. Run this once in Supabase Dashboard > SQL Editor.
-- New accounts start with an empty profile and no transaction history.

create table if not exists public.profiles (
  id uuid primary key references auth.users (id) on delete cascade,
  full_name text not null default '',
  upi_id text,
  bank_name text,
  created_at timestamptz not null default now()
);

alter table public.profiles add column if not exists bank_name text;

create table if not exists public.transactions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  amount numeric(12, 2) not null check (amount > 0),
  recipient_name text not null,
  recipient_upi text not null,
  status text not null default 'initiated' check (status in ('initiated', 'settled', 'failed')),
  created_at timestamptz not null default now()
);

create index if not exists transactions_user_created_idx
  on public.transactions (user_id, created_at desc);

create or replace function public.create_flowpay_profile()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  insert into public.profiles (id, full_name, bank_name)
  values (new.id, coalesce(new.raw_user_meta_data ->> 'full_name', ''), nullif(new.raw_user_meta_data ->> 'bank_name', ''))
  on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists on_flowpay_user_created on auth.users;
create trigger on_flowpay_user_created
  after insert on auth.users
  for each row execute procedure public.create_flowpay_profile();

alter table public.profiles enable row level security;
alter table public.transactions enable row level security;

grant select, insert, update on public.profiles to authenticated;
grant select, insert on public.transactions to authenticated;
revoke all on public.profiles, public.transactions from anon;

drop policy if exists "users read own profile" on public.profiles;
create policy "users read own profile"
  on public.profiles for select to authenticated
  using (id = (select auth.uid()));

drop policy if exists "users create own profile" on public.profiles;
create policy "users create own profile"
  on public.profiles for insert to authenticated
  with check (id = (select auth.uid()));

drop policy if exists "users update own profile" on public.profiles;
create policy "users update own profile"
  on public.profiles for update to authenticated
  using (id = (select auth.uid()))
  with check (id = (select auth.uid()));

drop policy if exists "users read own transactions" on public.transactions;
create policy "users read own transactions"
  on public.transactions for select to authenticated
  using (user_id = (select auth.uid()));

drop policy if exists "users create own payment requests" on public.transactions;
create policy "users create own payment requests"
  on public.transactions for insert to authenticated
  with check (user_id = (select auth.uid()) and status = 'initiated');

-- Offline demo requests are untrusted instructions until both accounts are
-- authenticated online and the recipient accepts. They never move real funds.
create table if not exists public.demo_wallets (
  user_id uuid primary key references auth.users(id) on delete cascade,
  balance numeric(12,2) not null default 0 check (balance >= 0),
  updated_at timestamptz not null default now()
);

create table if not exists public.offline_payment_requests (
  id uuid primary key,
  sender_id uuid not null references auth.users(id) on delete cascade,
  recipient_id uuid not null references auth.users(id) on delete cascade,
  sender_name text not null,
  sender_upi text not null,
  recipient_upi text not null,
  recipient_name text not null,
  amount numeric(12,2) not null check (amount > 0 and amount <= 100000),
  note text not null default '',
  created_offline_at timestamptz,
  status text not null default 'awaiting_receiver'
    check (status in ('awaiting_receiver','simulated_success','rejected','conflict')),
  created_at timestamptz not null default now(),
  decided_at timestamptz,
  check (sender_id <> recipient_id)
);
alter table public.offline_payment_requests
  add column if not exists sender_name text not null default '';

create index if not exists offline_requests_sender_idx
  on public.offline_payment_requests (sender_id, created_at desc);
create index if not exists offline_requests_recipient_idx
  on public.offline_payment_requests (recipient_id, created_at desc);

create table if not exists public.demo_ledger (
  id uuid primary key default gen_random_uuid(),
  request_id uuid not null references public.offline_payment_requests(id) on delete restrict,
  user_id uuid not null references auth.users(id) on delete restrict,
  direction text not null check (direction in ('debit','credit')),
  amount numeric(12,2) not null check (amount > 0),
  created_at timestamptz not null default now(),
  unique (request_id, user_id)
);

create index if not exists demo_ledger_user_created_idx
  on public.demo_ledger (user_id, created_at desc);

alter table public.demo_wallets enable row level security;
alter table public.offline_payment_requests enable row level security;
alter table public.demo_ledger enable row level security;
revoke all on public.demo_wallets, public.offline_payment_requests, public.demo_ledger from anon, authenticated;
grant select on public.demo_wallets, public.offline_payment_requests, public.demo_ledger to authenticated;

drop policy if exists "users read own demo wallet" on public.demo_wallets;
create policy "users read own demo wallet" on public.demo_wallets
  for select to authenticated using (user_id = (select auth.uid()));
drop policy if exists "participants read offline requests" on public.offline_payment_requests;
create policy "participants read offline requests" on public.offline_payment_requests
  for select to authenticated using (sender_id = (select auth.uid()) or recipient_id = (select auth.uid()));
drop policy if exists "users read own demo ledger" on public.demo_ledger;
create policy "users read own demo ledger" on public.demo_ledger
  for select to authenticated using (user_id = (select auth.uid()));

create or replace function public.create_flowpay_profile()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  insert into public.profiles (id, full_name, bank_name)
  values (new.id, coalesce(new.raw_user_meta_data ->> 'full_name', ''), nullif(new.raw_user_meta_data ->> 'bank_name', ''))
  on conflict (id) do nothing;
  insert into public.demo_wallets (user_id, balance) values (new.id, 0)
  on conflict (user_id) do nothing;
  return new;
end;
$$;

-- Safe to apply to accounts that existed before this migration. Balances start
-- at zero; seed demo funds only for explicitly selected test accounts.
insert into public.demo_wallets (user_id, balance)
select id, 0 from auth.users on conflict (user_id) do nothing;

create or replace function public.submit_offline_demo_request(
  p_request_id uuid,
  p_recipient_upi text,
  p_recipient_name text,
  p_amount numeric,
  p_note text default '',
  p_created_offline_at timestamptz default null
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_sender uuid := auth.uid();
  v_sender_upi text;
  v_sender_name text;
  v_recipient uuid;
  v_recipient_matches integer;
  v_existing public.offline_payment_requests%rowtype;
begin
  if v_sender is null then raise exception 'Authentication required'; end if;
  if p_request_id is null or p_amount is null or p_amount <= 0 or p_amount > 100000 then
    raise exception 'Invalid request';
  end if;
  if length(coalesce(p_recipient_name, '')) not between 1 and 80
     or length(coalesce(p_note, '')) > 120
     or p_recipient_upi !~ '^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$' then
    raise exception 'Invalid recipient details';
  end if;
  select upi_id, full_name into v_sender_upi, v_sender_name from public.profiles where id = v_sender;
  select count(*) into v_recipient_matches
    from public.profiles where lower(upi_id) = lower(p_recipient_upi);
  select id into v_recipient from public.profiles where lower(upi_id) = lower(p_recipient_upi) limit 1;
  if v_sender_upi is null or v_recipient_matches <> 1 or v_recipient is null or v_recipient = v_sender then
    raise exception 'Sender or recipient UPI identity is unavailable';
  end if;
  select * into v_existing from public.offline_payment_requests where id = p_request_id;
  if found then
    if v_existing.sender_id <> v_sender or v_existing.recipient_id <> v_recipient
       or v_existing.amount <> p_amount or lower(v_existing.recipient_upi) <> lower(p_recipient_upi) then
      raise exception 'Request reference conflict';
    end if;
    return jsonb_build_object('id', v_existing.id, 'status', v_existing.status);
  end if;
  insert into public.offline_payment_requests
    (id, sender_id, recipient_id, sender_name, sender_upi, recipient_upi, recipient_name, amount, note, created_offline_at)
  values
    (p_request_id, v_sender, v_recipient, coalesce(nullif(v_sender_name, ''), v_sender_upi), v_sender_upi, p_recipient_upi, p_recipient_name,
     p_amount, coalesce(p_note, ''), p_created_offline_at);
  return jsonb_build_object('id', p_request_id, 'status', 'awaiting_receiver');
end;
$$;

create or replace function public.respond_offline_demo_request(p_request_id uuid, p_accept boolean)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_request public.offline_payment_requests%rowtype;
  v_balance numeric(12,2);
  v_wallet_count integer := 0;
  v_user uuid := auth.uid();
  v_wallet record;
begin
  if v_user is null then raise exception 'Authentication required'; end if;
  select * into v_request from public.offline_payment_requests where id = p_request_id for update;
  if not found or v_request.recipient_id <> v_user then raise exception 'Request not found for this account'; end if;
  if v_request.status <> 'awaiting_receiver' then
    return jsonb_build_object('id', p_request_id, 'status', v_request.status);
  end if;
  if not p_accept then
    update public.offline_payment_requests set status = 'rejected', decided_at = now() where id = p_request_id;
    return jsonb_build_object('id', p_request_id, 'status', 'rejected');
  end if;
  -- Lock both accounts in stable order; insufficient funds or a missing demo
  -- wallet never creates credit and leaves the request for explicit review.
  for v_wallet in
    select user_id, balance from public.demo_wallets
    where user_id in (v_request.sender_id, v_request.recipient_id)
    order by user_id for update
  loop
    v_wallet_count := v_wallet_count + 1;
    if v_wallet.user_id = v_request.sender_id then v_balance := v_wallet.balance; end if;
  end loop;
  if v_wallet_count <> 2 or v_balance is null or v_balance < v_request.amount then
    update public.offline_payment_requests set status = 'conflict', decided_at = now() where id = p_request_id;
    return jsonb_build_object('id', p_request_id, 'status', 'conflict');
  end if;
  update public.demo_wallets set balance = balance - v_request.amount, updated_at = now()
    where user_id = v_request.sender_id;
  update public.demo_wallets set balance = balance + v_request.amount, updated_at = now()
    where user_id = v_request.recipient_id;
  insert into public.demo_ledger (request_id, user_id, direction, amount)
    values (p_request_id, v_request.sender_id, 'debit', v_request.amount),
           (p_request_id, v_request.recipient_id, 'credit', v_request.amount);
  update public.offline_payment_requests set status = 'simulated_success', decided_at = now()
    where id = p_request_id;
  return jsonb_build_object('id', p_request_id, 'status', 'simulated_success');
end;
$$;

revoke all on function public.submit_offline_demo_request(uuid,text,text,numeric,text,timestamptz) from public, anon;
revoke all on function public.respond_offline_demo_request(uuid,boolean) from public, anon;
grant execute on function public.submit_offline_demo_request(uuid,text,text,numeric,text,timestamptz) to authenticated;
grant execute on function public.respond_offline_demo_request(uuid,boolean) to authenticated;

-- ============================================================================
-- FlowPay v2 Upgrade: 6-State Payment Status, Device Trust, Limits,
-- Recipient Identity Lock, Group Payments, Merchant Profiles, and Audit Logs.
-- ============================================================================

alter table public.transactions
  drop constraint if exists transactions_status_check;

alter table public.transactions
  add constraint transactions_status_check check (
    status in (
      'initiated', 'settled', 'failed',
      'payment_request', 'offline_recorded', 'pending_reconciliation',
      'pending_settlement', 'provider_confirmed'
    )
  );

alter table public.transactions
  add column if not exists mode text not null default 'ONLINE_UPI',
  add column if not exists idempotency_key text,
  add column if not exists nonce text,
  add column if not exists device_id text,
  add column if not exists provider_ref text,
  add column if not exists receipt_hash text,
  add column if not exists note text not null default '',
  add column if not exists is_merchant_tx boolean not null default false,
  add column if not exists updated_at timestamptz not null default now();

create unique index if not exists transactions_user_idempotency_idx
  on public.transactions (user_id, idempotency_key)
  where idempotency_key is not null;

create table if not exists public.trusted_devices (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  device_fingerprint text not null,
  device_name text not null default 'FlowPay Device',
  public_key_pem text,
  trust_status text not null default 'trusted' check (trust_status in ('trusted', 'pending', 'revoked')),
  integrity_status text not null default 'verified' check (integrity_status in ('verified', 'flagged')),
  last_seen_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  unique (user_id, device_fingerprint)
);

create table if not exists public.saved_recipients (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  recipient_name text not null,
  recipient_upi text not null,
  is_verified boolean not null default false,
  is_emergency_trusted boolean not null default false,
  identity_lock_hash text,
  created_at timestamptz not null default now(),
  unique (user_id, recipient_upi)
);

create table if not exists public.offline_limits (
  user_id uuid primary key references auth.users(id) on delete cascade,
  per_txn_limit numeric(12,2) not null default 500.00 check (per_txn_limit >= 0),
  daily_limit numeric(12,2) not null default 2000.00 check (daily_limit >= 0),
  cumulative_offline_limit numeric(12,2) not null default 5000.00 check (cumulative_offline_limit >= 0),
  provider_provisioned boolean not null default false,
  provider_name text not null default 'NONE',
  updated_at timestamptz not null default now()
);

create table if not exists public.group_payment_requests (
  id uuid primary key default gen_random_uuid(),
  creator_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  title text not null,
  total_amount numeric(12,2) not null check (total_amount > 0),
  status text not null default 'payment_request'
    check (status in ('payment_request', 'offline_recorded', 'pending_reconciliation', 'pending_settlement', 'provider_confirmed', 'failed')),
  members jsonb not null default '[]'::jsonb,
  created_at timestamptz not null default now()
);

create table if not exists public.merchant_profiles (
  user_id uuid primary key references auth.users(id) on delete cascade,
  business_name text not null default '',
  merchant_upi text not null default '',
  category text not null default 'Retail',
  is_active boolean not null default false,
  created_at timestamptz not null default now()
);

create table if not exists public.security_audit_logs (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  device_id text,
  event_type text not null,
  severity text not null default 'info' check (severity in ('info', 'warning', 'critical')),
  details jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now()
);

alter table public.trusted_devices enable row level security;
alter table public.saved_recipients enable row level security;
alter table public.offline_limits enable row level security;
alter table public.group_payment_requests enable row level security;
alter table public.merchant_profiles enable row level security;
alter table public.security_audit_logs enable row level security;

grant select, insert, update, delete on public.trusted_devices, public.saved_recipients, public.group_payment_requests to authenticated;
grant select, insert, update on public.offline_limits, public.merchant_profiles to authenticated;
grant select, insert on public.security_audit_logs to authenticated;

drop policy if exists "users manage own devices" on public.trusted_devices;
create policy "users manage own devices" on public.trusted_devices
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

drop policy if exists "users manage own recipients" on public.saved_recipients;
create policy "users manage own recipients" on public.saved_recipients
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

drop policy if exists "users manage own offline limits" on public.offline_limits;
create policy "users manage own offline limits" on public.offline_limits
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

drop policy if exists "users manage own group requests" on public.group_payment_requests;
create policy "users manage own group requests" on public.group_payment_requests
  for all to authenticated using (creator_id = (select auth.uid())) with check (creator_id = (select auth.uid()));

drop policy if exists "users manage own merchant profile" on public.merchant_profiles;
create policy "users manage own merchant profile" on public.merchant_profiles
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

drop policy if exists "users read and insert own audit logs" on public.security_audit_logs;
create policy "users read and insert own audit logs" on public.security_audit_logs
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

-- Save upi_id from signup metadata into profiles automatically
create or replace function public.create_flowpay_profile()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
  insert into public.profiles (id, full_name, upi_id, bank_name)
  values (
    new.id,
    coalesce(new.raw_user_meta_data ->> 'full_name', ''),
    nullif(new.raw_user_meta_data ->> 'upi_id', ''),
    nullif(new.raw_user_meta_data ->> 'bank_name', '')
  )
  on conflict (id) do nothing;
  insert into public.demo_wallets (user_id, balance) values (new.id, 5000.00)
  on conflict (user_id) do nothing;
  return new;
end;
$$;

-- Allow an authenticated user to load simulated demo funds (capped at 10,000) for testing/presentation.
create or replace function public.seed_demo_wallet_balance()
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_user uuid := auth.uid();
  v_balance numeric(12,2);
begin
  if v_user is null then raise exception 'Authentication required'; end if;
  insert into public.demo_wallets (user_id, balance) values (v_user, 5000.00)
  on conflict (user_id) do update
    set balance = least(10000.00, greatest(public.demo_wallets.balance, 5000.00)),
        updated_at = now()
  returning balance into v_balance;
  return jsonb_build_object('balance', v_balance);
end;
$$;

revoke all on function public.seed_demo_wallet_balance() from public, anon;
grant execute on function public.seed_demo_wallet_balance() to authenticated;

-- Process a simulated demo bill/recharge payment against demo_wallets and record in transactions.
create or replace function public.process_demo_bill_payment(
  p_biller text,
  p_consumer_id text,
  p_amount numeric
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_user uuid := auth.uid();
  v_balance numeric(12,2);
  v_txn_id uuid := gen_random_uuid();
begin
  if v_user is null then raise exception 'Authentication required'; end if;
  if p_amount is null or p_amount <= 0 or p_amount > 50000 then
    raise exception 'Invalid bill amount';
  end if;
  select balance into v_balance from public.demo_wallets where user_id = v_user for update;
  if not found then
    insert into public.demo_wallets (user_id, balance) values (v_user, 5000.00)
    returning balance into v_balance;
  end if;
  if v_balance < p_amount then
    raise exception 'Insufficient Demo Balance';
  end if;
  update public.demo_wallets
    set balance = balance - p_amount, updated_at = now()
    where user_id = v_user
    returning balance into v_balance;
  insert into public.transactions (id, user_id, amount, recipient_name, recipient_upi, status, mode, note)
  values (
    v_txn_id,
    v_user,
    p_amount,
    coalesce(nullif(trim(p_biller), ''), 'Bill Payment'),
    coalesce(nullif(trim(p_consumer_id), ''), 'biller@demo'),
    'offline_recorded',
    'DEMO_BILL',
    'Simulated Demo Bill Payment'
  );
  return jsonb_build_object('id', v_txn_id, 'balance', v_balance, 'status', 'offline_recorded');
end;
$$;

revoke all on function public.process_demo_bill_payment(text,text,numeric) from public, anon;
grant execute on function public.process_demo_bill_payment(text,text,numeric) to authenticated;

-- Ephemeral AirDrop-style Tap-to-Pay receiver beacons (valid for 2 minutes)
create table if not exists public.tap_beacons (
  user_id uuid primary key references auth.users(id) on delete cascade,
  display_name text not null,
  upi_id text not null,
  expires_at timestamptz not null default (now() + interval '2 minutes'),
  updated_at timestamptz not null default now()
);

alter table public.tap_beacons enable row level security;
grant select, insert, update, delete on public.tap_beacons to authenticated;

drop policy if exists "authenticated read active tap beacons" on public.tap_beacons;
create policy "authenticated read active tap beacons" on public.tap_beacons
  for select to authenticated using (expires_at > now());

drop policy if exists "users manage own tap beacon" on public.tap_beacons;
create policy "users manage own tap beacon" on public.tap_beacons
  for all to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

-- Instant Tap-to-Pay transfer: credits receiver immediately even when receiver's app is closed.
create or replace function public.instant_tap_demo_transfer(
  p_request_id uuid,
  p_recipient_upi text,
  p_recipient_name text,
  p_amount numeric,
  p_note text default 'Tap to Pay'
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_sender uuid := auth.uid();
  v_recipient uuid;
  v_sender_upi text;
  v_sender_name text;
  v_sender_bal numeric(12,2);
  v_wallet record;
  v_count integer := 0;
begin
  if v_sender is null then raise exception 'Authentication required'; end if;
  if p_amount is null or p_amount <= 0 or p_amount > 100000 then
    raise exception 'Invalid amount';
  end if;
  select upi_id, full_name into v_sender_upi, v_sender_name from public.profiles where id = v_sender;
  select u.id into v_recipient
  from auth.users u
  left join public.profiles p on p.id = u.id
  where lower(coalesce(nullif(trim(p.upi_id), ''), split_part(u.email, '@', 1) || '@flowpay')) = lower(p_recipient_upi)
  limit 1;
  if v_recipient is null or v_recipient = v_sender then
    raise exception 'Recipient UPI not found';
  end if;

  insert into public.demo_wallets (user_id, balance) values (v_sender, 5000.00) on conflict (user_id) do nothing;
  insert into public.demo_wallets (user_id, balance) values (v_recipient, 5000.00) on conflict (user_id) do nothing;

  for v_wallet in
    select user_id, balance from public.demo_wallets
    where user_id in (v_sender, v_recipient)
    order by user_id for update
  loop
    v_count := v_count + 1;
    if v_wallet.user_id = v_sender then v_sender_bal := v_wallet.balance; end if;
  end loop;

  if v_count <> 2 or v_sender_bal is null or v_sender_bal < p_amount then
    raise exception 'Insufficient Demo Balance';
  end if;

  update public.demo_wallets set balance = balance - p_amount, updated_at = now() where user_id = v_sender returning balance into v_sender_bal;
  update public.demo_wallets set balance = balance + p_amount, updated_at = now() where user_id = v_recipient;

  insert into public.transactions (id, user_id, amount, recipient_name, recipient_upi, status, mode, note)
  values (p_request_id, v_sender, p_amount, p_recipient_name, p_recipient_upi, 'provider_confirmed', 'TAP_SENT', coalesce(p_note, 'Sent via Tap to Pay'))
  on conflict (id) do nothing;

  insert into public.transactions (id, user_id, amount, recipient_name, recipient_upi, status, mode, note)
  values (
    gen_random_uuid(),
    v_recipient,
    p_amount,
    coalesce(nullif(trim(v_sender_name), ''), v_sender_upi, 'FlowPay Sender'),
    coalesce(nullif(trim(v_sender_upi), ''), 'sender@flowpay'),
    'provider_confirmed',
    'TAP_RECEIVED',
    'Received via Tap to Pay'
  );

  return jsonb_build_object('id', p_request_id, 'balance', v_sender_bal, 'status', 'provider_confirmed');
end;
$$;

revoke all on function public.instant_tap_demo_transfer(uuid,text,text,numeric,text) from public, anon;
grant execute on function public.instant_tap_demo_transfer(uuid,text,text,numeric,text) to authenticated;

-- List registered FlowPay receivers so senders can tap a receiver name without the receiver opening the app.
create or replace function public.list_flowpay_receivers()
returns table (full_name text, upi_id text)
language sql
security definer
set search_path = ''
as $$
  select
    coalesce(nullif(trim(p.full_name), ''), split_part(u.email, '@', 1)) as full_name,
    coalesce(nullif(trim(p.upi_id), ''), lower(regexp_replace(split_part(u.email, '@', 1), '[^a-zA-Z0-9._-]', '', 'g')) || '@flowpay') as upi_id
  from auth.users u
  left join public.profiles p on p.id = u.id
  where u.id <> auth.uid()
  order by u.created_at desc
  limit 25;
$$;

revoke all on function public.list_flowpay_receivers() from public, anon;
grant execute on function public.list_flowpay_receivers() to authenticated;

-- Store personal QR payload in profiles and allow verified recipient lookup on QR scan
alter table public.profiles add column if not exists qr_payload text;

create or replace function public.lookup_flowpay_user(p_upi text)
returns table (full_name text, upi_id text, bank_name text)
language sql
security definer
set search_path = ''
as $$
  select
    coalesce(nullif(trim(p.full_name), ''), split_part(u.email, '@', 1)) as full_name,
    coalesce(nullif(trim(p.upi_id), ''), lower(regexp_replace(split_part(u.email, '@', 1), '[^a-zA-Z0-9._-]', '', 'g')) || '@flowpay') as upi_id,
    coalesce(nullif(trim(p.bank_name), ''), 'FlowPay Linked Bank') as bank_name
  from auth.users u
  left join public.profiles p on p.id = u.id
  where lower(coalesce(nullif(trim(p.upi_id), ''), lower(regexp_replace(split_part(u.email, '@', 1), '[^a-zA-Z0-9._-]', '', 'g')) || '@flowpay')) = lower(trim(p_upi))
  limit 1;
$$;

revoke all on function public.lookup_flowpay_user(text) from public, anon;
grant execute on function public.lookup_flowpay_user(text) to authenticated;
