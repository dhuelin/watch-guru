-- A title is looked up by its exact name, in either language (#447). The
-- other half of that lookup, lower(primary_title), has had its index since V1.
SET LOCAL lock_timeout = '5s';

CREATE INDEX idx_title_original_title ON title (lower(original_title));
