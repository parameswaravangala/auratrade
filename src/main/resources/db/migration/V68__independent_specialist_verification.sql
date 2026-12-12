-- Reference evidence is provisioned by source qualification, outside feed and model inputs.
create table specialist_verification_reference (
    event_id bigint primary key references market_intelligence_event(id),
    source_hash char(64) not null check (source_hash ~ '^[a-f0-9]{64}$'),
    independent_url text not null check (independent_url ~ '^https://'),
    expected_summary text not null check (length(expected_summary) between 1 and 600),
    qualification_version text not null check (qualification_version <> ''),
    qualified_at timestamptz not null
);

create table specialist_independent_verification (
    event_id bigint not null references market_intelligence_event(id),
    draft_version uuid not null,
    verdict text not null check (verdict in ('VERIFIED', 'REVIEW_REQUIRED', 'QUARANTINED')),
    reason text not null,
    verified_at timestamptz not null,
    independent_url text,
    qualification_version text,
    primary key (event_id, draft_version),
    check ((independent_url is null) = (qualification_version is null)),
    check (verdict <> 'VERIFIED' or independent_url is not null)
);


create table specialist_validated_release (
    event_id bigint primary key references market_intelligence_event(id),
    draft_version uuid not null,
    released_at timestamptz not null,
    release_mode text not null check (release_mode in ('STRICT', 'PROVISIONAL')),
    released_by text not null,
    summary text not null check (length(summary) between 1 and 600),
    independent_url text not null,
    qualification_version text not null,
    foreign key (event_id, draft_version)
      references specialist_independent_verification(event_id, draft_version)
);
