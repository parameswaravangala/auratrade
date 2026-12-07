alter table paper_order
  add column session_limit boolean not null default false,
  add column filled_at timestamptz,
  add column fill_observed_at timestamptz,
  add column fill_basis text;

create index paper_order_approved_fill_date
  on paper_order (fill_date, account_id, id) where status = 'APPROVED';
