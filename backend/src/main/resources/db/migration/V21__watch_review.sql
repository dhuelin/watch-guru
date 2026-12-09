-- What the person thought of one viewing, from the sheet after "Mark
-- watched": a rating on ten points (shown as five half-stars), one mood,
-- and a short note. All optional; most viewings will have none.
ALTER TABLE watch_event
    ADD COLUMN rating SMALLINT CHECK (rating BETWEEN 1 AND 10),
    ADD COLUMN mood   VARCHAR(16),
    ADD COLUMN note   VARCHAR(500);
