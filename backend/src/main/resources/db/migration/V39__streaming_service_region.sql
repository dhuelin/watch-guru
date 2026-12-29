-- Which countries TMDB lists each streaming service in, and how high (#537).
--
-- The service table holds every provider the server has ever seen, from every
-- country a title was looked up in: over a hundred, most of them sold only in
-- another country. The pickers in the apps want the ones a person in their
-- own country can actually subscribe to, most popular first, and that is what
-- TMDB's per-country provider list with its display priority says.
--
-- Refreshed by the weekly reconcile for every country a user is in, and the
-- first time anybody asks for a country that has no rows yet. A row not seen
-- in the latest refresh of its country is deleted then, so a service that
-- leaves a country leaves its picker.
CREATE TABLE streaming_service_region
(
    streaming_service_id BIGINT      NOT NULL REFERENCES streaming_service (id) ON DELETE CASCADE,
    region               VARCHAR(2)  NOT NULL,
    -- Lower is more prominent. NULL when TMDB gave none, which sorts last.
    display_priority     INTEGER,
    refreshed_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (streaming_service_id, region)
);

CREATE INDEX idx_streaming_service_region_region
    ON streaming_service_region (region, display_priority);
