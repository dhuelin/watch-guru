# Moderation

How reports are handled, and what has to be true before Friends (#90) can be
offered in a store build. Both stores require it of any app where users see
each other's content: Apple's guideline 1.2 asks for a filter, a way to report
with a timely response, a way to block, and published terms; Google Play's
user-generated content policy asks for the same.

| Requirement | Where it is |
|---|---|
| Terms users agree to | [`COMMUNITY-GUIDELINES.md`](COMMUNITY-GUIDELINES.md), agreed to when a profile is made (`social_profile.guidelines_version`) |
| Filter for objectionable content | `ContentFilter` and `backend/src/main/resources/social/blocked-words.txt`, on every handle and name; reserved handles in `watch-guru.social.reserved-handles` |
| Report | Profile menu → Report. Rows in `user_report` |
| Block | Profile menu → Block. Rows in `user_block`; hides both people from each other and ends every follow |
| Act on reports within 24 hours | This runbook. **Somebody has to actually do it** |
| Contact | support@huelin.dev, in the guidelines |

## The daily check

There is no admin screen yet. Reports are read with SQL against the
production database (`fly postgres connect -a <db-app>`, see
[`DEPLOYMENT.md`](DEPLOYMENT.md)).

Open reports, oldest first, with what the profile says now:

```sql
SELECT r.id, r.created_at, r.reason, r.note,
       r.reported_handle, r.reported_name,
       p.handle AS handle_now, p.name AS name_now, p.hidden_at,
       (SELECT count(*) FROM user_report o WHERE o.reported_id = r.reported_id) AS reports_in_total
FROM user_report r
LEFT JOIN social_profile p ON p.user_id = r.reported_id
WHERE r.resolved_at IS NULL
ORDER BY r.created_at;
```

`reported_handle` and `reported_name` are what the profile said when it was
reported, so a rename afterwards does not hide what was reported.

## Acting on a report

**It breaks the guidelines: hide the profile.** Nobody else can find or see it
from then on, whatever its own setting; its owner sees a notice in the app.

```sql
UPDATE social_profile SET hidden_at = now()
WHERE user_id = (SELECT reported_id FROM user_report WHERE id = :report_id);
```

**Serious, or repeated: remove the social profile.** It deletes the profile
and every follow; the person keeps their library. Blocks stay.

```sql
DELETE FROM follow WHERE follower_id = :user_id OR followee_id = :user_id;
DELETE FROM social_profile WHERE user_id = :user_id;
```

A person removed this way can make a new profile. If that becomes a problem,
the next step is an account-level ban, which does not exist yet.

**Then close the report**, whatever was decided, with a line saying what:

```sql
UPDATE user_report SET resolved_at = now(), resolution = 'hidden: abusive name'
WHERE id = :report_id;
```

**Un-hiding** after an appeal: `UPDATE social_profile SET hidden_at = NULL WHERE user_id = :user_id;`

## Changing the guidelines

A change to what people agree to (not a typo) needs everybody to agree again:

1. Edit [`COMMUNITY-GUIDELINES.md`](COMMUNITY-GUIDELINES.md) and its version line.
2. Raise `WATCH_GURU_SOCIAL_GUIDELINES_VERSION` (default `1`) in the
   deployment. Until they agree to the new version, users see a notice on the
   Friends tab and every social action but reading their own status is refused.

## Switching it off

`WATCH_GURU_SOCIAL_ENABLED=false` hides Friends in both apps without a new
build: every social route but the status one answers 404, and the tab says
Friends is not available. Nothing is deleted.

## Later

- An admin screen instead of SQL, and a notification when a report arrives.
- Account-level bans.
- Free text (quiz questions, recommendation notes) will need more than a word
  list before it ships.
