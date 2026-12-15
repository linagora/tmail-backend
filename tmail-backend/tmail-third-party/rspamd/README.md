# Twake Mail Rspamd plugin

Gives WebAdmin the anti-spam state of a user as Rspamd holds it.

## The `linagora/rspamd` image

`docker/` builds `linagora/rspamd:<Rspamd version>-lngplugin<n>`, currently `linagora/rspamd:4.3.3-lngplugin1`: the
official `rspamd/rspamd` image with the `tmail` controller plugin. The CI publishes it from `master` and the tags;
bump `lngplugin<n>` whenever the plugin changes, and the Rspamd version with the base image.

The plugin (`plugins/tmail.lua`) is enabled by `config/modules.local.d/tmail.conf`, which still applies when
`/etc/rspamd` is mounted. It reads the Redis servers of the Bayes classifier when it sets its own, else those of
`local.d/tmail.conf` or the global `redis` section. Disable it with `enabled = false;` in `local.d/tmail.conf`.

Its routes are served by the controller worker, under `/plugins/tmail/`, with the controller password:

- `GET /plugins/tmail/bayes?user=bob@domain.tld`: the messages learnt for the per user Bayes of a user, read from
  the Redis hash `RSbob@domain.tld` (`learns_spam`, `learns_ham`), and the `min_learns` of the classifier. Answers
  `409` when the classifier is not per user (`per_user = true`).
- `POST /plugins/tmail/bayes_delete?user=bob@domain.tld`: deletes the per user Bayes of a user, its statistics and
  its tokens (`RSbob@domain.tld_*`).
- `POST /plugins/tmail/bayes_rename?user=bob@domain.tld&new_user=robert@domain.tld`: merges the per user Bayes of a
  user into the one of its new name, adding the counts when the new name already has some. Answers `501` when the
  Bayes is sharded over several Redis servers and the two names are on different ones.

The tokens of a user are not indexed: these two `SCAN` the Redis keys, a slice per call so that Redis is never blocked
long. They take the `cursor` and `pending` key the previous call returned, until the cursor is `0`. A call examines at
most `scan_steps` times `scan_count` keys (100 times 1000), and stops once it found `max_keys` tokens (1000): set them
in `local.d/tmail.conf`. Whatever the size of the Bayes of the user, a run scans the whole database: on a large one,
it takes some time.

They need the controller `enable_password`, when the controller has one.

## WebAdmin

Installed with the Rspamd extension (`rspamd.properties`):

```
curl -XGET http://ip:port/rspamd/users/bob@domain.tld
```

```json
{
  "user": "bob@domain.tld",
  "bayes": {
    "learnedSpam": 312,
    "learnedHam": 1480,
    "minLearns": 200,
    "active": true
  }
}
```

`active` tells whether Rspamd classifies with the Bayes of this user: both counts reach `minLearns`.

- `404`: the user does not exist.
- `503`: Rspamd lacks the `tmail` plugin (use the `linagora/rspamd` image), or does not use per user Bayes.

The answer has one section per kind of information, so that more can be added.

## User deletion and rename

With the Rspamd extension, and `perUserBayes=true` in `rspamd.properties`, the per-user Bayes follows the user:

- the deletion of the user data (`POST /users/{user}?action=deleteData`) deletes it: the tokens derive from the
  content of the mails of the user;
- the rename of a user (`POST /users/{old}/rename/{new}?action=rename`) merges it into the one of the new name, so that the user
  keeps what Rspamd learnt.

Both steps are skipped, without contacting Rspamd nor logging anything, when `perUserBayes` is `false` (the default):
James then does not use the per-user Bayes of Rspamd. With `perUserBayes=true`, they are skipped, with a warning, when
Rspamd holds no per-user Bayes: no plugin, or no per-user Bayes.

They fail the task, which can then be run again, when the Bayes of the user may exist but cannot be changed:

- Rspamd or one of the Redis servers of the Bayes cannot be reached, or Rspamd stops in the middle of an operation;
- the James password is not the `enable_password` of the controller;
- for a rename, the Bayes is sharded over several Redis servers and the two names are on different ones;
- the plugin cannot follow the Bayes classifier: a `prefix` that does not key the statistics by recipient with `%r`,
  a `prefix` with `%l` while the statfiles have labels, a `per_user` script, or statfiles on different Redis servers.

With a sharded Bayes, Rspamd learns for a user on another Redis server while the one of the user is down. The deletion
goes through every Redis server of the Bayes. The rename only moves what is on the Redis server of the user: what Rspamd
learnt elsewhere during an outage stays under the old name.

Turning per-user Bayes off (`per_user` in Rspamd, `perUserBayes` in `rspamd.properties`) does not delete what Rspamd
learnt per user. As the steps are then skipped, delete or rename the users whose per-user Bayes must follow before
turning it off.
