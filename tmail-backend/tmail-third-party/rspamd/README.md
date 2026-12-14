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
