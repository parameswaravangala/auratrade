CREATE TABLE intelligence_publication_mode (
  singleton BOOLEAN PRIMARY KEY DEFAULT TRUE CHECK (singleton),
  mode TEXT NOT NULL CHECK (mode IN ('STRICT', 'PROVISIONAL'))
);

INSERT INTO intelligence_publication_mode (mode) VALUES ('STRICT');
