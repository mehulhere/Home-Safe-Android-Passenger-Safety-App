create extension if not exists pgcrypto;

create table if not exists devices (
  id uuid primary key default gen_random_uuid(),
  installation_id uuid not null unique,
  token_hash text not null unique,
  display_name text,
  revoked_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table if not exists contacts (
  id uuid primary key default gen_random_uuid(),
  device_id uuid not null references devices(id) on delete cascade,
  display_name text not null,
  phone_number_e164 text not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (device_id, phone_number_e164)
);

create table if not exists trips (
  id uuid primary key default gen_random_uuid(),
  device_id uuid not null references devices(id) on delete cascade,
  client_trip_id uuid not null,
  passenger_name text not null,
  destination_label text not null,
  destination_latitude double precision not null,
  destination_longitude double precision not null,
  encoded_polyline text not null,
  country_code text not null check (country_code in ('IN', 'US')),
  emergency_number text not null check (emergency_number in ('112', '911')),
  constraint trips_country_emergency_match check (
    (country_code = 'IN' and emergency_number = '112') or
    (country_code = 'US' and emergency_number = '911')
  ),
  share_token text not null unique,
  latest_latitude double precision,
  latest_longitude double precision,
  latest_speed_metres_per_second double precision,
  ended_at timestamptz,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (device_id, client_trip_id)
);

create table if not exists trip_contacts (
  trip_id uuid not null references trips(id) on delete cascade,
  contact_id uuid not null references contacts(id) on delete cascade,
  receives_early_warning boolean not null default true,
  receives_emergency_alert boolean not null default true,
  primary key (trip_id, contact_id)
);

create table if not exists safety_events (
  id uuid primary key default gen_random_uuid(),
  trip_id uuid not null references trips(id) on delete cascade,
  client_event_id uuid not null,
  type text not null,
  occurred_at timestamptz not null,
  latitude double precision not null,
  longitude double precision not null,
  accuracy_metres double precision not null,
  speed_metres_per_second double precision,
  battery_percent double precision,
  metadata jsonb not null default '{}'::jsonb,
  created_at timestamptz not null default now(),
  unique (trip_id, client_event_id)
);

create index if not exists safety_events_trip_time_idx on safety_events (trip_id, occurred_at desc);

create table if not exists alert_jobs (
  id uuid primary key default gen_random_uuid(),
  trip_id uuid not null references trips(id) on delete cascade,
  stage text not null check (stage in ('early_warning', 'emergency')),
  idempotency_key text not null,
  message_body text not null,
  status text not null default 'pending' check (status in ('pending', 'processing', 'sent', 'failed')),
  attempts integer not null default 0,
  available_at timestamptz not null default now(),
  locked_at timestamptz,
  sent_at timestamptz,
  provider_result jsonb,
  last_error text,
  created_at timestamptz not null default now(),
  unique (trip_id, idempotency_key)
);

create index if not exists alert_jobs_pending_idx on alert_jobs (available_at, created_at) where status = 'pending';

create table if not exists evidence (
  id uuid primary key,
  trip_id uuid not null references trips(id) on delete cascade,
  client_evidence_id uuid not null,
  object_key text not null unique,
  content_type text not null,
  byte_size integer not null,
  person_confidence double precision not null,
  captured_at timestamptz not null,
  latitude double precision not null,
  longitude double precision not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (trip_id, client_evidence_id)
);

create index if not exists evidence_trip_time_idx on evidence (trip_id, captured_at desc);
