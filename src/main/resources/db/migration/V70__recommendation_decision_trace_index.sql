create index audit_event_recommendation_decision_trace_idx
    on audit_event using gin (details jsonb_path_ops)
    where action = 'RECOMMENDATION_DECISION_PREVIEW';
