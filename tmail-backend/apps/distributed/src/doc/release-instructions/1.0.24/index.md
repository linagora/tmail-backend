# Distributed Twake Mail backend 1.0.24 release instructions

These instructions cover changes since 1.0.23, including the 1.0.23.1, 1.0.24-rc1 and 1.0.24-rc2 tags.

## Schema migration

Run these statements in the TMail keyspace (`USE <keyspace>;` first) **before deploying the new version**.

Every deployment: the `dkim_*` columns hold the [per domain DKIM configuration](#per-domain-dkim-signing-optional). The
WebAdmin DKIM routes, always loaded, prepare their queries on them at startup: TMail does not start without them, even
when no domain uses its own DKIM key.

```cql
ALTER TABLE domains ADD dkim_selector text;
ALTER TABLE domains ADD dkim_private_key text;
ALTER TABLE domains ADD dkim_public_key text;
```

Deployments loading `com.linagora.tmail.james.app.DistributedSaaSModule` (`extensions.properties`): the `features` columns
hold the [features granted by SaaS subscriptions](#saas-feature-gating-optional), and the SaaS module prepares its queries
on them at startup. Other deployments don't need them; adding them is harmless.

```cql
ALTER TABLE domains ADD features set<text>;
ALTER TABLE user ADD features set<text>;
```

A deployment that already ran a 1.0.24 release candidate has some of these columns: the statement adding an existing
column fails, which is harmless.

This release requires no OpenSearch mapping change. Reindexing is optional, see [Search](#search).

## Before upgrading

These changes stop the server from starting when they are not handled:

- [Schema migration](#schema-migration): add the `dkim_*` columns, and the `features` columns with
  `DistributedSaaSModule`.
- [Environment variables](#environment-variables-in-configuration-files): every `${env:NAME}` of the configuration files
  without a default value must be set.
- [WebAdmin CORS](#webadmin-cors): `cors.enable=true` requires `cors.origin`.
- [AI features](#ai-features): `ai.properties` requires an `https` `baseURL`.
- [Local delivery](#local-delivery): a custom `mailetcontainer.xml` using `TmailLocalDelivery` must declare the
  `local-address-error` processor.
- [RabbitMQ over TLS](#rabbitmq-over-tls): `amqps://` URIs now apply the `ssl.*` settings and default to port 5671.
- [Migration proxy](#migration-proxy): it needs a `blob.properties`, and a keystore for the TLS its shipped configuration
  enables.

These changes refuse what worked before:

- [SMTP authentication](#smtp-authentication): `AUTH` over clear text, and `AUTH` where it is not announced, are refused.
- [ManageSieve and POP3 authentication](#managesieve-and-pop3-authentication): `PLAIN` and OAuth over clear text are refused.
- [Shipped configuration files](#shipped-configuration-files): the image's `smtpserver.xml` refuses sending as another
  local user and messages over 20M.
- [Twake Space](#twake-space-and-the-twake-workplace-rabbitmq): `rabbitmq.uri` of `space.properties` is ignored.
- [Calendar](#calendar): esn-sabre 2.4.7.2 or later is required.
- [LDAP host name verification](#ldap-host-name-verification): the `ldaps` certificate must name the LDAP host.
- [Contact autocomplete over RabbitMQ](#rabbitmq-over-tls): an `amqp://` `address.contact.uri` no longer uses TLS.
- [Team mailbox reserved names](#team-mailbox-reserved-names): `team-mailbox` and `team-mailbox-admin`.
- [Aliases and groups](#aliases-and-groups): an alias or group whose source is an existing user is refused.
- [IMAP rights from delegated sessions](#imap-rights-from-delegated-sessions): `SETACL` and `DELETEACL` are refused.
- [New limits](#new-limits): keywords, attachments, PGP keys, IMAP strings, labels.
- [AES blob store](#aes-blob-store): reading a blob over `james.blob.aes.blob.max.size` fails.
- [REQUIRETLS](#requiretls): REQUIRETLS mail needs a valid certificate.
- [Migration proxy](#migration-proxy): clear-text IMAP `LOGIN` and submission `AUTH` are refused by default.

## Configuration

### Environment variables in configuration files

Mandatory review. A configuration file referencing an environment variable that is not set (`${env:NAME}`) is no
longer loaded with the literal placeholder as value: the server refuses to start, naming the missing variables.
`${env:NAME:-default}` keeps working, its default being used when `NAME` is unset. Set every variable your
configuration references, or give it a default value.

### WebAdmin CORS

Mandatory if `cors.enable=true` is set in `webadmin.properties`. `cors.origin` is now required, otherwise the server
refuses to start, and CORS headers are only sent when `cors.enable` is `true`:

```properties
cors.enable=true
cors.origin=https://admin.example.com
```

### Local delivery

Team mailboxes can now stop receiving mail: `TmailLocalDelivery` then hands the mails they refuse to the
`local-address-error` processor, and the mailet container refuses to start when that processor is missing. The shipped
`mailetcontainer.xml` declares it; a custom one using `TmailLocalDelivery` must declare it too, as the shipped file does.

### RabbitMQ over TLS

Mandatory if a RabbitMQ URI uses `amqps://`.

- An `amqps://` URI of `rabbitmq.properties` (`uri`, `twp.rabbitmq.uri`) now applies the `ssl.*` settings of
  `rabbitmq.properties` (trust store, validation strategy, client certificate), where 1.0.23 used the JVM's default trust
  store, and defaults to port 5671 (it was 5672). The broker certificate and its host name were already checked, and
  still are. Make sure the trust store of the `ssl.*` settings holds the CA of the broker (the default validation
  strategy uses the JVM's trust store), and declare the port when the broker does not listen on 5671. For these
  connections, `ssl.hostname.verifier=accept_any_hostname` does not turn the host name check off.
- Contact autocomplete (`address.contact.*` in `rabbitmq.properties`): the scheme of `address.contact.uri` alone decides
  TLS. An `amqps://` URI connects over TLS with the `ssl.*` settings, the certificate being verified by default; an
  `amqp://` URI stays in clear text, even when `ssl.enabled=true` is set for the main RabbitMQ. A deployment relying on
  `ssl.enabled=true` with an `amqp://` contact URI must switch it to `amqps://` and its TLS port.

## Behaviour changes

### SMTP authentication

Mandatory review. Twake Mail follows two new James defaults for SMTP:

- `auth.requireSSL` defaults to `true`, as for IMAP and POP3. On a server entry that does not set it, authentication is
  no longer announced over clear text, and `PLAIN`, `LOGIN`, `XOAUTH2` and `OAUTHBEARER` are refused with
  `538 5.7.11 Encryption required for requested authentication mechanism` until `STARTTLS` succeeded. Implicit TLS
  entries (`socketTLS="true"`, typically port 465) are not concerned. Deployments that intentionally allow clear-text
  authentication, for instance behind a load balancer terminating TLS, set in the concerned entries:

  ```xml
  <auth>
      <requireSSL>false</requireSSL>
  </auth>
  ```

- `AUTH` is only accepted on connections it is announced to, and refused otherwise with
  `502 5.5.1 Authentication not available`. This concerns the entries with `auth.announce` set to `never` or
  `forUnauthorizedAddresses` (clients within `authorizedAddresses` can no longer authenticate), and, without
  `auth.announce`, those with `authRequired` absent or `false` (never announced) or `true` (not announced within
  `authorizedAddresses`). On each entry where clients authenticate, announce it to every client: when the entry sets
  `auth.announce`, which takes precedence over `authRequired`, use `<auth><announce>always</announce></auth>`,
  otherwise `<authRequired>announce</authRequired>`. Relaying rules are unchanged.

The shipped `smtpserver.xml` announces authentication on ports 465 and 587, not on port 25.

### ManageSieve and POP3 authentication

Mandatory review if you run ManageSieve or POP3. `auth.requireSSL` now defaults to `true` for `PLAIN` and OAuth on the
entries of `managesieveserver.xml` and `pop3server.xml` that do not set it: they are refused over clear text until
`STARTTLS` succeeded. To keep clear-text authentication, set `<auth><requireSSL>false</requireSSL></auth>` in the
concerned entries.

### Shipped configuration files

Mandatory review if you run the configuration files of the image. Deployments mounting their own files keep their
behaviour, and may port these changes:

- `smtpserver.xml`: `verifyIdentity` is `true` on ports 465 and 587 (an authenticated user can only send as themselves,
  their aliases and the users who delegated to them, otherwise `550 5.7.1`), and `relaxed` on port 25 (authenticated
  sessions are checked the same way, and an unauthenticated mail with a local sender is asked to authenticate unless
  the `HELO` is a domain name holding a dot). Every listener sets `maxmessagesize` to `20M` (it was unbounded), the
  submission ports set `authRequired` to `announce`, and every handler chain loads
  `org.apache.james.smtpserver.DelegatedSenderHook`. Check beforehand that no client or application sends as an address
  its account does not own, nor submits mail for local senders on port 25 with a single-label `HELO`.
- `imapserver.xml`: `literalSizeLimit` is `20M`, announced through `APPENDLIMIT`. Without it, James now defaults to
  `100M` (it was unlimited).
- `mailetcontainer.xml`: `com.linagora.tmail.mailet.TMailSubAdressing` runs before `TmailLocalDelivery` in the
  `local-delivery` processor. It files the mails to `team+folder@domain` in that folder of the team mailbox (granted with
  `PUT /domains/{domain}/team-mailboxes/{name}/mailboxes/{folder}/subaddressing`): add it to your own file, otherwise they
  keep going to the INBOX. `RemoteDelivery` uses opportunistic STARTTLS (`startTLS`, `verifyServerIdentity=false`,
  `sslTrustAllCerts`).
- `usersrepository.xml`: passwords are hashed with `PBKDF2-SHA512-210000-512` instead of `SHA-512`, see
  [Passwords](#passwords).
- `cassandra.properties` and `cassandra-driver.conf` carry the values Twake Mail runs in production: `LOCAL_QUORUM` and
  `LOCAL_SERIAL` consistency levels, strong consistency disabled with the optimistic consistency level, low LWT retry
  counts, read repairs disabled. Set `cassandra.local.dc` on a cluster spanning several datacenters.
- `jvm.properties` and `opensearch.properties` carry production values too, such as
  `tmail.eventbus.synchronous.listener.groups`, `james.task.rabbitmq.qos` and the Cassandra search overrides
  (`opensearch.search.overrides`).
- `space.properties` is replaced by `twp.properties`, see
  [Twake Space](#twake-space-and-the-twake-workplace-rabbitmq).

### Twake Space and the Twake Workplace RabbitMQ

Mandatory if you use the Twake Space extension.

- The extension publishes, consumes and checks its dead letter queue on the RabbitMQ connection shared by the Twake
  Workplace components (TWP settings, user deletion and SaaS consumers, `AccountActivityListener`): the server of
  `twp.rabbitmq.uri` in `rabbitmq.properties`, or of `rabbitmq.uri` without it. `rabbitmq.uri` and
  `rabbitmq.management.uri` of `space.properties` are ignored, with a warning at start. Before upgrading, check that
  `twp.rabbitmq.uri` points to the server, vhost and credentials that `rabbitmq.uri` of `space.properties` used:
  otherwise the space events, the team mailbox events and the activity publication move to the RabbitMQ of TMail.
- Without `twp.rabbitmq.management.uri`, the dead letter health checks use the management URI of `rabbitmq.properties`
  on the host of `twp.rabbitmq.uri`, without its user information. Set it when the management API of the Twake
  Workplace RabbitMQ is on another port, scheme or address: `twp.rabbitmq.management.uri=http://twp-rabbitmq:15672`.
- `space.properties` is deprecated, and still read as long as `twp.properties` holds no `space.*` key. To migrate, move
  all its keys at once to `twp.properties` with the `space.` prefix (`enabled` becomes `space.enabled`), except
  `space.exchange`, which keeps its name.

### Calendar

Mandatory if you use the OpenPaaS / esn-sabre integration (`openpaas.properties`).

- Twake Mail looks calendar events up by UID with a single `POST /calendars/{userId}/events` query, an endpoint esn-sabre
  added in 2.4.7.2 (ISSUE-526). Upgrade esn-sabre to 2.4.7.2 or later before deploying: with an older one, answering
  an invitation (accept, maybe, decline), updating an event from a mail and `RestrictiveCalDavCollect` no longer find
  the event.
  `RestrictiveCalDavCollect` with `alignmentMode` `none` or `sameDomain` leaves the organizer checks of a `REQUEST` or
  `CANCEL` to esn-sabre, which performs them from 2.5.0.3.
- External invitations failing sender alignment get an `X-TWP-Message` warning (`calendar-sender-mismatch`). Importing an
  invitation from a mail requires a valid `From`, and is refused when an owned calendar holds the UID or when that cannot
  be verified.

### LDAP host name verification

Mandatory if `usersrepository.xml` uses an `ldaps://` server. The host name of `ldapHost` is now checked against the
server certificate, and the connection fails when it does not match. Reissue the certificate, or turn the check off with
the `verifyHostname="false"` attribute of the `usersrepository` element. `trustAllCerts="true"` and
`verifyHostname="false"` are reported by a warning at start.

### Team mailbox reserved names

Mandatory if you use team mailboxes. `team-mailbox` and `team-mailbox-admin` are the local parts of the system accounts
that own and administer the team mailboxes of a domain: users, aliases, groups and team mailboxes can no longer take
them. A team mailbox created with one of these names is no longer listed nor reachable: look for one with
`GET /domains/{domain}/team-mailboxes` and move its content to a team mailbox with another name before upgrading. Users,
aliases and groups with these names, in TMail or in your LDAP or OIDC provider, are not removed nor refused at login,
but would be taken for the owner or administrator of the team mailboxes of their domain: remove or rename them, and
prevent your identity providers from creating them.

### Aliases and groups

Mandatory review. Creating an alias or a group whose source address is an existing user is refused (`409` on WebAdmin,
it used to answer `204`). Existing mappings are kept, and still divert the mail of that user. List them with
`GET /mappings`, and remove the ones to drop with `DELETE /address/aliases/{destination}/sources/{source}` or
`DELETE /address/groups/{group}/{member}`. Update provisioning scripts accordingly.

### IMAP rights from delegated sessions

Mandatory if tools change mailbox rights over IMAP from a delegated session (`user+other` SASL authorization), for
instance migrations. Such a session can no longer run `SETACL` nor `DELETEACL`, unless the logged in user is an
administrator (of `usersrepository.xml`, or `auth.adminUsers` of `imapserver.xml`) and the IMAP server declares
`<imapPackages>com.linagora.tmail.imap.TMailImapPackage</imapPackages>` in `imapserver.xml`. JMAP delegated sessions can
no longer change mailbox rights either.

### New limits

Mandatory review. Beyond these limits, requests that used to succeed are refused:

- Keywords (IMAP user flags) of a message: 128, and 4096 bytes in total. Adding more is answered `NO [LIMIT]` on IMAP
  (an `APPEND` included) and `tooManyKeywords` on JMAP `Email/set` and `Email/import`; removing stays possible. Raise
  `james.mailbox.max.user.flags.per.message` and `james.mailbox.max.user.flags.total.size` in `jvm.properties` if a
  client or integration needs more.
- JMAP `Email/set` and `Email/send`: `max.attachments.per.mail` in `jmap.properties` (256 by default) attachments, within
  `maxSizeAttachmentsPerEmail`, otherwise `tooLarge`. Result references resolve to at most 10 MiB.
- PGP public keys: a user stores at most `tmail.keystore.max.keys.per.user` keys (`jvm.properties`, 10 by default);
  stored keys are kept.
- IMAP: a string literal, a `SETMETADATA` value included, is at most 8 KiB, and an annotation size limit above 8 KiB is
  capped to it. `LIST` patterns are bounded.
- Labels: `displayName` not blank and at most 255 characters, description at most 4096 characters. JMAP settings are
  size-limited.
- Upload from URL only accepts the `gzip` and `deflate` encodings.
- New users: local parts holding invisible characters or misplaced dots (`..`, `.a`, `a.`) are refused.

### AES blob store

Mandatory if `encryption.aes.enable=true` is set in `blob.properties`. Reading a blob larger than
`james.blob.aes.blob.max.size` (`jvm.properties`, 100 MiB by default) now fails, instead of returning its first bytes as if
complete. Make sure it is at least as large as the largest stored blob.

### REQUIRETLS

Mail sent with `REQUIRETLS` (RFC 8689) only leaves over TLS, to a server announcing `REQUIRETLS` whose identity is checked
and whose certificate is valid for the JVM trust store (or the configured socket factory), even with the opportunistic
settings of the shipped `mailetcontainer.xml`. Otherwise it bounces. Add a private CA to the JVM trust store if you rely
on one. Mail sent without `REQUIRETLS` is unchanged.

### Deleted message vault

The expiry of the deleted message vault (`DELETE /deletedMessages?scope=expired`) now purges every owner present in the
vault, team mailboxes and deleted users included: 1.0.23 skipped the owners the users repository does not list, and kept
their entries forever. The first run after the upgrade deletes their entries older than `retentionPeriod`: restore what
is still needed before it runs.

### Blob ids

Mandatory review. From 1.0.21.1 to 1.0.23, new blob ids carried 128 bits when `james.blobid.entropy` was unset. They now
carry the full SHA-256 by default. Blobs stay readable, but new copies of the content stored since 1.0.21.1 are no longer
deduplicated against it. If `james.blobid.entropy` is unset, add `james.blobid.entropy=128` to `jvm.properties` to keep
the current ids. Deployments that set it to `256` are unchanged.

### Passwords

Mandatory review if Twake Mail stores the passwords (not with LDAP). At a successful login, a password stored with
another algorithm than the configured one is hashed again with it, and new SHA family digests are computed on the UTF-8
bytes of the password (algorithm suffixed `-utf8`, such as `SHA-512-utf8`). With a SHA family algorithm configured,
1.0.23 cannot verify the digests hashed again: rolling back, or mixing versions in the cluster, fails the login of the
users who logged in on 1.0.24. PBKDF2 digests, such as the `PBKDF2-SHA512-210000-512` of the shipped
`usersrepository.xml`, are verified by 1.0.23, at a higher CPU cost per login than `SHA-512`.

### Rspamd listener

Mandatory if `listeners.xml` registers `org.apache.james.rspamd.RspamdListener` (or `SpamAssassinListener`). It no
longer reports the messages added to the INBOX as ham, only those moved to or out of the Spam mailbox. To keep the
former behaviour:

```xml
<listener>
    <class>org.apache.james.rspamd.RspamdListener</class>
    <configuration>
        <reportAdded>true</reportAdded>
    </configuration>
</listener>
```

### POP3 unique ids

Mandatory review if you run POP3. `UIDL` unique-ids become `<UIDVALIDITY>-<UID>`: clients leaving their mail on the
server download their INBOX once more after the upgrade.

### JMX

Mandatory if you use JMX, for instance `james-cli`. The connector only starts with both `jmxremote.password` and
`jmxremote.access` in the configuration folder, or when it can generate them there at start; otherwise it logs
`The JMX connector is not started` and the server runs without it. It listens on `jmx.address` only. To run it without
authentication on a trusted network, set `jmx.authentication.disabled=true` in `jmx.properties`.

### WebAdmin behind a reverse proxy

Mandatory review if a reverse proxy fronts WebAdmin. The `Forwarded` and `X-Forwarded-*` headers are ignored, unless the
request comes from an IP address listed in `trusted.proxies` of `webadmin.properties` (comma separated): otherwise the
audit logs, such as the admin searches of user mails, record the IP of the proxy. WebAdmin also rejects requests carrying
`X-HTTP-Method-Override`.

### IPv6 networks

Mandatory review if your configuration lists IPv6 networks, for instance `authorizedAddresses` in `smtpserver.xml`.
Their prefix length now applies as written: it used to be rounded to whole bytes, matching a wider or narrower network.
An address without prefix stands for itself (`/128`), and a prefix above 128 is refused.

### Search

- OpenSearch normalizes the indexed and searched text to NFC. A word written decomposed (`e` + U+0301) in a message
  indexed before the upgrade is not found until it is reindexed (`POST /mailboxes?task=reIndex`). Contacts indexed
  before the upgrade are not migrated either.
- `opensearch.mailbox.index.codec` (`opensearch.properties`) defaults to `best_compression`: it applies to the mailbox
  indices created afterwards, existing ones keep their codec until reindexed. `default` keeps LZ4.

### AI features

Mandatory if you use `ai.properties` (AI bot, AI labelling, `AiBot/Suggest`).

- `baseURL` is required and must be an `https` URL: the server refuses to start when it is blank or `http`. A blank value
  used to fall back to a third-party demo server over HTTP. Set it to your LLM API, `https://api.openai.com/v1` for
  OpenAI, or add `baseURL.allowHttp=true` to keep an `http` URL on a trusted network.
- Every model call names the user it is counted against (`user` body field and `x-litellm-customer-id` header,
  `email:<address>`) and its kind (`x-twake-service-detail` and `x-twake-initiator` headers), for the per-user quotas of
  an AI gateway such as LiteLLM: set `baseURL` and `scribe.url` to the gateway, `apiKey` and `scribe.token` to the key it
  issued. When the gateway refuses a call for a quota, `AiBot/Suggest` answers an `ai_quota_exceeded` error instead of
  `serverFail`, the AI bot replies to the sender which limit is reached, and the label classifier leaves the mail
  unclassified without retrying it.
- The AI bot no longer answers mails without sender, and the Scribe relay answers `400` to a body that is not a JSON
  object.

### JMAP and IMAP

- `/publicAsset` and `/unauthenticatedDownload` only render inline the media types known to be passive; other content is
  served as an attachment.
- A delegate can no longer change a `Filter/set` rule holding a `forwardTo`, nor the managers of the delegator's team
  mailboxes (`TeamMailboxMember/set`).
- IMAP advertises and enables `CONDSTORE` (RFC 7162) by default. Test the IMAP clients in use (Thunderbird, Outlook,
  Apple Mail) against the new version; adding `CONDSTORE` to `disabledCaps` in `imapserver.xml` keeps the 1.0.23 behaviour.
- IMAP `APPEND` and `REPLACE` accept the `UTF8 (~{n} ...)` form of RFC 6855 that clients send once they enable
  `UTF8=ACCEPT`: with 1.0.23, Thunderbird failed to save its sent messages (`APPEND failed. IO failure.`). Deployments
  that added `UTF8=ACCEPT` to `disabledCaps` for that reason can advertise it again, after testing Thunderbird saving
  a message larger than `inMemorySizeLimit` to Sent.
- The identity annotations under
  `/private/vendor/tmail/identities` are read-only. Only names whose first segment is `#TeamMailbox` are team mailboxes:
  `#TeamMailboxes` or `#TeamMailboxX.sales` are regular folders.
- SMTP, POP3 and ManageSieve close the connection after 3 authentication failures, as IMAP does.
- Sieve `vacation` only replies to messages whose headers name the user or its aliases.

### Logs

The logging context of protocol connections holds the client IP only: `james.protocols.mdc.hostname` is ignored and can
be removed from `jvm.properties`. Log queries relying on the `host` field must use `ip`.

### Custom extensions

- The `twake-space` Maven artifact is renamed `twake-extension`; Java packages are unchanged.
- Extensions injecting the shared `StreamingChatLanguageModel` must inject `ChatModelProvider` and get the model of each
  call with `forCall(AiCall)`.

## New features

### Per domain DKIM signing (Optional)

The `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain (generated by the
server when omitted, refused above 4096 bits), in the `dkim_*` columns of the [schema migration](#schema-migration). The
`com.linagora.tmail.mailet.DomainDKIMSign` mailet signs a mail when the domain of its `From:` has such a configuration:
place it right before `RemoteDelivery`, where only mail allowed to relay reaches it. See `DomainDKIMSign` in the
[extra mailets documentation](../../../../../../../docs/modules/ROOT/pages/tmail-backend/configure/extra-mailet.adoc).

### SaaS feature gating (Optional)

The `ai` block of SaaS subscription messages grants features such as `ai.scribe` and `ai.rag`, stored in the `features`
columns of the [schema migration](#schema-migration). `ai.jmap.capability.applyWhen=com.linagora.tmail.saas.filter.SaaSScribeEnabled`
in `ai.properties` gates Scribe on `ai.scribe`, and `com.linagora.tmail.saas.filter.SaaSRagEnabled` as the `applyWhen`
of the `RagListener` gates RAG indexing on `ai.rag`. Switching to `SaaSScribeEnabled` turns Scribe off for every account
until the billing system has published its subscriptions again with the `ai` feature.

### Twake Workplace extensions (Optional)

The Twake Workplace extensions share the optional `twp.properties` file, and the RabbitMQ server of `twp.rabbitmq.uri`
(or of `rabbitmq.uri` without it). See the
[Twake Workplace integration](../../../../../../../docs/modules/ROOT/pages/tmail-backend/configure/twake-workplace.adoc)
documentation.

- Mail usage reports: `guice.extension.module=com.linagora.tmail.quota.MailUsageModule` in `extensions.properties`
  reports the size usage of each user and team mailbox to the Twake Workplace quota service (`mailUsage.*` keys). Run
  `POST /quota/usage?action=report` once after enabling it, then from a cron.
- Quota states: `com.linagora.tmail.quota.QuotaStatesModule` refuses new messages in the mailboxes whose Twake Quota
  pool or member is `exceeded`, from the states Twake Quota publishes (`quotaStates.*` keys).
- Account activity: `com.linagora.tmail.activity.AccountActivityListener` in `listeners.xml` publishes each mail delivered
  into a personal mailbox as a `com.twake.mail.email.received.v1` event, on the `activity` exchange by default.

### Send on behalf (Optional)

A delegator can restrict a delegatee to sending on behalf (`sendAs` of `Delegate/set` and the WebAdmin delegation
routes): the delegatee is then named in the `Sender` header field. Over SMTP, this relies on the
`org.apache.james.smtpserver.DelegatedSenderHook` handler: the shipped `smtpserver.xml` loads it, add it to the handler
chains of your own file.

### RAG in Twake Workplace partitions (Optional)

`openrag.partition.pattern` (`ai.properties`) accepts a `{workspace}` placeholder, filled with the host of the URL held
by the LDAP attribute `openrag.partition.workspace.ldap.attribute` (`twakeWorkspaceUrl` by default) of the user. The
current partitions are kept unless the pattern is changed.

### Mailets (Optional)

`UnwrapTnef` turns Outlook `winmail.dat` attachments into regular ones, and `EmbedCalendarAttachments` attaches the
drive files referenced by calendar invitations, for air-gapped recipients. `ClamAVScan` gets an optional
`notScannedProcessor` for the mails CLAMD could not scan. See the
[extra mailets documentation](../../../../../../../docs/modules/ROOT/pages/tmail-backend/configure/extra-mailet.adoc).

## Migration proxy

Mandatory if you run the migration proxy.

- The mail queue and the blob store are now persistent, as in the Postgres Twake Mail app: the embedded ActiveMQ mail
  queue for a single proxy, the RabbitMQ one when a `rabbitmq.properties` is present, and the blob store of
  `blob.properties`. The image ships a `blob.properties` using Postgres: a configuration folder without it falls back to
  S3, which then needs its settings. Provide a `rabbitmq.properties` if several proxies share the mail queue.
- The IMAP proxy honours `plainAuthDisallowed` (default `true`) and `auth.requireSSL`: until the connection is encrypted,
  `LOGIN` and `AUTHENTICATE PLAIN` are refused and `LOGINDISABLED` is announced. Set `plainAuthDisallowed` to `false`
  only when TLS ends before the proxy, for instance on a load balancer.
- The SMTP submission proxy only announces and accepts `AUTH` over TLS: `submission.auth.requireSSL` now defaults to
  `true`, so `submissionproxy.xml` listeners need `startTLS="true"` or `socketTLS="true"`. To keep clear-text
  authentication, set `submission.auth.requireSSL=false` in `migrationproxy.properties`.
- The shipped `imapserver.xml` and `submissionproxy.xml` enable STARTTLS with the keystore `conf/keystore` (secret
  `migrationproxy`): provide it, or mount your own files.
- The shipped backend `smtpserver.xml` verifies sender identities (`true` on the submission ports, `relaxed` on port 25),
  and the shipped `mailetcontainer.xml` of the proxy relays to the backends with a dotted `HELO`
  (`migration.smtp.heloName`, `migration-proxy.localdomain` by default), which the `relaxed` check requires for
  unauthenticated mail from local senders. Port these changes to your own files.

## TMail deployment

Update the distributed server image to `linagora/tmail-backend:distributed-1.0.24`. Deployments using AI features should
use `linagora/tmail-backend:distributed-ai-1.0.24`. If running the migration proxy, update it to
`linagora/tmail-migration-proxy:1.0.24`.

## References

* Official Twake Mail release notes: https://github.com/linagora/tmail-backend/releases/tag/1.0.24
* James upgrade instructions: https://github.com/apache/james-project/blob/999d5fd6f80c617b9661f3baff39095e83721782/upgrade-instructions.md
