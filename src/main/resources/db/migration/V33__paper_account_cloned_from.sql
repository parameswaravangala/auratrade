-- ADR 0079 slice 6: "clone with changes" opens a new account from another's settings, for a
-- side-by-side comparison. The link is kept so results can be read against the source.
ALTER TABLE paper_account ADD COLUMN cloned_from BIGINT REFERENCES paper_account (id);
