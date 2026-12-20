-- A hold affects future automatic admissions only. Keep the version after expiry.
create table job_maintenance (
  job_name text primary key,
  revision bigint not null check (revision > 0),
  until_at timestamptz,
  changed_by text not null,
  reason text not null check (length(reason) between 3 and 240)
);
