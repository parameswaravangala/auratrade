alter table user_notification add column recommendation_delivered_at timestamptz;
alter table user_notification add constraint recommendation_delivery_requires_event
    check (recommendation_delivered_at is null or recommendation_event_id is not null);
create index user_notification_recommendation_delivered_idx
    on user_notification (recommendation_event_id, recommendation_delivered_at)
    where recommendation_delivered_at is not null;
comment on column user_notification.recommendation_delivered_at is
    'Time the recommendation revision entered the private inbox. Delivery time is unknown for older rows.';
