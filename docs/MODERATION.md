# Moderation

How reports are handled, and what has to be true before Friends (#90) can be
offered in a store build. Both stores require it of any app where users see
each other's content: Apple's guideline 1.2 asks for a filter, a way to report
with a timely response, a way to block, and published terms; Google Play's
user-generated content policy asks for the same.

| Requirement | Where it is |
|---|---|
| Terms users agree to | [`COMMUNITY-GUIDELINES.md`](COMMUNITY-GUIDELINES.md), agreed to when a profile is made (`social_profile.guidelines_version`) |
| Filter for objectionable content | `ContentFilter` and `backend/src/main/resources/social/blocked-words.txt`, on every handle, name, recommendation note and quiz question and answer (and no links in notes or quizzes), and on what others see of a shared list; reserved handles in `watch-guru.social.reserved-handles` |
| Report | Profile menu → Report, a recommendation's menu → Report, or a quiz's menu → Report. A shared list's menu → Report writes a mail to support. Rows in `user_report` (`subject` PROFILE, RECOMMENDATION or QUIZ); one open report per person, per profile, per kind |
| Block | Profile menu → Block, also on a follower or requester who set only me. Rows in `user_block`; hides both people from each other and ends every follow. Block counts are part of the daily check below |
| Act on reports within 24 hours | A `WARN` log line per report (below), and this runbook. **Somebody has to actually do it** |
| Contact | support@moonwiselabs.com, in the guidelines |

## Being told about a report

Every new report writes one log line:

```
WARN ... SocialService : social report filed: @handle reported for ABUSE
WARN ... SocialService : social report filed: recommendation from @handle reported for SPAM
WARN ... QuizService : social report filed: quiz 42 by @handle reported for ABUSE
```

Set up an alert on that text in the log tooling the backend runs under (on
Fly, a log drain to any service that can alert on a match), so a report is
seen the same day rather than at the next manual check. The line carries the
handle and the reason only; the note stays in the database.

## The daily check

Look in the support mailbox for `Reported list:` first: shared lists are reported
by mail. There is no admin screen yet. Reports are read with SQL against the
production database (`fly postgres connect -a <db-app>`, see
[`DEPLOYMENT.md`](DEPLOYMENT.md)).

Open reports, oldest first, with what the profile says now, how often the
account has been reported, how many people have blocked it, and any sanction
already in place:

```sql
SELECT r.id, r.created_at, r.subject, r.reason, r.note, r.content,
       r.reported_id, r.reported_handle, r.reported_name,
       p.handle AS handle_now, p.name AS name_now,
       s.hidden_at, s.banned_at,
       (SELECT count(*) FROM user_report o WHERE o.reported_id = r.reported_id) AS reports_in_total,
       (SELECT count(*) FROM user_block b WHERE b.blocked_id = r.reported_id) AS blocked_by
FROM user_report r
LEFT JOIN social_profile p ON p.user_id = r.reported_id
LEFT JOIN social_sanction s ON s.user_id = r.reported_id
WHERE r.resolved_at IS NULL
ORDER BY r.created_at;
```

Accounts many people block are worth a look even without a report:

```sql
SELECT p.handle, p.name, count(*) AS blocked_by
FROM user_block b JOIN social_profile p ON p.user_id = b.blocked_id
WHERE b.created_at > now() - interval '7 days'
GROUP BY p.handle, p.name
HAVING count(*) >= 3
ORDER BY blocked_by DESC;
```

`reported_handle` and `reported_name` are what the profile said when it was
reported, so a rename afterwards does not hide what was reported. For a
recommendation, `content` is what it said: `title <id> (<name>): <note>`.
Reporting it took it out of the reporter's list, and the sender may since have
left Friends, so `content` is the copy to go by. Each reported recommendation
is its own report, even from the same reporter about the same sender.
For a quiz, `content` is `quiz <id> on <title>:` and then each question with
its answers, one per line; the quiz itself stays in `quiz` and `quiz_question`
until it is taken down or its author deletes it. A report
outlives the account it is about (`reported_id` becomes null), so deleting an
account does not wipe its history.

## Acting on a report

Sanctions live in `social_sanction`, keyed by account rather than profile, so
deleting the profile and making a new one does not lift them.

**It breaks the guidelines: hide.** Nobody else can find or see the profile
from then on, whatever its own setting. Its owner sees a notice in the app and
can no longer search, open other profiles, follow or report; they can still
edit or delete their own profile. Their follows and requests to others end.

```sql
INSERT INTO social_sanction (user_id, hidden_at, note, created_at)
SELECT reported_id, now(), 'report ' || id, now() FROM user_report WHERE id = :report_id
ON CONFLICT (user_id) DO UPDATE SET hidden_at = now(), note = EXCLUDED.note;
DELETE FROM follow WHERE follower_id = (SELECT reported_id FROM user_report WHERE id = :report_id);
```

**Serious, or repeated: ban.** The profile and every follow go, and the
account cannot make a new profile. The person keeps their library.

```sql
INSERT INTO social_sanction (user_id, hidden_at, banned_at, note, created_at)
VALUES (:user_id, now(), now(), 'banned: <why>', now())
ON CONFLICT (user_id) DO UPDATE SET hidden_at = now(), banned_at = now(), note = EXCLUDED.note;
DELETE FROM follow WHERE follower_id = :user_id OR followee_id = :user_id;
DELETE FROM recommendation WHERE sender_id = :user_id OR recipient_id = :user_id;
UPDATE quiz SET removed_at = now() WHERE author_id = :user_id AND removed_at IS NULL;
DELETE FROM social_profile WHERE user_id = :user_id;
```

**A quiz that breaks them: take it down.** It disappears for everybody,
its author included, and stays in the database as evidence. Hide or ban the
author as well when the quiz is bad enough on its own.

```sql
UPDATE quiz SET removed_at = now() WHERE id = :quiz_id;
```

**A shared list that breaks them: take the share back.** Lists are reported by
mail (••• → Report on the list). The mail has a line `Reported list:` with the
link, `https://watchguru.moonwiselabs.com/l/<token>`; its subject is the usual
"Problem with Watch Guru" in the sender's language. Keep a copy of the texts
first, because the owner can change them:

```sql
SELECT id, user_id, name, description FROM user_list WHERE share_token = '<token>';
SELECT title_id, note FROM user_list_item WHERE list_id = :list_id AND note IS NOT NULL;
UPDATE user_list SET share_token = NULL WHERE id = :list_id;
```

The list then opens for nobody but its owner, who could share it again under a
new link. Hiding or banning the owner closes all their shared lists. To hide
without a row in `user_report`:

```sql
INSERT INTO social_sanction (user_id, hidden_at, note, created_at)
VALUES (:user_id, now(), 'shared list <id>', now())
ON CONFLICT (user_id) DO UPDATE SET hidden_at = now(), note = EXCLUDED.note;
DELETE FROM follow WHERE follower_id = :user_id;
```

**Players' flags on quizzes (#151).** A player who took a quiz can flag it, or
one question, with a reason; `quiz_flag` keeps them. Three different players'
open flags hide a question (`quiz_question.hidden_at`), five hide the quiz
(`quiz.hidden_at`), and a quiz rated 1.5 stars or less by ten or more players is
hidden too, from everybody but its author. Flags for OFFENSIVE or SPAM on a quiz
somebody wrote also file a `user_report` (subject QUIZ), as above. The author
sees what was flagged and why; changing a question settles its flags and shows
it again, and an edit settles the flags on the quiz as a whole except offensive
and spam. To look at what players flagged, and to lift a hide that was wrong:

```sql
SELECT f.quiz_id, f.question_id, f.reason, count(*) FROM quiz_flag f
WHERE f.resolved_at IS NULL GROUP BY 1, 2, 3 ORDER BY 4 DESC;

UPDATE quiz_flag SET resolved_at = now() WHERE quiz_id = :quiz_id AND resolved_at IS NULL;
UPDATE quiz SET hidden_at = NULL WHERE id = :quiz_id;
UPDATE quiz_question SET hidden_at = NULL WHERE quiz_id = :quiz_id;
```

**Then close the report**, whatever was decided, with a line saying what:

```sql
UPDATE user_report SET resolved_at = now(), resolution = 'hidden: abusive name'
WHERE id = :report_id;
```

**Lifting** a sanction after an appeal: `DELETE FROM social_sanction WHERE user_id = :user_id;`

A ban outlives the account. If a banned account is deleted, a SHA-256 of its
sign-in subject (the one it last signed in with) goes to `social_ban` (a
database trigger, V26), and an account signing in with the same Apple or Google
ID cannot make a profile for two years; the app tells it Friends is not
available. Someone who comes back with a different Apple or Google ID is not
caught. To lift one for an account that no longer exists, ask the person for
their new account's id (it only matches if they used the same sign-in) and run
`DELETE FROM social_ban WHERE subject_hash = (SELECT encode(sha256(convert_to(auth_subject, 'UTF8')), 'hex') FROM app_user WHERE id = :user_id);`

A handle someone gives up (leaving, deleting the account, renaming) is held
for its former owner for 14 days in `social_handle_hold`, and reads as taken to
everybody else. Only the handle given up last is held per person. To release
one early, for example after banning someone for impersonation so the rightful
owner can take it: `DELETE FROM social_handle_hold WHERE handle = :handle;`

## Changing the guidelines

A change to what people agree to (not a typo) needs everybody to agree again:

1. Edit [`COMMUNITY-GUIDELINES.md`](COMMUNITY-GUIDELINES.md) and its version line,
   and the German translation [`COMMUNITY-GUIDELINES.de.md`](COMMUNITY-GUIDELINES.de.md)
   with it (apps in German are sent to the `.de.html` page; the English text
   is the one that counts).
2. Raise `WATCH_GURU_SOCIAL_GUIDELINES_VERSION` (default `2` since quizzes, 3 December 2026) in the
   deployment. Until they agree to the new version, users see a notice on the
   Friends tab and every social action but reading their own status is refused.

## Watch Guru's own quizzes

The quizzes the service ships with are in
`backend/src/main/resources/social/quizzes/official.json`, one per title,
keyed by `key`. Every start brings the database in line with the file: new
ones are added, changed questions replace the old ones (scores stay), and a
key taken out of the file takes its quiz down. They cannot be reported (players
can flag them, and enough flags hide a question until the file is fixed), and
the file is the only way to take one down: `removed_at` set by hand is cleared
at the next start while the key is still in the file. At
start the titles they are about are also fetched into the catalogue, so they
show a poster; a title whose name does not match the file is logged as a
`WARN` ("check its id"), since the TMDB ids were written by hand.

## Switching it off

`WATCH_GURU_SOCIAL_ENABLED=false` hides Friends in both apps without a new
build: every social route but the status one answers 404, and the tab says
Friends is not available. Nothing is deleted.

## Later

- An admin screen instead of SQL, and a notification when a report arrives.
- Bans that also catch a different Apple or Google ID (today a ban kept after
  deletion matches only the sign-in last used).
- Free text (quiz questions, recommendation notes) is checked by the word list
  and refuses links; a better filter is worth it once there is volume.
