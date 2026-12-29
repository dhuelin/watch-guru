-- The language an install shows, for the text of its notifications (#422).
--
-- On the device rather than on the user: a push is written by a job, with no
-- request to say in which language, and somebody's phone and tablet need not
-- agree. Null is English, which is also what every device registered before
-- this has until its next launch.
SET LOCAL lock_timeout = '5s';

ALTER TABLE device_token
    ADD COLUMN language VARCHAR(8);
