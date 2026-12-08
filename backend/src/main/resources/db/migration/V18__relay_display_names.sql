-- ---------------------------------------------------------------------------
-- V18: stop naming people after their Apple relay address.
--
-- Until now an account whose provider sent no name took the local part of
-- its email as a display name. For "Hide My Email" that is a random string
-- such as "pkjpjp5p8z", shown as the user's name on their own profile.
-- Sign in with Apple sends the real name only once, so when the app could not
-- store it then (the backend was down for the first TestFlight sign-ins) the
-- noise stuck. New accounts now get the neutral default instead; this moves
-- the existing ones onto it, but only where the name is still exactly the
-- relay's local part, so a name the user chose is never touched.
-- ---------------------------------------------------------------------------
UPDATE app_user
SET display_name = 'Watch Guru user'
WHERE email LIKE '%@privaterelay.appleid.com'
  AND display_name = split_part(email, '@', 1);
