# Changelog
All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](http://keepachangelog.com/en/1.0.0/)

## [Unreleased]

### James

#### Added

- JAMES-4235 Lucene as a search implementation for the Postgres app (the distributed apps refuse it), the default of the Postgres single node sample. The index is stored under `var/store/lucene`, or in the folder set by the `james.lucene.index.folder` JVM property.
- [ENHANCEMENT] IMAP `LIST` accepts several mailbox patterns (RFC 5258), `APPEND` and `REPLACE` accept the `UTF8` message data of RFC 6855 (Thunderbird with `UTF8=ACCEPT`), and `CONDSTORE` is advertised and enabled by default (it can still be listed in the disabled capabilities).
- [ENHANCEMENT] `ClamAVScan`: the optional `notScannedProcessor` sends a mail CLAMD could not scan (unreachable, or replying an error such as its size limit) to a processor, for instance to store it in a mail repository. None by default: such a mail keeps flowing, unmarked.

#### Changes

- [ENHANCEMENT] SMTP `AUTH`: `auth.requireSSL` now defaults to `true`, as for IMAP and POP3, so `PLAIN` and `LOGIN` are no longer accepted nor announced over a clear-text connection when it is unset, and `XOAUTH2` and `OAUTHBEARER` follow the same default. `AUTH` is refused (`538 5.7.11`) on connections where it is not announced; the sample submission ports (465, 587) now announce it to every client. Replies carry enhanced status codes. See the release instructions.
- [ENHANCEMENT] SMTP, POP3 and ManageSieve close the connection after 3 authentication failures, as IMAP does.
- [ENHANCEMENT] POP3 `UIDL` unique-ids include the mailbox `UIDVALIDITY`, so they are no longer reused once the INBOX is recreated: clients leaving mail on the server may download their messages once more.
- [ENHANCEMENT] Sieve `vacation` only replies to messages whose headers name the user (`To`, `Cc`, `Bcc`, `Resent-*`, `:addresses` and the user's aliases) and sets the `From` header of the reply.
- [ENHANCEMENT] Local delivery: when a Sieve `fileinto` targets a folder that can never be created, the mail is delivered to the INBOX instead of failing the delivery.
- [ENHANCEMENT] IMAP: `PERMANENTFLAGS` lists only the flags the session may change, `BADCHARSET` lists each charset once by its canonical name, `SEARCH RETURN (SAVE)` alone returns no result, `MOVE` is refused in a mailbox selected read-only and sends `COPYUID` in an untagged `OK` before the `EXPUNGE` responses, and `HIGHESTMODSEQ` is never `0`.
- [ENHANCEMENT] Mailbox names containing control characters are refused.
- [ENHANCEMENT] Blob ids use the full SHA-256 by default; `james.blobid.entropy=128` keeps the shorter ids.
- [ENHANCEMENT] LDAP: the server host name of `ldaps` connections is verified (`verifyHostname`, `true` by default, can turn the check off). `trustAllCerts` and `verifyHostname=false` are reported by a warning at start.
- [ENHANCEMENT] Postgres: TLS is preferred by default, and a CA file can be configured.
- [ENHANCEMENT] Pulsar: the TLS host name of the broker and admin endpoints is verified (`tls.hostname.verification`, `true` by default), with `tls.trust.certs.file.path` for the trusted certificates.
- [ENHANCEMENT] Users repository: new SHA family digests are computed on the UTF-8 bytes of the password (algorithm suffixed `-utf8`, such as `SHA-512-utf8`; digests without the suffix still verify), and a password stored with an outdated algorithm is hashed again after a successful login. The sample configurations hash with PBKDF2-SHA512 and an explicit iteration count.
- [ENHANCEMENT] Sample configurations: `RemoteDelivery` uses opportunistic STARTTLS (without checking the certificate) when the receiving server offers it.
- [ENHANCEMENT] `POP3BeforeSMTPHandler` is deprecated.
- [ENHANCEMENT] Rate limiters count sub-addresses and case variants as one address.
- [ENHANCEMENT] `RemoteDelivery`: `REQUIRETLS` mail leaves only over an actual TLS session, to a server announcing `REQUIRETLS` (STARTTLS is attempted), and bounces otherwise; host names coming from MX records use the default port and are ignored when they are not host names; gateway credentials are used only with a gateway.
- [ENHANCEMENT] Spring app: STARTTLS is enabled on IMAP with a self-signed keystore generated at first start when none exists, and the JMX password is generated at start (in a file readable by its owner only) when the shipped one is the published template.
- [ENHANCEMENT] WebAdmin honours `cors.enable` (`cors.origin` is then required) and answers preflights with fixed allow-lists; request bodies are logged in DEBUG only.
- [ENHANCEMENT] JMAP: result references resolve to at most 10 MiB (`invalidResultReference` beyond), and `Core/echo` bounds the echoed arguments.
- [ENHANCEMENT] IMAP `LIST` bounds its patterns (1024 characters each, 32 patterns and 8 KiB per list), string literals are at most 8 KiB (including `SETMETADATA` values, refused with `BAD` before being read; an annotation size limit above 8 KiB is capped to it).
- [ENHANCEMENT] User flags (keywords) of a message are limited to 128 (`james.mailbox.max.user.flags.per.message` system property) and to 4096 bytes in total (`james.mailbox.max.user.flags.total.size`): adding a flag beyond them is rejected (IMAP answers `NO [LIMIT]`, JMAP the `tooManyKeywords` error), removing flags stays possible. A flags update spanning several mailboxes may fail midway.

#### Fixes

- [FIX] JAMES-4240 Per-recipient headers are kept when recipients are rewritten.
- [FIX] JMAP `Email/set` validates the fine-grained rights needed to update flags more strictly.
- [FIX] JAMES-4236 JMAP `Mailbox/set` resolves creation references of updates and destroys with the creations of the same call and of earlier calls of the request, keeps per-item `invalidArguments` for unresolved ones, and creation references are only resolved where a method expects ids (a `createdIds` mapping no longer rewrites free text such as an email subject).
- [FIX] JMAP `/downloadAll` and `/download` cacheable responses carry `Vary: Authorization`.
- [FIX] STARTTLS: a refused `STARTTLS` no longer closes the connection on the next command (SMTP, POP3, ManageSieve, IMAP).
- [FIX] ManageSieve follows RFC 5804: `PUTSCRIPT` and `CHECKSCRIPT` literals are read by octet count, `NO` texts are quoted on a single line, `LOGOUT` is terminated by a CRLF, invalid escapes in quoted strings are rejected.
- [FIX] Sieve scripts: a refused `SETACTIVE` and a `PUTSCRIPT` over the active script keep it active.
- [FIX] SMTP: a refused second `MAIL` no longer discards the open transaction, unknown, duplicated or invalid `MAIL` parameters are rejected, an unsupported `RCPT` parameter answers `555 5.5.4`, duplicated recipients are merged instead of sending the mail to the error processor, the `HELO`/`EHLO` greeting no longer ends with a stray `)`.
- [FIX] `MailAddress` accepts the RFC 821 source route (`<@example.com:alice@domain>`) and ignores it.
- [FIX] POP3 `CAPA` no longer advertises `STLS` once TLS is active.
- [FIX] `AttachmentFileNameIs` and `PartHasContentType` match case-insensitively and walk `multipart/alternative`.
- [FIX] IMAP: pipelined commands no longer overtake queued ones; a literal of a rejected command is no longer executed as commands; every synchronizing literal of a command gets its continuation request; an unterminated quoted string is `BAD`; the `BYE` of the third failed authentication is sent before closing.
- [FIX] IMAP: `CLOSE` on a mailbox the user may not expunge answers `OK`, a refused `DELETE` of the selected mailbox keeps it selected, a client cancelling `AUTHENTICATE` is answered `BAD`, `MODIFIED` carries no number, `GETQUOTA` and `SETQUOTA` accept a quoted quota root.
- [FIX] IMAP: `FETCH` rejects zero part numbers and empty header lists, `BODY[]` without the `s` right leaves `\Seen` unset instead of failing, `BODY[HEADER.FIELDS]` and `ENVELOPE` support raw UTF-8 headers and no longer keep the RFC 5322 quoting of display names.
- [FIX] IMAP: `ID` fields without value, impossible `APPEND` date-times, flags that are not atoms, and an empty `STATUS` item list answer `BAD`.
- [FIX] IMAP: `LIST` and `LSUB` match `INBOX` case-insensitively and qualify another user with the session domain; a name whose first level is `INBOX` in another case is a child of INBOX; `RENAME` refuses a mailbox into its own sub-tree (INBOX excepted); `GETMETADATA` takes its options before the mailbox.
- [FIX] IMAP: `DELETE`, `GETMETADATA`, `SETMETADATA`, `COPY` and `MOVE` no longer reveal mailboxes the user has no `Lookup` right on; refusal texts of `GETACL`, `LISTRIGHTS` and `SETQUOTA` name the mailbox properly.
- [FIX] IMAP selection: `QRESYNC` `SELECT` reports the flag changes since the known mod-sequence, `UIDNEXT` is above every announced UID, `RECENT` no longer exceeds `EXISTS` after an expunge, `COPYUID` lists the UIDs actually copied, and a selection stops tracking a mailbox once the user loses its `Read` right.
- [FIX] Cassandra: the first UIDs allocated by `COPY` and `MOVE` in a new mailbox start at 1.
- [FIX] OpenSearch: an IMAP `TEXT` search also matches the headers, or at least the addresses, subject and `Message-ID` when `opensearch.indexHeaders=false`.
- [FIX] IMAP: `GETMETADATA` accepts `/private`, `/shared` and partial vendor entries (`DEPTH`) and `""` designates the server annotations; a TAB in a `LIST` pattern list is `BAD` instead of looping forever; `ENABLE` lists only the newly enabled extensions; `LISTRIGHTS` lists the always granted rights first; `GETQUOTA`/`GETQUOTAROOT` answer a single `QUOTA` response per root, also for a root without limits; undefined system flags (`\Bogus`) are refused with `BAD`, and stored keywords that are not atoms are no longer written; `QRESYNC` known sequence and UID sets are paired item by item; INBOX as first level of a name only folds the ASCII case.
- [FIX] IMAP: `COMPRESS` requires authentication, pipelined requests are bounded, and a `STARTTLS` followed by pipelined data or queued behind a `LOGIN` is refused.
- [FIX] IMAP framing: literals (spooled to a file or not, several per command, close to 2 GiB) and over-long lines are handled the same whatever the segmentation, lines are no longer scanned quadratically, and a line of `maxLineLength` octets is accepted when its CR and LF arrive apart.
- [FIX] IMAP: authentication failures are counted atomically and the connection is closed at the third one, and `AUTHENTICATE` handles one response per challenge.
- [FIX] Mailbox modification sequences: deleting messages (POP3 `DELE`, JMAP destroy and moves) and `MOVE` raise `HIGHESTMODSEQ` (before the expunge is notified), while a flags update changing nothing does not.
- [FIX] Mailbox: `COPY`/`MOVE` of a single range run entirely under the JVM locker (memory, JPA); a copy by message id is `\Recent` as a range copy and honours `james.mailbox.handleRecent`; `RENAME` creates the missing parents of the target.
- [FIX] ManageSieve `HAVESPACE` rejects an empty script name as `PUTSCRIPT` does.
- [FIX] MDN: an `Error` field ending with whitespace is no longer read as an extension field.
- [FIX] Mailbox export: a failed backup is no longer reported as completed with a truncated archive.
- [FIX] Quota: a zero limit gives a ratio of 0 (nothing used) or 1 instead of `NaN`/`Infinity`, which made the quota search listener dead-letter its events; `GET /quota/users` supports `offset + limit` above 10000.
- [FIX] WebAdmin answers `400` instead of `500` for a JSON `null` body, a body with trailing content or duplicated keys, an invalid DLP regex or missing DLP `rules`, an invalid identity `bcc`/`replyTo`, an out of range vacation date, an empty password at user creation, an invalid sender or recipients of `mail-transfer-service`, a mail repository without protocol, a reprocessing into an unknown queue or processor, a mailbox content clearing on an invalid name, a re-indexing with a non positive `messagesPerSecond` or an unknown `mode`, a mapping of a domain to itself, and a vault criterion with an unparsable or missing value or a non-boolean `hasAttachment`.
- [FIX] WebAdmin: identity routes and `reIndex` of an unknown user answer `404`, a Cassandra upgrade to an unplannable version answers `410`, and error messages of sieve quota, mail queues, tasks, DLP and mappings are readable and correctly typed.
- [FIX] Users: local parts holding invisible characters (soft hyphen, zero-width spaces, control characters) or misplaced dots (`..`, `.a`, `a.`, `a..b`) are refused at user creation; deleting a user removes its delegations; `Delegate/set` refuses delegating an account to its owner.
- [FIX] Recipient rewrite table: a group can no longer be its own member (`409`), and mapping sources without a domain part can be read back (`GET /mappings` no longer answers `400`).
- [FIX] `SMIMECheckSignature` selects the signer certificate named by the signer id, bounds the certification path searches, honours the revocation lists carried by the message and requires the signer certificate to match the sender (otherwise `Signer mismatch`); only well-formed signed messages are recognised as S/MIME signed.
- [FIX] OIDC: the JWKS key set is cached for 10 minutes instead of being fetched for each token.
- [FIX] Sender header checks: the domain of `Sender` must already be local before IDNA mapping, messages with several `From` or `Sender` fields, or header names that are not printable characters followed by `:`, are refused; sender identity refusals answer `550 5.7.1` (`554 5.5.4` for a missing `From`) instead of `503`.
- [FIX] SMTP: line endings are checked once the message size limit is exceeded, `SIZE` is counted as a long (a message over 2 GiB is no longer accepted), and the STARTTLS check is turned back on after `DATA`.
- [FIX] CrowdSec: the client address is checked once the PROXY header is read (SMTP, POP3, IMAP) before any command, decisions are queried by IP (`failClosed` optionally refuses the client on timeout), only a ban refuses a client, and the SMTP session of a banned client is closed; the POP3 check no longer sends an extra `+OK`.
- [FIX] `ClamAVScan`: a mail that could not be scanned is no longer marked clean; the documented `socketTimeout` is accepted.
- [FIX] `ICalendarParser`: inline `ATTACH` values are no longer decoded into temporary files, and the custom timezones of a mail share a bounded budget instead of emptying the ical4j zone ID pool.
- [FIX] Mailets: `AddDeliveredToHeader` replaces the `Delivered-To` fields already present, `UseHeaderRecipients` and `ServerTime` only keep local recipients unless the mail may relay, `Bounce`, `NotifySender` and `NotifyPostmaster` use postmaster as the default sender, `ToSenderFolder` no longer always logs an error, `StripAttachment` counts duplicated names, `MailAttributesListToMimeHeaders` ignores values holding a line break, bounce attachments replace control characters of the Subject, `AttachmentFileNameIs` checks every file name of a part and attached messages, DLP applies the rules of the domain of the authenticated user to a null sender, Rspamd classification reads the last flag header, `ReverseEqualsEhloHeloHandler` calls the reverse DNS check, `DNSRBLHandler` queries IPv6 clients with reversed nibbles, `REQUIRETLS` is recorded whenever the session uses TLS.
- [FIX] `SubAddressing` resolves the `Post` right for the authenticated user; the drop list lower-cases addresses on write and query; `CanSendFrom` grants an alias domain address only when it reaches the user.
- [FIX] JMS mail queue: removal selector values are escaped and recipients are stored without ambiguity (a mail with an unparsable recipient is dequeued in error instead of being lost).
- [FIX] WebAdmin authentication applies whatever the method override and `Accept` header (requests carrying `X-HTTP-Method-Override` are rejected); `Disconnectors` also match the authenticated user; a JMAP WebSocket disconnect closes the socket.
- [FIX] Bounded cost on crafted input: `URIScanner`, `UnitParser`, `MessageContentExtractor`, `SearchUtil`, `MimeDescriptorImpl` embedded messages (64 levels), `SubjectsDto`, `FlowedMessageUtils`, `AddressFields`, the `References` header, `Inet6Network` (an address without prefix defaults to `/128`).
- [FIX] Blob export refuses user names that are not plain file names.
- [FIX] Search: blank message ids are ignored when guessing the thread; `MimeWalk` no longer skips a part with an unknown charset.
- [FIX] Quota: a move to another quota root checks the destination quota; user deletion and rename handle ACL entries without the `Lookup` right; the in-memory mailbox mapper keeps the stored ACL on rename; subscription events are only dispatched for visible mailboxes.
- [FIX] JMAP `Email/query`: a text search matches the content of attachments on every search index, and returns only the matching mails.
- [FIX] OpenSearch and JMAP searches: a `HEADER` search or an address search matches every word of the value (in order, in any part of the address, a full mailbox value included, without matching a domain that lacks a word), and a JMAP text search finds every word in any field, keeps the query string syntax and skips words without letter or digit.
- [FIX] `AESBlobStoreDAO`: reading a blob larger than `james.blob.aes.blob.max.size` now fails with an error instead of returning its first bytes as if complete, and a limit of 2G or more is parsed correctly.

#### Security

- [FIX] Mailbox rename: a caller who does not own a mailbox can no longer move it out of its owner's namespace (the `x` right allows renaming and deleting, not taking ownership). JMAP `Mailbox/set` refuses to move another user's shared mailbox under the caller's mailbox.
- [FIX] Mailet errors: the stack trace is no longer copied into the error message of the mail, hence no longer disclosed to senders in bounces.
- [FIX] ManageSieve responses no longer echo client input as quoted strings or literals.
- [FIX] Mailbox rights: removing or deleting messages requires the `e`/`t` rights (`mayRemoveItems` included), flags of `APPEND`, `COPY`, `MOVE` and added messages are filtered by the rights on the target mailbox, `LIST RETURN (STATUS)` and the owner quotas of `Mailbox/get` require the read right, and negative ACL entries are honoured when listing delegated mailboxes and accessible quota roots; a mailbox the user cannot look up is reported as not found.
- [FIX] `/private` mailbox annotations are no longer shared with the users a mailbox is shared with.
- [FIX] IMAP: the size of literals still needed is computed without overflow, and `STARTTLS` injection checks run once a line is complete (no quadratic cost).
- [FIX] JMAP: oversized requests are rejected while being read (`Content-Length` above `maxSizeRequest` before reading), the response of a Web Push server is no longer aggregated in memory, `PushSubscription` answers the same generic error for refused and unknown push hosts, and the URI tags of the server metrics are bounded.
- [FIX] WebAdmin: `X-HTTP-Method-Override` can no longer bypass authentication.
- [FIX] PROXY protocol: commands sent with the header are held until the connection checks pass.
- [FIX] Plain authentication requires TLS in the postgres app and the Spring IMAP processor, and POP3 `USER` follows the policy (neither announced nor accepted before `STLS`).
- [FIX] JMX password files are created readable by their owner only; the connector is not started when they cannot be created.
- [FIX] `scaling-pulsar-smtp` no longer ships a keystore and verifies the sender identity on every listener; `jpa-smtp-app` no longer bounces mail refused for local address or relay.
- [FIX] Delegation: the send on behalf restriction is hardened. Renaming the INBOX into a mailbox shared by another user, which a delegatee acting as the delegator could do, no longer carries the restriction away (only a rename across two sessions, a username change, moves it to the other account), and JMAP `VacationResponse/set` refuses the updates of a restricted delegatee, as vacation replies are sent as the delegator, without `Sender`.

#### Upgrades

- [UPGRADE] Postgres JDBC 42.7.14 (CVE-2026-54291), Pulsar client 4.0.14 with OpenTelemetry 1.68.0 (CVE-2026-118259, CVE-2026-45292), snappy 0.5 (CVE-2024-36124); the Spring JPA wiring uses commons-dbcp2.
- [UPGRADE] OpenSearch client: opensearch-java 3.11.0 with Apache HttpClient 5. The connection pool defaults (10 per route, 30 in total) are kept when `opensearch.max.connections*` are not set.

### TMail

#### Added

- ISSUE-3278 `QuotaStatesModule` refuses new messages in a mailbox whose Twake Quota pool or member is `exceeded`, with the current over quota errors. It consumes `com.twake.quota.pool.changed.v1` and `com.twake.quota.member.changed.v1` on the `quota` exchange and stores the latest states as read only annotations of the user INBOX and of the team mailbox root. It is configured by the `quotaStates.*` keys of `twp.properties`. See the Twake Workplace integration documentation.
- ISSUE-3257 SaaS: feature gating per user or per organization. Each key of the `ai` block of subscription messages (user and domain) set to `true` grants the feature `ai.<key>`, stored in a new `features` set column (see upgrade instructions): new features need no schema change. A user message whose `features` lack `ai` revokes them. A domain message revokes them the same way only when it carries `canUpgrade` or `isPaying`: one with neither and no `ai` (such as a DNS validation carrying `mail` limits) leaves the SaaS account untouched, a domain message without `features` keeps them, and a domain message carrying only `ai` features keeps its `canUpgrade` and `isPaying`. The `com.linagora.tmail.saas.filter.SaaSScribeEnabled` filter gates the AI bot on `ai.scribe` through `ai.jmap.capability.applyWhen`; `SaaSFeatureEnabled` is the base for gating on another feature. The `com.linagora.tmail.saas.filter.SaaSRagEnabled` filter gates RAG indexing on `ai.rag` through the `applyWhen` of the `RagListener`.
- Per domain DKIM signing: `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain, the key being generated by the server when omitted and refused above 4096 bits (in new columns of the `domains` table, see upgrade instructions, cleared when a SaaS domain is cancelled), and the `DomainDKIMSign` mailet signs an email if and only if its `From:` domain has one, optionally only once the DNS record publishes the key (`validateDNSValidityPriorSigning`).
- AI: `list_mailboxes` tool for `GET`/`POST /ai/v1/tools`, listing the user's mailboxes sorted by name with their id, name, JMAP role and email counts, so an assistant can find the mailbox ids that `list_emails` and `search_emails` take. It only reads, so it needs no confirmation.
- ISSUE-3047 `opensearch.mailbox.index.codec` (default `best_compression`) sets the codec of the mailbox index, whose stored fields hold the full text of every mail. It only applies to indices created afterwards.
- `tmail.keystore.max.keys.per.user` (default 10) caps the number of PGP public keys a user can store (#3140): `Keystore/set` rejects a new key beyond it, while re-uploading a stored key is still accepted.
- `AccountActivityListener` publishes each mail delivered into a personal mailbox (Spam and Trash excepted) as a `com.twake.mail.email.received.v1` CloudEvent on a RabbitMQ topic exchange (`activity` by default), for the Twake Workplace components tracking user activity. See the extra listeners documentation.
- `UnwrapTnef` mailet: Outlook "Rich Text" mails carry their attachments in a single `winmail.dat` (`application/ms-tnef`) that webmail and JMAP users cannot open. The mailet replaces it by regular attachments, one per embedded file, and optionally the RTF body as `message.rtf`. Signed or encrypted mails and unparsable TNEF are left untouched, as is the original part when a file cannot be extracted. Bounded by an output size limit and, unless `useTika` is set, by `maxRtfSize` (default 16M). With `useTika` (default `false`), parsing is delegated to the Tika server of `tika.properties`, out of the James JVM, within `tikaTimeout` (default 30s) per mail; `maxRtfSize` is then ignored, as Tika applies its own limit to RTF bodies (1 MB by default, see `byteArrayMaxOverride`) (#3255). Mails with more than `maxTnefParts` (default 20) TNEF parts are left untouched, with `useTika` set to `true` or `false` alike.
- `EmbedCalendarAttachments` mailet, for air-gapped deployments whose external recipients cannot reach the drive links of calendar invitations: it downloads the files that the `ATTACH` properties reference on allowed drive origins (`allowedUrls`, protected against SSRF) and attaches them to the outgoing mail, within size, concurrency and time limits. `extractorEngine` `tdrivePublicLink` resolves Twake Drive public links (`/public?sharecode=`) through the cozy-stack API (`allowedApiUrls`), downloading a directory as a zip archive.
- Team mailboxes: a read only `reader` role.
- ISSUE-3274 `MailUsageModule` reports the size usage of each user and team mailbox as `storage.usage.reported` on a RabbitMQ topic exchange (`quota` by default), for the Twake Workplace quota service, at most once per mailbox and node per window (1 minute by default), including after a folder deletion. A deleted team mailbox is reported with no usage. `POST /quota/usage?action=report` reports every mailbox, for a webadmin cron. See the Twake Workplace integration documentation.
- Team mailboxes: mail reception can be disabled, and stays enabled by default (no migration). A negative `Post` entry `-anyone p` on the team mailbox INBOX refuses every mail (`TmailLocalDelivery` sends them to `local-address-error`), and `-$remote@domain p` refuses unauthenticated senders upon `RCPT`.

#### Changes

- `RestrictiveCalDavCollect` with `alignmentMode` `none` or `sameDomain` only forwards a calendar `REQUEST` or `CANCEL`: esn-sabre 2.5.0.3 refuses it unless its `ORGANIZER` is its sender, and refuses an organizer takeover that the sender only claims.
- [ENHANCEMENT] SMTP `AUTH`: TMail follows the James default, `auth.requireSSL` is `true` when unset, for `PLAIN`, `LOGIN`, `XOAUTH2` and `OAUTHBEARER`. Clients authenticating in clear text need `auth.requireSSL=false` or STARTTLS. See the release instructions.
- [ENHANCEMENT] The default `mailetcontainer.xml` of the memory, distributed and postgres apps runs `TMailSubAdressing` before `TmailLocalDelivery`, so that mails to `team+folder@` land in that folder instead of the INBOX. Deployments with their own `mailetcontainer.xml` need to add it.
- [ENHANCEMENT] The shipped configurations set an SMTP `maxmessagesize` on every listener (it was `0`, unbounded) (#3164), and the sample configurations enable opportunistic STARTTLS for outgoing mail (the internal gateway hops of the migration proxy are unchanged).
- [ENHANCEMENT] The shipped `usersrepository.xml` of the memory, distributed and postgres apps hashes passwords with PBKDF2-SHA512 and an explicit iteration count (`PBKDF2-SHA512-210000-512`) instead of a single unsalted SHA-512 round (#3150). Existing digests keep their algorithm and still verify; they are upgraded on the next password change.
- [ENHANCEMENT] JMAP `Email/send` applies `maxSizeAttachmentsPerEmail` and a maximum of 256 attachments, answering `tooLarge`.
- [ENHANCEMENT] Team mailbox identities (and Twake Space ones) are provisioned with sort order 110, after the personal identities of the user, so that users without an LDAP identity no longer send as the team mailbox by default. The LDAP identity is provisioned on INBOX creation even when the user has other identities.
- [ENHANCEMENT] Contact autocomplete normalizes names to NFC and folds accents both ways: a decomposed (NFD) name is found by composed queries and the other way round (#3186).
- [ENHANCEMENT] Labels and JMAP settings are bounded, over WebAdmin and JMAP alike: a label `displayName` is not blank and at most 255 characters, its description at most 4096 characters, and JMAP settings are size-limited.
- [ENHANCEMENT] Username change: on a keyword collision, the label of the new user is kept instead of being replaced by the one of the old user, as rate limits already do.
- [ENHANCEMENT] ISSUE-3199 CalDAV client: events are looked up by UID with a single esn-sabre calendar home event query (`POST /calendars/{userId}/events`) instead of a PROPFIND followed by one `REPORT` per calendar. Requires esn-sabre 2.4.7.2 or later.
- [ENHANCEMENT] Upload from URL only accepts the `gzip` and `deflate` encodings: a response using another one (`zstd`, `br`), as `Content-Encoding` or `Transfer-Encoding`, is refused.
- [ENHANCEMENT] ISSUE-3274 The Twake Workplace extensions share one optional file, `twp.properties`: `space.*` for Twake Space, `mailUsage.*` for the mail usage reports, `quotaStates.*` for the quota states. `space.properties` is deprecated, and still read when `twp.properties` holds no `space.*` key.
- [REFACTORING] The `twake-space` Maven module is renamed `twake-extension` (artifact `twake-extension`, formerly `twake-space`), as it now hosts other Twake Workplace connectors. Java packages, configuration files (`space.properties`) and the Twake Space features are unchanged; only builds depending on the former artifact need to update it.

#### Fixes

- [FIX] ISSUE-3265 `AccountActivityListener` publishes on the RabbitMQ server of `twp.rabbitmq.uri` (`rabbitmq.properties`), shared with the other Twake Workplace components, and on the one of `rabbitmq.uri` only without it. When TMail had its own vhost, its `com.twake.mail.email.received.v1` events went to an `activity` exchange of that vhost that no Twake Workplace consumer reads: that exchange can be deleted.
- [FIX] ISSUE-3265 The TMail components talking to Twake Workplace over RabbitMQ (TWP settings, user deletion and SaaS subscription consumers, Twake Space extension, `AccountActivityListener`) share one connection, to the server of `twp.rabbitmq.uri`. **Configuration change**: `rabbitmq.uri` and `rabbitmq.management.uri` of `space.properties` are ignored, with a warning at startup: set `twp.rabbitmq.uri` and `twp.rabbitmq.management.uri` of `rabbitmq.properties` instead. Without them, the Twake Space extension uses the server of `rabbitmq.uri`.
- [FIX] Team mailboxes: a custom folder can no longer be moved into a member's personal folders, which made that member its owner and let them revoke the other members.
- [FIX] ISSUE-3018 Postgres app: Lucene search is refused at startup when a `rabbitmq.properties` is present (RabbitMQ or Redis event bus). The Lucene index is local to each node, so it is restricted to single-node deployments using the in-memory event bus. See the RabbitMQ configuration documentation.
- [FIX] Calendar: an event held only by a subscribed calendar the user does not attend (such as the copy a colleague received from Webex) no longer makes accepting fail with "The attendee is not found in the event"; the event is imported.
- [FIX] Calendar: an event with a `VTIMEZONE` holding an observance no longer overflows the stack (#3228).
- ISSUE-3033 Without `twp.rabbitmq.management.uri`, the TWP dead letter health checks use the host of `twp.rabbitmq.uri` (user information dropped) instead of calling TMail's RabbitMQ management API with the TWP credentials.
- [FIX] Migration proxy: the `/mailRepositories` WebAdmin routes are bound (#3122).
- [FIX] Team mailboxes WebAdmin: refusals on `extraSenders` routes no longer mention `extraAcl`; a name starting with `#` answers `400` instead of `500`; `DELETE .../mailboxes/{folder}` no longer deletes the system folders (INBOX, Sent...) and answers `400` for an invalid folder name; `PUT` refuses folder names starting with `#`.
- [FIX] Team mailbox vault restore (`POST /deletedMessages/teamMailbox/{address}?action=restore`) answers `400` when a body is supplied instead of silently restoring everything.
- [FIX] Team mailboxes: deleting one with nested folders no longer leaves its events retried and dead-lettered (degraded `/healthcheck`), and a dangling membership on a team folder whose root is gone no longer makes `GET /users/{u}/team-mailboxes` and `GET /users/{u}/identities` answer `500`.
- [FIX] Team mailboxes: a team's folders are the folders named after it, no longer every folder its address can see: deleting a team or changing its members no longer deletes or rewrites the ACL of another team's shared folder.
- [FIX] Team mailboxes: new folders no longer inherit the `Post`/`Lookup` rights of extra senders, and a deleted team mailbox's events subscribe no one.
- [FIX] `GET /domains/{domain}/tasks` lists the team mailbox vault restore and quota recomputation tasks.
- [FIX] `DELETE /domains/{domain}/contacts/{localPart}` answers `409` for the contact of an existing team mailbox, which used to vanish from the autocomplete.
- [FIX] `TMailSubAdressing`: an undecodable detail (such as `bad%`) delivers to the INBOX instead of failing the mail.
- [FIX] WebAdmin data tiering: `POST /users/{user}/data?tiering=...` answers `404` for an unknown user and `400` unless the tiering is strictly positive.
- [FIX] WebAdmin JMAP settings: a `null` value or body answers `400` instead of `500`, and error messages no longer show Java internals.
- [FIX] WebAdmin rate limits: only `-1` or an integer `>= 0` is accepted (`1.0`, `1e0`, negative values, strings and non-object bodies answer `400`), for users and domains, and error messages describe the field instead of the DTO class.
- [FIX] Postgres: `PublicAssetTotalSizeLimit` is enforced when creating a public asset, as for Cassandra and memory (#3138).
- [FIX] Postgres app: unknown local recipients are rejected at `RCPT` time (`TMailValidRcptHandler`), no longer producing backscatter bounces (#3141).
- [FIX] Encrypted mailbox: the encrypted projection (preview, bodies, attachment blobs) is deleted with the message (expunge, vault expiry, account deletion) (#3139).
- [FIX] Deleted message vault garbage collection purges the entries of every owner present in the vault, including team mailboxes and users removed by the delete-user-data task (#3157).
- [FIX] Secondary blob store: streamed blobs are buffered in heap up to 100 KiB instead of 100 MiB, so parallel uploads no longer exhaust the heap.
- [FIX] OpenSearch contacts: `delete(accountId, address)` works for long or mixed case addresses, so user data deletion, username change and queue removals no longer leave contacts behind.
- [FIX] Contact autocomplete RabbitMQ: the `ssl.*` settings and `useSsl` are applied to the `address.contact.*` connection; with an `amqps://` URI it used to trust any certificate.
- [FIX] JMAP `Email/send` runs James's submitted header field checks, refusing field names read as `From`/`Sender` by mime4j only (`invalidArguments`) and several `From`/`Sender` fields (`forbiddenFrom`) (#3189); blob based `textBody` and `htmlBody` stay resolvable under the attachment size budget.
- [FIX] Rate limiting: `SentRateLimiting` and `ReceivedRateLimiting` key their counters and per-user limits on the canonical user (authenticated user or address without `+detail`), so sub-addresses and aliases no longer bypass per-user limits (#3134).
- [FIX] DMARC report matchers bound the `dkim`/`spf` text accumulation and share the 50 MiB uncompressed budget across all ZIP entries (#3151).
- [FIX] `OBM` LDAP mailing lists with `mailAccess=REJECT` refuse the null sender (GHSA-vvvh-grmj-8xpv).
- [FIX] ISSUE-3275 SaaS: when an organization admin removes a member's own plan, the member's SaaS account is dropped with their storage quota and rate limits, instead of keeping the removed plan's paying status and features (`ai.*`) and no longer following the organization's later changes.

#### Security

- SMTP submission (ports 465 and 587): the shipped `smtpserver.xml` (memory, distributed, postgres sample, demo) sets `verifyIdentity` to `true`, so an authenticated user can no longer send with the `MAIL FROM` or `From:` of another local user; aliases and SMTP Auth Delegation still work. Port 25 uses `relaxed`, which checks authenticated sessions the same way. Deployments that copied the former `false` default should update their configuration.
- ISSUE-2940 Calendar `REPLY` mails: the organizer and attendee names, summary and location of the invitation are HTML-escaped in `text/html` template parts, so an external organizer can no longer inject markup.
- [FIX] `Email/send` and the calendar event reply send run the configured `send.validate.rcpt` and `send.extra.validations` before sending, as `EmailSubmissionSet` does, including the pending domain sending block of SaaS. `Email/send` reports the rejection in `notCreated`.
- [FIX] Migration proxy: the adapted backends' `smtpserver.xml` verify sender identities as the standard configuration does (`true` on submission ports, `relaxed` on 25 and on the public port 25 of the proxy) (GHSA-8pp8-pcgc-3277), and IMAP `LOGIN` and `AUTHENTICATE PLAIN` honour `plainAuthDisallowed` (GHSA-556m-g3gc-xmmr).
- [FIX] Calendar: inline `ATTACH` values are no longer decoded into temporary files, the custom timezone IDs a calendar registers are bounded, and recurrence expansion is hardened (#3126).
- [FIX] Sabre contacts: the vCards parsed by the contact consumer are bounded (#3128), and cards holding an `AGENT` property are refused (GHSA-5rq9-jf4r-568j), so a crafted card can no longer stall contact indexing and autocomplete updates.
- [FIX] `AiBot/Suggest`: the received email is sent to the LLM as delimited user content (`<email>` tags inside it are defused, nested tags included) instead of a system message, and `ai.jmap.capability.applyWhen` eligibility is enforced before any LLM call (`forbidden` otherwise) (#3152, #3149, #3167).
- [FIX] RAG: path delimiters are rejected in partition names and OpenRAG path segments are percent-encoded (#3153).
- [FIX] Templates provisioning: the source must be a Templates folder of an account of the target's domain, so a tenant administrator can no longer copy (or prune) any folder of another tenant's users.
- [FIX] `Team mailbox` names: `team-mailbox` and `team-mailbox-admin` are reserved (no account, team mailbox, alias or group can take them, case-insensitively), as they own or administer every team mailbox of the domain.
- [FIX] Twake Space: a space is never given a reserved role address (RFC 2142, CA/B Forum, system senders, team mailbox principals); a space named `Admin` gets `admin-2`.
- [FIX] `Filter/set`: a delegate can no longer create, change or remove a rule holding a `forwardTo` (`forbidden`).
- [FIX] Identity annotations under `/private/vendor/tmail/identities` are read-only over IMAP, so a sharee of the INBOX can no longer rewrite the signature, Reply-To and Bcc applied by the Thunderbird add-on.
- [FIX] `Email/send` refuses a header block holding a bare CR, where jakarta.mail and mime4j read different fields (#3232). Twake Space: `twake.space.deleted` only closes the spaces of the event's organization, and the team mailbox system accounts are never added to, changed or removed from the members of a space.
- [FIX] Upload from URL: the total decompressed size of a remote response is bounded, as `zstd` and `brotli` bodies used to be able to exhaust the heap (#3240). TNEF parsing memory is bounded too.
- [FIX] `SentRateLimiting` counts the null sender mails of an authenticated (SMTP or JMAP) user against that user; DSNs, vacation replies and bounces stay unlimited (#3241). The audited client address of the user mails search routes is never resolved through a host name lookup (#3241).
- [FIX] ISSUE-3238 `DmarcReportAnalyzer` and `I18NDSNBounce` bound the MIME nesting depth they walk (8 levels): a crafted mail could burn CPU and end in a `StackOverflowError` (#3239).

### Kept from before

- Per domain DKIM signing: `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain, the key being generated by the server when omitted (in new columns of the `domains` table, see upgrade instructions), and the `DomainDKIMSign` mailet signs an email if and only if its `From:` domain has one, optionally only once the DNS record publishes the key (`validateDNSValidityPriorSigning`).
- [FIX] `Email/send` and the calendar event reply send run the configured `send.validate.rcpt` and `send.extra.validations` before sending, as `EmailSubmission/set` does, including the pending domain sending block of SaaS. `Email/send` reports the rejection in `notCreated`.

### Kept from before

- ISSUE-3278 `QuotaStatesModule` refuses new messages in a mailbox whose Twake Quota pool or member is `exceeded`, with the current over quota errors. It consumes `com.twake.quota.pool.changed.v1` and `com.twake.quota.member.changed.v1` on the `quota` exchange and stores the latest states as read only annotations of the user INBOX and of the team mailbox root. See the Twake Workplace integration documentation.
- [ENHANCEMENT] ISSUE-3274 The Twake Workplace extensions share one optional file, `twp.properties`: `space.*` for Twake Space, `mailUsage.*` for the mail usage reports. `space.properties` is deprecated, and still read when `twp.properties` holds no `space.*` key.

## [1.0.24-rc2] - 2026-12-10

### James

#### Added

- JAMES-4235 Lucene as a search implementation for the Postgres app (the distributed apps refuse it), the default of the Postgres single node sample. The index is stored under `var/store/lucene`, or in the folder set by the `james.lucene.index.folder` JVM property.
- [ENHANCEMENT] IMAP `LIST` accepts several mailbox patterns (RFC 5258), `APPEND` and `REPLACE` accept the `UTF8` message data of RFC 6855 (Thunderbird with `UTF8=ACCEPT`), and `CONDSTORE` is advertised and enabled by default (it can still be listed in the disabled capabilities).
- [ENHANCEMENT] `ClamAVScan`: the optional `notScannedProcessor` sends a mail CLAMD could not scan (unreachable, or replying an error such as its size limit) to a processor, for instance to store it in a mail repository. None by default: such a mail keeps flowing, unmarked.
- JAMES-4185 A message of the deleted message vault can be read.
- [ENHANCEMENT] Delegation: the delegator can restrict a delegatee to sending on behalf (`sendAs`, stored as a negative `p` ACL entry on the delegator's INBOX). It is exposed by `Delegate/get`, `Delegate/set`, `DelegatedAccount/get` and the WebAdmin delegation routes, and advertised by `sendAsSupported` in the delegation capability. A restricted delegatee is named in the `Sender` header field, added when missing by `EmailSubmission/set` and by the `DelegatedSenderHook` SMTP hook (#3509).
- [ENHANCEMENT] SMTP: optional hook refusing mails over a `Received` header limit.
- JAMES-4256 Attribute and matcher for emails sent via WebAdmin (#3517).
- [ENHANCEMENT] Docker compose samples: configuration through a `.env` file (#3516).

#### Changes

- [ENHANCEMENT] SMTP `AUTH`: `auth.requireSSL` now defaults to `true`, as for IMAP and POP3, so `PLAIN` and `LOGIN` are no longer accepted nor announced over a clear-text connection when it is unset, and `XOAUTH2` and `OAUTHBEARER` follow the same default. `AUTH` is refused (`538 5.7.11`) on connections where it is not announced; the sample submission ports (465, 587) now announce it to every client. Replies carry enhanced status codes. See the release instructions.
- [ENHANCEMENT] SMTP, POP3 and ManageSieve close the connection after 3 authentication failures, as IMAP does.
- [ENHANCEMENT] POP3 `UIDL` unique-ids include the mailbox `UIDVALIDITY`, so they are no longer reused once the INBOX is recreated: clients leaving mail on the server may download their messages once more.
- [ENHANCEMENT] Sieve `vacation` only replies to messages whose headers name the user (`To`, `Cc`, `Bcc`, `Resent-*`, `:addresses` and the user's aliases) and sets the `From` header of the reply.
- [ENHANCEMENT] Local delivery: when a Sieve `fileinto` targets a folder that can never be created, the mail is delivered to the INBOX instead of failing the delivery.
- [ENHANCEMENT] IMAP: `PERMANENTFLAGS` lists only the flags the session may change, `BADCHARSET` lists each charset once by its canonical name, `SEARCH RETURN (SAVE)` alone returns no result, `MOVE` is refused in a mailbox selected read-only and sends `COPYUID` in an untagged `OK` before the `EXPUNGE` responses, and `HIGHESTMODSEQ` is never `0`.
- [ENHANCEMENT] Mailbox names containing control characters are refused.
- [ENHANCEMENT] Blob ids use the full SHA-256 by default; `james.blobid.entropy=128` keeps the shorter ids.
- [ENHANCEMENT] LDAP: the server host name of `ldaps` connections is verified (`verifyHostname`, `true` by default, can turn the check off). `trustAllCerts` and `verifyHostname=false` are reported by a warning at start.
- [ENHANCEMENT] Postgres: TLS is preferred by default, and a CA file can be configured.
- [ENHANCEMENT] Pulsar: the TLS host name of the broker and admin endpoints is verified (`tls.hostname.verification`, `true` by default), with `tls.trust.certs.file.path` for the trusted certificates.
- [ENHANCEMENT] Users repository: new SHA family digests are computed on the UTF-8 bytes of the password (algorithm suffixed `-utf8`, such as `SHA-512-utf8`; digests without the suffix still verify), and a password stored with an outdated algorithm is hashed again after a successful login. The sample configurations hash with PBKDF2-SHA512 and an explicit iteration count.
- [ENHANCEMENT] Sample configurations: `RemoteDelivery` uses opportunistic STARTTLS (without checking the certificate) when the receiving server offers it.
- [ENHANCEMENT] `POP3BeforeSMTPHandler` is deprecated.
- [ENHANCEMENT] Rate limiters count sub-addresses and case variants as one address.
- [ENHANCEMENT] `RemoteDelivery`: `REQUIRETLS` mail leaves only over an actual TLS session, to a server announcing `REQUIRETLS` (STARTTLS is attempted), and bounces otherwise; host names coming from MX records use the default port and are ignored when they are not host names; gateway credentials are used only with a gateway.
- [ENHANCEMENT] Spring app: STARTTLS is enabled on IMAP with a self-signed keystore generated at first start when none exists, and the JMX password is generated at start (in a file readable by its owner only) when the shipped one is the published template.
- [ENHANCEMENT] WebAdmin honours `cors.enable` (`cors.origin` is then required) and answers preflights with fixed allow-lists; request bodies are logged in DEBUG only.
- [ENHANCEMENT] JMAP: result references resolve to at most 10 MiB (`invalidResultReference` beyond), and `Core/echo` bounds the echoed arguments.
- [ENHANCEMENT] IMAP `LIST` bounds its patterns (1024 characters each, 32 patterns and 8 KiB per list), string literals are at most 8 KiB (including `SETMETADATA` values, refused with `BAD` before being read; an annotation size limit above 8 KiB is capped to it).
- [ENHANCEMENT] IMAP: literals are limited to 100 MiB by default.
- [ENHANCEMENT] SMTP and LMTP: the shipped configurations limit the message size to 50M.
- [ENHANCEMENT] ManageSieve and POP3: `PLAIN` and OAuth authentication require TLS when `auth.requireSSL` is not configured.
- [ENHANCEMENT] Rspamd and SpamAssassin listeners: learning messages added to the INBOX as ham is opt-in.
- [ENHANCEMENT] JMX: the connector does not start without credentials unless `jmx.authentication.disabled` is set.
- [ENHANCEMENT] WebAdmin: forwarded headers are only trusted from the configured proxies.
- [ENHANCEMENT] Sample configurations no longer ship a JWT public key: operators provide their own.
- [ENHANCEMENT] Mailbox: `anyone` and `authenticated` are only granted the `Post` right when cross-domain sharing is disallowed.
- [ENHANCEMENT] Sieve `vacation`: an alias of the user is accepted as the `:from` parameter.
- [ENHANCEMENT] IMAP: the selected mailbox and its ACL are kept in memory for the commands of the selected state (`selectedMailboxCacheTtl` in `imapserver.xml`, 60 seconds by default, `0` disables it); deleting, renaming or changing the ACL of the mailbox, from any session, invalidates it.

#### Fixes

- [FIX] JAMES-4240 Per-recipient headers are kept when recipients are rewritten.
- [FIX] JMAP `Email/set` validates the fine-grained rights needed to update flags more strictly.
- [FIX] JAMES-4236 JMAP `Mailbox/set` resolves creation references of updates and destroys with the creations of the same call and of earlier calls of the request, keeps per-item `invalidArguments` for unresolved ones, and creation references are only resolved where a method expects ids (a `createdIds` mapping no longer rewrites free text such as an email subject).
- [FIX] JMAP `/downloadAll` and `/download` cacheable responses carry `Vary: Authorization`.
- [FIX] STARTTLS: a refused `STARTTLS` no longer closes the connection on the next command (SMTP, POP3, ManageSieve, IMAP).
- [FIX] ManageSieve follows RFC 5804: `PUTSCRIPT` and `CHECKSCRIPT` literals are read by octet count, `NO` texts are quoted on a single line, `LOGOUT` is terminated by a CRLF, invalid escapes in quoted strings are rejected.
- [FIX] Sieve scripts: a refused `SETACTIVE` and a `PUTSCRIPT` over the active script keep it active.
- [FIX] SMTP: a refused second `MAIL` no longer discards the open transaction, unknown, duplicated or invalid `MAIL` parameters are rejected, an unsupported `RCPT` parameter answers `555 5.5.4`, duplicated recipients are merged instead of sending the mail to the error processor, the `HELO`/`EHLO` greeting no longer ends with a stray `)`.
- [FIX] `MailAddress` accepts the RFC 821 source route (`<@example.com:alice@domain>`) and ignores it.
- [FIX] POP3 `CAPA` no longer advertises `STLS` once TLS is active.
- [FIX] `AttachmentFileNameIs` and `PartHasContentType` match case-insensitively and walk `multipart/alternative`.
- [FIX] IMAP: pipelined commands no longer overtake queued ones; a literal of a rejected command is no longer executed as commands; every synchronizing literal of a command gets its continuation request; an unterminated quoted string is `BAD`; the `BYE` of the third failed authentication is sent before closing.
- [FIX] IMAP: `CLOSE` on a mailbox the user may not expunge answers `OK`, a refused `DELETE` of the selected mailbox keeps it selected, a client cancelling `AUTHENTICATE` is answered `BAD`, `MODIFIED` carries no number, `GETQUOTA` and `SETQUOTA` accept a quoted quota root.
- [FIX] IMAP: `FETCH` rejects zero part numbers and empty header lists, `BODY[]` without the `s` right leaves `\Seen` unset instead of failing, `BODY[HEADER.FIELDS]` and `ENVELOPE` support raw UTF-8 headers and no longer keep the RFC 5322 quoting of display names.
- [FIX] IMAP: `ID` fields without value, impossible `APPEND` date-times, flags that are not atoms, and an empty `STATUS` item list answer `BAD`.
- [FIX] IMAP: `LIST` and `LSUB` match `INBOX` case-insensitively and qualify another user with the session domain; a name whose first level is `INBOX` in another case is a child of INBOX; `RENAME` refuses a mailbox into its own sub-tree (INBOX excepted); `GETMETADATA` takes its options before the mailbox.
- [FIX] IMAP: `DELETE`, `GETMETADATA`, `SETMETADATA`, `COPY` and `MOVE` no longer reveal mailboxes the user has no `Lookup` right on; refusal texts of `GETACL`, `LISTRIGHTS` and `SETQUOTA` name the mailbox properly.
- [FIX] IMAP selection: `QRESYNC` `SELECT` reports the flag changes since the known mod-sequence, `UIDNEXT` is above every announced UID, `RECENT` no longer exceeds `EXISTS` after an expunge, `COPYUID` lists the UIDs actually copied, and a selection stops tracking a mailbox once the user loses its `Read` right.
- [FIX] Cassandra: the first UIDs allocated by `COPY` and `MOVE` in a new mailbox start at 1.
- [FIX] OpenSearch: an IMAP `TEXT` search also matches the headers, or at least the addresses, subject and `Message-ID` when `opensearch.indexHeaders=false`.
- [FIX] IMAP: `GETMETADATA` accepts `/private`, `/shared` and partial vendor entries (`DEPTH`) and `""` designates the server annotations; a TAB in a `LIST` pattern list is `BAD` instead of looping forever; `ENABLE` lists only the newly enabled extensions; `LISTRIGHTS` lists the always granted rights first; `GETQUOTA`/`GETQUOTAROOT` answer a single `QUOTA` response per root, also for a root without limits; undefined system flags (`\Bogus`) are refused with `BAD`, and stored keywords that are not atoms are no longer written; `QRESYNC` known sequence and UID sets are paired item by item; INBOX as first level of a name only folds the ASCII case.
- [FIX] IMAP: `COMPRESS` requires authentication, pipelined requests are bounded, and a `STARTTLS` followed by pipelined data or queued behind a `LOGIN` is refused.
- [FIX] IMAP framing: literals (spooled to a file or not, several per command, close to 2 GiB) and over-long lines are handled the same whatever the segmentation, lines are no longer scanned quadratically, and a line of `maxLineLength` octets is accepted when its CR and LF arrive apart.
- [FIX] IMAP: authentication failures are counted atomically and the connection is closed at the third one, and `AUTHENTICATE` handles one response per challenge.
- [FIX] Mailbox modification sequences: deleting messages (POP3 `DELE`, JMAP destroy and moves) and `MOVE` raise `HIGHESTMODSEQ` (before the expunge is notified), while a flags update changing nothing does not.
- [FIX] Mailbox: `COPY`/`MOVE` of a single range run entirely under the JVM locker (memory, JPA); a copy by message id is `\Recent` as a range copy and honours `james.mailbox.handleRecent`; `RENAME` creates the missing parents of the target.
- [FIX] ManageSieve `HAVESPACE` rejects an empty script name as `PUTSCRIPT` does.
- [FIX] MDN: an `Error` field ending with whitespace is no longer read as an extension field.
- [FIX] Mailbox export: a failed backup is no longer reported as completed with a truncated archive.
- [FIX] Quota: a zero limit gives a ratio of 0 (nothing used) or 1 instead of `NaN`/`Infinity`, which made the quota search listener dead-letter its events; `GET /quota/users` supports `offset + limit` above 10000.
- [FIX] WebAdmin answers `400` instead of `500` for a JSON `null` body, a body with trailing content or duplicated keys, an invalid DLP regex or missing DLP `rules`, an invalid identity `bcc`/`replyTo`, an out of range vacation date, an empty password at user creation, an invalid sender or recipients of `mail-transfer-service`, a mail repository without protocol, a reprocessing into an unknown queue or processor, a mailbox content clearing on an invalid name, a re-indexing with a non positive `messagesPerSecond` or an unknown `mode`, a mapping of a domain to itself, and a vault criterion with an unparsable or missing value or a non-boolean `hasAttachment`.
- [FIX] WebAdmin: identity routes and `reIndex` of an unknown user answer `404`, a Cassandra upgrade to an unplannable version answers `410`, and error messages of sieve quota, mail queues, tasks, DLP and mappings are readable and correctly typed.
- [FIX] Users: local parts holding invisible characters (soft hyphen, zero-width spaces, control characters) or misplaced dots (`..`, `.a`, `a.`, `a..b`) are refused at user creation; deleting a user removes its delegations; `Delegate/set` refuses delegating an account to its owner.
- [FIX] Recipient rewrite table: a group can no longer be its own member (`409`), and mapping sources without a domain part can be read back (`GET /mappings` no longer answers `400`).
- [FIX] `SMIMECheckSignature` selects the signer certificate named by the signer id, bounds the certification path searches, honours the revocation lists carried by the message and requires the signer certificate to match the sender (otherwise `Signer mismatch`); only well-formed signed messages are recognised as S/MIME signed.
- [FIX] OIDC: the JWKS key set is cached for 10 minutes instead of being fetched for each token.
- [FIX] Sender header checks: the domain of `Sender` must already be local before IDNA mapping, messages with several `From` or `Sender` fields, or header names that are not printable characters followed by `:`, are refused; sender identity refusals answer `550 5.7.1` (`554 5.5.4` for a missing `From`) instead of `503`.
- [FIX] SMTP: line endings are checked once the message size limit is exceeded, `SIZE` is counted as a long (a message over 2 GiB is no longer accepted), and the STARTTLS check is turned back on after `DATA`.
- [FIX] CrowdSec: the client address is checked once the PROXY header is read (SMTP, POP3, IMAP) before any command, decisions are queried by IP (`failClosed` optionally refuses the client on timeout), only a ban refuses a client, and the SMTP session of a banned client is closed; the POP3 check no longer sends an extra `+OK`.
- [FIX] `ClamAVScan`: a mail that could not be scanned is no longer marked clean; the documented `socketTimeout` is accepted.
- [FIX] `ICalendarParser`: inline `ATTACH` values are no longer decoded into temporary files, and the custom timezones of a mail share a bounded budget instead of emptying the ical4j zone ID pool.
- [FIX] Mailets: `AddDeliveredToHeader` replaces the `Delivered-To` fields already present, `UseHeaderRecipients` and `ServerTime` only keep local recipients unless the mail may relay, `Bounce`, `NotifySender` and `NotifyPostmaster` use postmaster as the default sender, `ToSenderFolder` no longer always logs an error, `StripAttachment` counts duplicated names, `MailAttributesListToMimeHeaders` ignores values holding a line break, bounce attachments replace control characters of the Subject, `AttachmentFileNameIs` checks every file name of a part and attached messages, DLP applies the rules of the domain of the authenticated user to a null sender, Rspamd classification reads the last flag header, `ReverseEqualsEhloHeloHandler` calls the reverse DNS check, `DNSRBLHandler` queries IPv6 clients with reversed nibbles, `REQUIRETLS` is recorded whenever the session uses TLS.
- [FIX] `SubAddressing` resolves the `Post` right for the authenticated user; the drop list lower-cases addresses on write and query; `CanSendFrom` grants an alias domain address only when it reaches the user.
- [FIX] JMS mail queue: removal selector values are escaped and recipients are stored without ambiguity (a mail with an unparsable recipient is dequeued in error instead of being lost).
- [FIX] WebAdmin authentication applies whatever the method override and `Accept` header (requests carrying `X-HTTP-Method-Override` are rejected); `Disconnectors` also match the authenticated user; a JMAP WebSocket disconnect closes the socket.
- [FIX] Bounded cost on crafted input: `URIScanner`, `UnitParser`, `MessageContentExtractor`, `SearchUtil`, `MimeDescriptorImpl` embedded messages (64 levels), `SubjectsDto`, `FlowedMessageUtils`, `AddressFields`, the `References` header, `Inet6Network` (an address without prefix defaults to `/128`).
- [FIX] Blob export refuses user names that are not plain file names.
- [FIX] Search: blank message ids are ignored when guessing the thread; `MimeWalk` no longer skips a part with an unknown charset.
- [FIX] Quota: a move to another quota root checks the destination quota; user deletion and rename handle ACL entries without the `Lookup` right; the in-memory mailbox mapper keeps the stored ACL on rename; subscription events are only dispatched for visible mailboxes.
- [FIX] Sieve `vacation`: `:days` only sets how long a sender is remembered, it no longer decides whether the action is active, so a script active for a long time keeps replying. Mails from one sender processed at once get a single reply.
- [FIX] Sieve: the `[SIEVE ERROR]` notification of a failing script is sent even when the original message has a malformed `Content-Disposition`.
- [FIX] MDN: a report holding a line that is not a field is refused instead of silently dropping that line and the following ones.
- [FIX] Mailbox rename: `RENAME "#user" ...` answers that the mailbox is not found instead of a generic `NO` with an error logged.
- [FIX] Search: a `Date` header holding an oversized number no longer fails `SENTBEFORE`, `SENTON` and `SENTSINCE` searches of its mailbox.
- [FIX] `AddFooter` leaves unchanged a mail whose multipart Jakarta Mail cannot parse, instead of sending it to the error processor.
- [FIX] Blob export of more than 2 GiB (for instance the deleted messages vault export of a large mailbox) no longer fails.
- [FIX] OpenSearch: indexed and searched text is normalized to NFC, so a search typed composed finds a mail written decomposed (`e` + U+0301) and the other way round.
- [FIX] Cassandra: a flags update retries only while it fails instead of running up to 1000 no-op iterations for each `STORE`, and the `FETCH` responses of an IMAP `STORE` keep the UID order without `message.write.strong.consistency.unsafe`.
- [FIX] IMAP: with a low `concurrentRequests`, a queued command is always dispatched when a slot frees up, instead of every command of the node waiting forever.
- [FIX] IMAP: changes received while unsolicited responses are written are reported in the next response (no lost `EXPUNGE`, `EXISTS` or `FLAGS`), no `EXPUNGE` follows the completion of `IDLE`, and a completed request no longer clears the heartbeat and the in-flight handle of the next one.
- [FIX] IMAP: non ASCII values (`GETMETADATA`, `ID`, `BODYSTRUCTURE`, `NAMESPACE`, `ACL`, `ENVELOPE`...) are written as literals holding their UTF-8 bytes instead of having their characters replaced by `?`.
- [FIX] The per IP connection limit also applies to the first simultaneous connections of an IP.
- [FIX] JMAP: closing a push connection while a push is being emitted no longer leaves it registered nor aborts the disconnection of the user's other connections; an `Identity/set` update no longer brings back an identity destroyed meanwhile.
- [FIX] RabbitMQ event bus: a key registration cancelled or failed during the bind no longer leaks its listener, and a key stays bound when a listener registers while the last one unbinds, so a node no longer misses the events of that key.
- [FIX] Task manager: a late progress update no longer reverts a completed or cancelled task to in progress.
- [FIX] Mail spooler: concurrent restarts no longer leave a consumer running, a restart before start or on a deactivated spooler does nothing, and the RabbitMQ consumers health check only monitors a running spooler and no longer restarts the event buses and task manager for queues it does not consume (`/healthcheck` no longer reports `RabbitMQConsumers` unhealthy at startup).
- [FIX] Mail queue: temporary files of mails and blob parts are released when a read or the spooler is cancelled or restarted (RabbitMQ dequeuer included), a mail is no longer disposed while still processed, and mails rejected by a stopping spooler are left to the broker for redelivery.
- [FIX] OIDC: a back-channel logout also drops a token whose validation was in flight.
- [FIX] User rename (Postgres): mailboxes only denying rights to the renamed user are migrated, the denial no longer staying on the old name.
- [FIX] IMAP: commands pipelined after `COMPRESS DEFLATE` are no longer run as plain text before its answer, a second `COMPRESS` is answered `NO` with the `COMPRESSIONACTIVE` response code, and a line handler (`IDLE` `DONE`) following a literal in its segment receives a single line.
- [FIX] IMAP METADATA: `MAXSIZE`, `LONGENTRIES` and the annotation size limit count UTF-8 octets, `GETMETADATA` no longer sends an empty `METADATA` response when `MAXSIZE` filters every entry, `SETMETADATA` refusals carry the `METADATA MAXSIZE` and `METADATA TOOMANY` response codes, a refused annotation update stores none of its entries, and the memory mailbox returns, at depth one, only the children of the key.
- [FIX] Protocols: the connection logging context holds the client IP without resolving its host name, and the per IP connection limit stops tracking an IP once its connections are closed.
- [FIX] JMAP download: a requested type made only of semicolons no longer fails, only a single media type known to be passive is rendered inline, and the file name in `Content-Disposition` is escaped and non ASCII names are encoded as RFC 8187 values.
- [FIX] JMAP `Mailbox/set`: creating with a `parentId` that is not a mailbox id answers `invalidProperties`, creating `inbox` in another case subscribes the created INBOX, and a blank name under a parent only fails that creation, not the whole call.
- [FIX] LMTP: message hooks can refuse a message (answering once per recipient), and `DATA` gets one reply per accepted `RCPT`, a repeated recipient included.
- [FIX] `URIRBLHandler` bounds the domains looked up and the content scanned for a whole message.
- [FIX] Submission: a bare CR in the header block is refused when checking `From` and `Sender` fields.
- [FIX] `RemoteDelivery`: MX hosts resolving to this server are skipped to avoid mail loops, a deeply nested MIME structure fails the 7bit conversion without an error holding a delivery slot, `REQUIRETLS` mail over SMTPS validates the certificate even when `mail.smtps.ssl.trust` trusts all hosts, and gateway credentials are only sent once STARTTLS succeeded when `startTls` is enabled.
- [FIX] `PerSenderRateLimit`: a mail without sender is rate limited as sent by its authenticated user.
- [FIX] Data: allowed `From` addresses exclude aliases whose delivery exceeds the mapping limit and no longer fail on a domain alias cycle or a chain reaching it; deleting the data of a user also removes the alias and address mappings pointing to it.
- [FIX] Users: a failed login takes as long for an unknown user as for a wrong password.
- [FIX] Postgres: listing the users of a domain containing an underscore no longer lists the users of similar domains.
- [FIX] `SubAddressing` never delivers into a Templates folder.
- [FIX] Sieve: a redirected copy carries its redirect history so that redirect loops stop, and control characters of the Subject used as attachment file name by `DSNBounce` and Sieve are replaced.
- [FIX] `SMIMECheckSignature`: a certificate declaring only unreadable addresses is a signer mismatch.
- [FIX] `IsInLDAPGroup` and `SenderIsInLDAPGroup` match every member of the group, and an LDAP outage while reading the members of a group is no longer cached as a partial group.
- [FIX] ManageSieve: idle connections are closed after `connectiontimeout`.
- [FIX] Mailbox restore: an unreadable backup fails the task and keeps the existing mailboxes.
- [FIX] S3 blob store: listing and batch deletion target the prefixed bucket like other operations.
- [FIX] Event bus: events larger than `event.bus.max.message.size` are split by UID batches instead of being refused by RabbitMQ, and a part failing to be published no longer prevents the following ones from being dead-lettered.
- [FIX] OpenSearch: `SearchSnippet` highlighting returns nothing when the user can read no mailbox, and only the requested messages.
- [FIX] JMAP: requests with large invalid capability lists, `createdIds` or `/set` maps are rejected in a time proportional to their size, and validation errors are serialized in a time proportional to their count with only the first ones reported.
- [FIX] `ICalendarParser`: the recurrence cost of timezones with several observances, and the recurrence periods walked by timezone rules (not only the occurrences emitted), are bounded.
- [FIX] Header values with a whitespace-only fold (RFC 5322 obs-FWS) are read again by `AutomaticallySentMailDetect` and the other callers of `RawField`.

#### Security

- [FIX] Mailbox rename: a caller who does not own a mailbox can no longer move it out of its owner's namespace (the `x` right allows renaming and deleting, not taking ownership). JMAP `Mailbox/set` refuses to move another user's shared mailbox under the caller's mailbox.
- [FIX] Mailet errors: the stack trace is no longer copied into the error message of the mail, hence no longer disclosed to senders in bounces.
- [FIX] ManageSieve responses no longer echo client input as quoted strings or literals.
- [FIX] Mailbox rights: removing or deleting messages requires the `e`/`t` rights (`mayRemoveItems` included), flags of `APPEND`, `COPY`, `MOVE` and added messages are filtered by the rights on the target mailbox, `LIST RETURN (STATUS)` and the owner quotas of `Mailbox/get` require the read right, and negative ACL entries are honoured when listing delegated mailboxes and accessible quota roots; a mailbox the user cannot look up is reported as not found.
- [FIX] `/private` mailbox annotations are no longer shared with the users a mailbox is shared with.
- [FIX] IMAP: the size of literals still needed is computed without overflow, and `STARTTLS` injection checks run once a line is complete (no quadratic cost).
- [FIX] JMAP: oversized requests are rejected while being read (`Content-Length` above `maxSizeRequest` before reading), the response of a Web Push server is no longer aggregated in memory, `PushSubscription` answers the same generic error for refused and unknown push hosts, and the URI tags of the server metrics are bounded.
- [FIX] WebAdmin: `X-HTTP-Method-Override` can no longer bypass authentication.
- [FIX] PROXY protocol: commands sent with the header are held until the connection checks pass.
- [FIX] Plain authentication requires TLS in the postgres app and the Spring IMAP processor, and POP3 `USER` follows the policy (neither announced nor accepted before `STLS`).
- [FIX] JMX password files are created readable by their owner only; the connector is not started when they cannot be created.
- [FIX] `scaling-pulsar-smtp` no longer ships a keystore and verifies the sender identity on every listener; `jpa-smtp-app` no longer bounces mail refused for local address or relay.
- [FIX] `RemoteDelivery`: `REQUIRETLS` mail checks the server identity and validates its certificate against the JVM trust store (or the configured socket factory) even with the opportunistic settings of the shipped configurations (RFC 8689), so it no longer goes to any server offering STARTTLS.
- [FIX] Bounded memory on crafted HTML and flowed text: JMAP previews only convert the first 16 KB of the HTML body, HTML to text conversion unwraps formatting elements while parsing, and `FlowedMessageUtils` no longer wraps lines whose quote prefix fills the width, which could exhaust the heap at delivery, indexing or rendering.
- [FIX] JMAP and IMAP: a delegated session can no longer change the rights of a mailbox, and JMAP `Mailbox/set` create validates rights like `sharedWith` updates do.
- [FIX] IMAP selection: a selection stops tracking a mailbox once the effective `Read` right is lost through `anyone`, `authenticated` or a negative entry.
- [FIX] `AmqpForwardAttribute` and RabbitMQ: an `amqps` URI validates the broker certificate (with the configured TLS validation) and defaults to port 5671.
- [FIX] JMX: the RMI registry refuses to rebind the connector entry and the connector listens on the configured address only.

#### Upgrades

- [UPGRADE] Postgres JDBC 42.7.14 (CVE-2026-54291), Pulsar client 4.0.14 with OpenTelemetry 1.68.0 (CVE-2026-118259, CVE-2026-45292), snappy 0.5 (CVE-2024-36124); the Spring JPA wiring uses commons-dbcp2.
- [UPGRADE] OpenSearch client: opensearch-java 3.11.0 with Apache HttpClient 5. The connection pool defaults (10 per route, 30 in total) are kept when `opensearch.max.connections*` are not set.
- [UPGRADE] MIME4J 0.8.16 and JSPF 1.0.6. MIME4J now keeps parentheses in field names (`From(x):` is no longer read as a `From` field, as Jakarta Mail does), skips the single space after the colon of a header, and encodes whitespace ending quoted-printable content.

### TMail

#### Added

- ISSUE-3278 `QuotaStatesModule` refuses new messages in a mailbox whose Twake Quota pool or member is `exceeded`, with the current over quota errors. It consumes `com.twake.quota.pool.changed.v1` and `com.twake.quota.member.changed.v1` on the `quota` exchange and stores the latest states as read only annotations of the user INBOX and of the team mailbox root. See the Twake Workplace integration documentation.
- ISSUE-3257 SaaS: feature gating per user or per organization. Each key of the `ai` block of subscription messages (user and domain) set to `true` grants the feature `ai.<key>`, stored in a new `features` set column (see upgrade instructions): new features need no schema change. A user message whose `features` lack `ai` revokes them. A domain message revokes them the same way only when it carries `canUpgrade` or `isPaying`: one with neither and no `ai` (such as a DNS validation carrying `mail` limits) leaves the SaaS account untouched, a domain message without `features` keeps them, and a domain message carrying only `ai` features keeps its `canUpgrade` and `isPaying`. The `com.linagora.tmail.saas.filter.SaaSScribeEnabled` filter gates the AI bot on `ai.scribe` through `ai.jmap.capability.applyWhen`; `SaaSFeatureEnabled` is the base for gating on another feature. The `com.linagora.tmail.saas.filter.SaaSRagEnabled` filter gates RAG indexing on `ai.rag` through the `applyWhen` of the `RagListener`.
- Per domain DKIM signing: `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain, the key being generated by the server when omitted and refused above 4096 bits (in new columns of the `domains` table, see upgrade instructions, cleared when a SaaS domain is cancelled), and the `DomainDKIMSign` mailet signs an email if and only if its `From:` domain has one, optionally only once the DNS record publishes the key (`validateDNSValidityPriorSigning`).
- AI: `list_mailboxes` tool for `GET`/`POST /ai/v1/tools`, listing the user's mailboxes sorted by name with their id, name, JMAP role and email counts, so an assistant can find the mailbox ids that `list_emails` and `search_emails` take. It only reads, so it needs no confirmation.
- ISSUE-3047 `opensearch.mailbox.index.codec` (default `best_compression`) sets the codec of the mailbox index, whose stored fields hold the full text of every mail. It only applies to indices created afterwards.
- `tmail.keystore.max.keys.per.user` (default 10) caps the number of PGP public keys a user can store (#3140): `Keystore/set` rejects a new key beyond it, while re-uploading a stored key is still accepted.
- `AccountActivityListener` publishes each mail delivered into a personal mailbox (Spam and Trash excepted) as a `com.twake.mail.email.received.v1` CloudEvent on a RabbitMQ topic exchange (`activity` by default), for the Twake Workplace components tracking user activity. See the extra listeners documentation.
- `UnwrapTnef` mailet: Outlook "Rich Text" mails carry their attachments in a single `winmail.dat` (`application/ms-tnef`) that webmail and JMAP users cannot open. The mailet replaces it by regular attachments, one per embedded file, and optionally the RTF body as `message.rtf`. Signed or encrypted mails and unparsable TNEF are left untouched, as is the original part when a file cannot be extracted. Bounded by an output size limit and, unless `useTika` is set, by `maxRtfSize` (default 16M). With `useTika` (default `false`), parsing is delegated to the Tika server of `tika.properties`, out of the James JVM, within `tikaTimeout` (default 30s) per mail; `maxRtfSize` is then ignored, as Tika applies its own limit to RTF bodies (1 MB by default, see `byteArrayMaxOverride`) (#3255). Mails with more than `maxTnefParts` (default 20) TNEF parts are left untouched, with `useTika` set to `true` or `false` alike.
- `EmbedCalendarAttachments` mailet, for air-gapped deployments whose external recipients cannot reach the drive links of calendar invitations: it downloads the files that the `ATTACH` properties reference on allowed drive origins (`allowedUrls`, protected against SSRF) and attaches them to the outgoing mail, within size, concurrency and time limits. `extractorEngine` `tdrivePublicLink` resolves Twake Drive public links (`/public?sharecode=`) through the cozy-stack API (`allowedApiUrls`), downloading a directory as a zip archive.
- Team mailboxes: a read only `reader` role.
- ISSUE-3274 `MailUsageModule` reports the size usage of each user and team mailbox as `storage.usage.reported` on a RabbitMQ topic exchange (`quota` by default), for the Twake Workplace quota service, at most once per mailbox and node per window (1 minute by default), including after a folder deletion. A deleted team mailbox is reported with no usage. `POST /quota/usage?action=report` reports every mailbox, for a webadmin cron. See the Twake Workplace integration documentation.
- Team mailboxes: mail reception can be disabled, and stays enabled by default (no migration). A negative `Post` entry `-anyone p` on the team mailbox INBOX refuses every mail (`TmailLocalDelivery` sends them to `local-address-error`), and `-$remote@domain p` refuses unauthenticated senders upon `RCPT`.
- ISSUE-3245 RAG: mails are indexed in the user's Twake Workplace partition. `openrag.partition.pattern` accepts a `{workspace}` placeholder, filled with the host of the URL held by an LDAP attribute of the user entry (`openrag.partition.workspace.ldap.attribute`, `twakeWorkspaceUrl` by default), as Twake Assistant searches the partition named after the host of the user's Twake Workplace instance. Deleting a mail removes its RAG document from the workspace and the fallback partitions (which holds mails indexed before the user got a workspace), and keeps it while another user sharing the partition still holds the message.
- ISSUE-3253 AI: the quota refusals of the AI gateway are handled. Before reading a mail, the label classifier asks the AI quota service (`POST /v1/admission`) for the admission of the recipient; a refused mail stays unclassified and the model is not called. The call is bounded by a timeout (500 ms by default).
- Delegation: the delegator can restrict a delegatee to sending on behalf. `Email/send` names a restricted delegatee in `Sender`, as the `DelegatedSenderHook` of James does over SMTP.

#### Changes

- `RestrictiveCalDavCollect` with `alignmentMode` `none` or `sameDomain` only forwards a calendar `REQUEST` or `CANCEL`: esn-sabre 2.5.0.3 refuses it unless its `ORGANIZER` is its sender, and refuses an organizer takeover that the sender only claims.
- [ENHANCEMENT] SMTP `AUTH`: TMail follows the James default, `auth.requireSSL` is `true` when unset, for `PLAIN`, `LOGIN`, `XOAUTH2` and `OAUTHBEARER`. Clients authenticating in clear text need `auth.requireSSL=false` or STARTTLS. See the release instructions.
- [ENHANCEMENT] The default `mailetcontainer.xml` of the memory, distributed and postgres apps runs `TMailSubAdressing` before `TmailLocalDelivery`, so that mails to `team+folder@` land in that folder instead of the INBOX. Deployments with their own `mailetcontainer.xml` need to add it.
- [ENHANCEMENT] The shipped configurations set an SMTP `maxmessagesize` on every listener (it was `0`, unbounded) (#3164), and the sample configurations enable opportunistic STARTTLS for outgoing mail (the internal gateway hops of the migration proxy are unchanged).
- [ENHANCEMENT] The shipped `usersrepository.xml` of the memory, distributed and postgres apps hashes passwords with PBKDF2-SHA512 and an explicit iteration count (`PBKDF2-SHA512-210000-512`) instead of a single unsalted SHA-512 round (#3150). Existing digests keep their algorithm and still verify; they are upgraded on the next password change.
- [ENHANCEMENT] JMAP `Email/send` applies `maxSizeAttachmentsPerEmail` and a maximum of 256 attachments, answering `tooLarge`.
- [ENHANCEMENT] Team mailbox identities (and Twake Space ones) are provisioned with sort order 110, after the personal identities of the user, so that users without an LDAP identity no longer send as the team mailbox by default. The LDAP identity is provisioned on INBOX creation even when the user has other identities.
- [ENHANCEMENT] Contact autocomplete normalizes names to NFC and folds accents both ways: a decomposed (NFD) name is found by composed queries and the other way round (#3186).
- [ENHANCEMENT] Labels and JMAP settings are bounded, over WebAdmin and JMAP alike: a label `displayName` is not blank and at most 255 characters, its description at most 4096 characters, and JMAP settings are size-limited.
- [ENHANCEMENT] Username change: on a keyword collision, the label of the new user is kept instead of being replaced by the one of the old user, as rate limits already do.
- [ENHANCEMENT] ISSUE-3199 CalDAV client: events are looked up by UID with a single esn-sabre calendar home event query (`POST /calendars/{userId}/events`) instead of a PROPFIND followed by one `REPORT` per calendar. Requires esn-sabre 2.4.7.2 or later.
- [ENHANCEMENT] Upload from URL only accepts the `gzip` and `deflate` encodings: a response using another one (`zstd`, `br`), as `Content-Encoding` or `Transfer-Encoding`, is refused.
- [ENHANCEMENT] ISSUE-3274 The Twake Workplace extensions share one optional file, `twp.properties`: `space.*` for Twake Space, `mailUsage.*` for the mail usage reports. `space.properties` is deprecated, and still read when `twp.properties` holds no `space.*` key.
- [REFACTORING] The `twake-space` Maven module is renamed `twake-extension` (artifact `twake-extension`, formerly `twake-space`), as it now hosts other Twake Workplace connectors. Java packages, configuration files (`space.properties`) and the Twake Space features are unchanged; only builds depending on the former artifact need to update it.
- [ENHANCEMENT] Migration proxy: the mail queue and the blob store are persistent (#3243), as in the Postgres Twake Mail app: the embedded ActiveMQ mail queue for a single proxy, the RabbitMQ one when `rabbitmq.properties` is present, and a blob store chosen by `blob.properties` (it was in memory, so the Postgres mail repositories lost the content of their mails on restart).
- [ENHANCEMENT] ISSUE-3247 AI: every model call names the user it is counted against, for the per-user quotas of the deployment's LiteLLM gateway (body field `user` and header `x-litellm-customer-id`: `email:<address>`), and the kind of call (headers `x-ai-call-kind` and `x-ai-call-initiator`: mail classifier (system), reply suggestion, scribe and bot (user)) (#3248).

#### Fixes

- [FIX] ISSUE-3265 `AccountActivityListener` publishes on the RabbitMQ server of `twp.rabbitmq.uri` (`rabbitmq.properties`), shared with the other Twake Workplace components, and on the one of `rabbitmq.uri` only without it. When TMail had its own vhost, its `com.twake.mail.email.received.v1` events went to an `activity` exchange of that vhost that no Twake Workplace consumer reads: that exchange can be deleted.
- [FIX] ISSUE-3265 The TMail components talking to Twake Workplace over RabbitMQ (TWP settings, user deletion and SaaS subscription consumers, Twake Space extension, `AccountActivityListener`) share one connection, to the server of `twp.rabbitmq.uri`. **Configuration change**: `rabbitmq.uri` and `rabbitmq.management.uri` of `space.properties` are ignored, with a warning at startup: set `twp.rabbitmq.uri` and `twp.rabbitmq.management.uri` of `rabbitmq.properties` instead. Without them, the Twake Space extension uses the server of `rabbitmq.uri`.
- [FIX] Team mailboxes: a custom folder can no longer be moved into a member's personal folders, which made that member its owner and let them revoke the other members.
- [FIX] ISSUE-3018 Postgres app: Lucene search is refused at startup when a `rabbitmq.properties` is present (RabbitMQ or Redis event bus). The Lucene index is local to each node, so it is restricted to single-node deployments using the in-memory event bus. See the RabbitMQ configuration documentation.
- [FIX] Calendar: an event held only by a subscribed calendar the user does not attend (such as the copy a colleague received from Webex) no longer makes accepting fail with "The attendee is not found in the event"; the event is imported.
- [FIX] Calendar: an event with a `VTIMEZONE` holding an observance no longer overflows the stack (#3228).
- ISSUE-3033 Without `twp.rabbitmq.management.uri`, the TWP dead letter health checks use the host of `twp.rabbitmq.uri` (user information dropped) instead of calling TMail's RabbitMQ management API with the TWP credentials.
- [FIX] Migration proxy: the `/mailRepositories` WebAdmin routes are bound (#3122).
- [FIX] Team mailboxes WebAdmin: refusals on `extraSenders` routes no longer mention `extraAcl`; a name starting with `#` answers `400` instead of `500`; `DELETE .../mailboxes/{folder}` no longer deletes the system folders (INBOX, Sent...) and answers `400` for an invalid folder name; `PUT` refuses folder names starting with `#`.
- [FIX] Team mailbox vault restore (`POST /deletedMessages/teamMailbox/{address}?action=restore`) answers `400` when a body is supplied instead of silently restoring everything.
- [FIX] Team mailboxes: deleting one with nested folders no longer leaves its events retried and dead-lettered (degraded `/healthcheck`), and a dangling membership on a team folder whose root is gone no longer makes `GET /users/{u}/team-mailboxes` and `GET /users/{u}/identities` answer `500`.
- [FIX] Team mailboxes: a team's folders are the folders named after it, no longer every folder its address can see: deleting a team or changing its members no longer deletes or rewrites the ACL of another team's shared folder.
- [FIX] Team mailboxes: new folders no longer inherit the `Post`/`Lookup` rights of extra senders, and a deleted team mailbox's events subscribe no one.
- [FIX] `GET /domains/{domain}/tasks` lists the team mailbox vault restore and quota recomputation tasks.
- [FIX] `DELETE /domains/{domain}/contacts/{localPart}` answers `409` for the contact of an existing team mailbox, which used to vanish from the autocomplete.
- [FIX] `TMailSubAdressing`: an undecodable detail (such as `bad%`) delivers to the INBOX instead of failing the mail.
- [FIX] WebAdmin data tiering: `POST /users/{user}/data?tiering=...` answers `404` for an unknown user and `400` unless the tiering is strictly positive.
- [FIX] WebAdmin JMAP settings: a `null` value or body answers `400` instead of `500`, and error messages no longer show Java internals.
- [FIX] WebAdmin rate limits: only `-1` or an integer `>= 0` is accepted (`1.0`, `1e0`, negative values, strings and non-object bodies answer `400`), for users and domains, and error messages describe the field instead of the DTO class.
- [FIX] Postgres: `PublicAssetTotalSizeLimit` is enforced when creating a public asset, as for Cassandra and memory (#3138).
- [FIX] Postgres app: unknown local recipients are rejected at `RCPT` time (`TMailValidRcptHandler`), no longer producing backscatter bounces (#3141).
- [FIX] Encrypted mailbox: the encrypted projection (preview, bodies, attachment blobs) is deleted with the message (expunge, vault expiry, account deletion) (#3139).
- [FIX] Deleted message vault garbage collection purges the entries of every owner present in the vault, including team mailboxes and users removed by the delete-user-data task (#3157).
- [FIX] Secondary blob store: streamed blobs are buffered in heap up to 100 KiB instead of 100 MiB, so parallel uploads no longer exhaust the heap.
- [FIX] OpenSearch contacts: `delete(accountId, address)` works for long or mixed case addresses, so user data deletion, username change and queue removals no longer leave contacts behind.
- [FIX] Contact autocomplete RabbitMQ: the `ssl.*` settings and `useSsl` are applied to the `address.contact.*` connection; with an `amqps://` URI it used to trust any certificate.
- [FIX] JMAP `Email/send` runs James's submitted header field checks, refusing field names read as `From`/`Sender` by mime4j only (`invalidArguments`) and several `From`/`Sender` fields (`forbiddenFrom`) (#3189); blob based `textBody` and `htmlBody` stay resolvable under the attachment size budget.
- [FIX] Rate limiting: `SentRateLimiting` and `ReceivedRateLimiting` key their counters and per-user limits on the canonical user (authenticated user or address without `+detail`), so sub-addresses and aliases no longer bypass per-user limits (#3134).
- [FIX] DMARC report matchers bound the `dkim`/`spf` text accumulation and share the 50 MiB uncompressed budget across all ZIP entries (#3151).
- [FIX] `OBM` LDAP mailing lists with `mailAccess=REJECT` refuse the null sender (GHSA-vvvh-grmj-8xpv).
- [FIX] IMAP: administrators keep changing mailbox rights from delegated sessions.
- [FIX] JMAP `Email/send` limits its creations and accumulates its deserialization errors.
- [FIX] `TMailSubAdressing` no longer targets the Templates folder of a team mailbox.
- [FIX] Event bus: events larger than `event.bus.max.message.size` are split, and dead letters are kept when a redelivery fails.
- [FIX] `LDAPMailingList` reads the member attribute case insensitively.
- [FIX] SaaS: `IsPaying` accounts null sender mails to the authenticated user.
- [FIX] Calendar: a recurrence rule whose `INTERVAL` overflows the ical4j multiplier (such as `FREQ=SECONDLY;INTERVAL=1073741824`, which looped forever) is refused when bounding the cost of a timezone and when looking up an occurrence of a series; the cost of timezone rules is charged as ical4j walks them, up to `UNTIL` and on each walk, so rules that ended long ago no longer use up the budget of legitimate calendars.
- [FIX] Team mailboxes: users whose rights on a team folder are revoked are unsubscribed from it.

#### Security

- SMTP submission (ports 465 and 587): the shipped `smtpserver.xml` (memory, distributed, postgres sample, demo) sets `verifyIdentity` to `true`, so an authenticated user can no longer send with the `MAIL FROM` or `From:` of another local user; aliases and SMTP Auth Delegation still work. Port 25 uses `relaxed`, which checks authenticated sessions the same way. Deployments that copied the former `false` default should update their configuration.
- ISSUE-2940 Calendar `REPLY` mails: the organizer and attendee names, summary and location of the invitation are HTML-escaped in `text/html` template parts, so an external organizer can no longer inject markup.
- [FIX] `Email/send` and the calendar event reply send run the configured `send.validate.rcpt` and `send.extra.validations` before sending, as `EmailSubmissionSet` does, including the pending domain sending block of SaaS. `Email/send` reports the rejection in `notCreated`.
- [FIX] Migration proxy: the adapted backends' `smtpserver.xml` verify sender identities as the standard configuration does (`true` on submission ports, `relaxed` on 25 and on the public port 25 of the proxy) (GHSA-8pp8-pcgc-3277), and IMAP `LOGIN` and `AUTHENTICATE PLAIN` honour `plainAuthDisallowed` (GHSA-556m-g3gc-xmmr).
- [FIX] Calendar: inline `ATTACH` values are no longer decoded into temporary files, the custom timezone IDs a calendar registers are bounded, and recurrence expansion is hardened (#3126).
- [FIX] Sabre contacts: the vCards parsed by the contact consumer are bounded (#3128), and cards holding an `AGENT` property are refused (GHSA-5rq9-jf4r-568j), so a crafted card can no longer stall contact indexing and autocomplete updates.
- [FIX] `AiBot/Suggest`: the received email is sent to the LLM as delimited user content (`<email>` tags inside it are defused, nested tags included) instead of a system message, and `ai.jmap.capability.applyWhen` eligibility is enforced before any LLM call (`forbidden` otherwise) (#3152, #3149, #3167).
- [FIX] RAG: path delimiters are rejected in partition names and OpenRAG path segments are percent-encoded (#3153).
- [FIX] Templates provisioning: the source must be a Templates folder of an account of the target's domain, so a tenant administrator can no longer copy (or prune) any folder of another tenant's users.
- [FIX] `Team mailbox` names: `team-mailbox` and `team-mailbox-admin` are reserved (no account, team mailbox, alias or group can take them, case-insensitively), as they own or administer every team mailbox of the domain.
- [FIX] Twake Space: a space is never given a reserved role address (RFC 2142, CA/B Forum, system senders, team mailbox principals); a space named `Admin` gets `admin-2`.
- [FIX] `Filter/set`: a delegate can no longer create, change or remove a rule holding a `forwardTo` (`forbidden`).
- [FIX] Identity annotations under `/private/vendor/tmail/identities` are read-only over IMAP, so a sharee of the INBOX can no longer rewrite the signature, Reply-To and Bcc applied by the Thunderbird add-on.
- [FIX] `Email/send` refuses a header block holding a bare CR, where jakarta.mail and mime4j read different fields (#3232). Twake Space: `twake.space.deleted` only closes the spaces of the event's organization, and the team mailbox system accounts are never added to, changed or removed from the members of a space.
- [FIX] Upload from URL: the total decompressed size of a remote response is bounded, as `zstd` and `brotli` bodies used to be able to exhaust the heap (#3240). TNEF parsing memory is bounded too.
- [FIX] `SentRateLimiting` counts the null sender mails of an authenticated (SMTP or JMAP) user against that user; DSNs, vacation replies and bounces stay unlimited (#3241). The audited client address of the user mails search routes is never resolved through a host name lookup (#3241).
- [FIX] ISSUE-3238 `DmarcReportAnalyzer` and `I18NDSNBounce` bound the MIME nesting depth they walk (8 levels): a crafted mail could burn CPU and end in a `StackOverflowError` (#3239).
- [FIX] `TeamMailboxMember/set` only accepts the account owner: a delegated session could add itself (or others) as manager of the delegator's team mailboxes, gaining access that outlives the delegation (#3266).

### Kept from before

- Per domain DKIM signing: `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain, the key being generated by the server when omitted (in new columns of the `domains` table, see upgrade instructions), and the `DomainDKIMSign` mailet signs an email if and only if its `From:` domain has one, optionally only once the DNS record publishes the key (`validateDNSValidityPriorSigning`).
- [FIX] `Email/send` and the calendar event reply send run the configured `send.validate.rcpt` and `send.extra.validations` before sending, as `EmailSubmission/set` does, including the pending domain sending block of SaaS. `Email/send` reports the rejection in `notCreated`.

## [1.0.24-rc1] - 2026-12-02

### James

#### Added

- JAMES-4235 Lucene as a search implementation for the Postgres app (the distributed apps refuse it), the default of the Postgres single node sample. The index is stored under `var/store/lucene`, or in the folder set by the `james.lucene.index.folder` JVM property.
- [ENHANCEMENT] IMAP `LIST` accepts several mailbox patterns (RFC 5258), `APPEND` and `REPLACE` accept the `UTF8` message data of RFC 6855 (Thunderbird with `UTF8=ACCEPT`), and `CONDSTORE` is advertised and enabled by default (it can still be listed in the disabled capabilities).
- [ENHANCEMENT] `ClamAVScan`: the optional `notScannedProcessor` sends a mail CLAMD could not scan (unreachable, or replying an error such as its size limit) to a processor, for instance to store it in a mail repository. None by default: such a mail keeps flowing, unmarked.

#### Changes

- [ENHANCEMENT] SMTP `AUTH`: `auth.requireSSL` now defaults to `true`, as for IMAP and POP3, so `PLAIN` and `LOGIN` are no longer accepted nor announced over a clear-text connection when it is unset, and `XOAUTH2` and `OAUTHBEARER` follow the same default. `AUTH` is refused (`538 5.7.11`) on connections where it is not announced; the sample submission ports (465, 587) now announce it to every client. Replies carry enhanced status codes. See the release instructions.
- [ENHANCEMENT] SMTP, POP3 and ManageSieve close the connection after 3 authentication failures, as IMAP does.
- [ENHANCEMENT] POP3 `UIDL` unique-ids include the mailbox `UIDVALIDITY`, so they are no longer reused once the INBOX is recreated: clients leaving mail on the server may download their messages once more.
- [ENHANCEMENT] Sieve `vacation` only replies to messages whose headers name the user (`To`, `Cc`, `Bcc`, `Resent-*`, `:addresses` and the user's aliases) and sets the `From` header of the reply.
- [ENHANCEMENT] Local delivery: when a Sieve `fileinto` targets a folder that can never be created, the mail is delivered to the INBOX instead of failing the delivery.
- [ENHANCEMENT] IMAP: `PERMANENTFLAGS` lists only the flags the session may change, `BADCHARSET` lists each charset once by its canonical name, `SEARCH RETURN (SAVE)` alone returns no result, `MOVE` is refused in a mailbox selected read-only and sends `COPYUID` in an untagged `OK` before the `EXPUNGE` responses, and `HIGHESTMODSEQ` is never `0`.
- [ENHANCEMENT] Mailbox names containing control characters are refused.
- [ENHANCEMENT] Blob ids use the full SHA-256 by default; `james.blobid.entropy=128` keeps the shorter ids.
- [ENHANCEMENT] LDAP: the server host name of `ldaps` connections is verified (`verifyHostname`, `true` by default, can turn the check off). `trustAllCerts` and `verifyHostname=false` are reported by a warning at start.
- [ENHANCEMENT] Postgres: TLS is preferred by default, and a CA file can be configured.
- [ENHANCEMENT] Pulsar: the TLS host name of the broker and admin endpoints is verified (`tls.hostname.verification`, `true` by default), with `tls.trust.certs.file.path` for the trusted certificates.
- [ENHANCEMENT] Users repository: new SHA family digests are computed on the UTF-8 bytes of the password (algorithm suffixed `-utf8`, such as `SHA-512-utf8`; digests without the suffix still verify), and a password stored with an outdated algorithm is hashed again after a successful login. The sample configurations hash with PBKDF2-SHA512 and an explicit iteration count.
- [ENHANCEMENT] Sample configurations: `RemoteDelivery` uses opportunistic STARTTLS (without checking the certificate) when the receiving server offers it.
- [ENHANCEMENT] `POP3BeforeSMTPHandler` is deprecated.
- [ENHANCEMENT] Rate limiters count sub-addresses and case variants as one address.
- [ENHANCEMENT] `RemoteDelivery`: `REQUIRETLS` mail leaves only over an actual TLS session, to a server announcing `REQUIRETLS` (STARTTLS is attempted), and bounces otherwise; host names coming from MX records use the default port and are ignored when they are not host names; gateway credentials are used only with a gateway.
- [ENHANCEMENT] Spring app: STARTTLS is enabled on IMAP with a self-signed keystore generated at first start when none exists, and the JMX password is generated at start (in a file readable by its owner only) when the shipped one is the published template.
- [ENHANCEMENT] WebAdmin honours `cors.enable` (`cors.origin` is then required) and answers preflights with fixed allow-lists; request bodies are logged in DEBUG only.
- [ENHANCEMENT] JMAP: result references resolve to at most 10 MiB (`invalidResultReference` beyond), and `Core/echo` bounds the echoed arguments.
- [ENHANCEMENT] IMAP `LIST` bounds its patterns (1024 characters each, 32 patterns and 8 KiB per list), string literals are at most 8 KiB (including `SETMETADATA` values, refused with `BAD` before being read; an annotation size limit above 8 KiB is capped to it).
- [ENHANCEMENT] JMAP `Email/set` applies `maxSizeAttachmentsPerEmail` and a maximum attachment count (`max.attachments.per.mail`, 256 by default) when creating an email, answering `tooLarge`.
- [ENHANCEMENT] IMAP: the selected mailbox and its ACL are kept in memory for the commands of the selected state (`selectedMailboxCacheTtl` in `imapserver.xml`, 60 seconds by default, `0` disables it); deleting, renaming or changing the ACL of the mailbox, from any session, invalidates it.
- [ENHANCEMENT] Sieve `vacation`: an alias of the user is accepted as the `:from` parameter.

#### Fixes

- [FIX] JAMES-4240 Per-recipient headers are kept when recipients are rewritten.
- [FIX] JMAP `Email/set` validates the fine-grained rights needed to update flags more strictly.
- [FIX] JAMES-4236 JMAP `Mailbox/set` resolves creation references of updates and destroys with the creations of the same call and of earlier calls of the request, keeps per-item `invalidArguments` for unresolved ones, and creation references are only resolved where a method expects ids (a `createdIds` mapping no longer rewrites free text such as an email subject).
- [FIX] JMAP `/downloadAll` and `/download` cacheable responses carry `Vary: Authorization`.
- [FIX] STARTTLS: a refused `STARTTLS` no longer closes the connection on the next command (SMTP, POP3, ManageSieve, IMAP).
- [FIX] ManageSieve follows RFC 5804: `PUTSCRIPT` and `CHECKSCRIPT` literals are read by octet count, `NO` texts are quoted on a single line, `LOGOUT` is terminated by a CRLF, invalid escapes in quoted strings are rejected.
- [FIX] Sieve scripts: a refused `SETACTIVE` and a `PUTSCRIPT` over the active script keep it active.
- [FIX] SMTP: a refused second `MAIL` no longer discards the open transaction, unknown, duplicated or invalid `MAIL` parameters are rejected, an unsupported `RCPT` parameter answers `555 5.5.4`, duplicated recipients are merged instead of sending the mail to the error processor, the `HELO`/`EHLO` greeting no longer ends with a stray `)`.
- [FIX] `MailAddress` accepts the RFC 821 source route (`<@example.com:alice@domain>`) and ignores it.
- [FIX] POP3 `CAPA` no longer advertises `STLS` once TLS is active.
- [FIX] `AttachmentFileNameIs` and `PartHasContentType` match case-insensitively and walk `multipart/alternative`.
- [FIX] IMAP: pipelined commands no longer overtake queued ones; a literal of a rejected command is no longer executed as commands; every synchronizing literal of a command gets its continuation request; an unterminated quoted string is `BAD`; the `BYE` of the third failed authentication is sent before closing.
- [FIX] IMAP: `CLOSE` on a mailbox the user may not expunge answers `OK`, a refused `DELETE` of the selected mailbox keeps it selected, a client cancelling `AUTHENTICATE` is answered `BAD`, `MODIFIED` carries no number, `GETQUOTA` and `SETQUOTA` accept a quoted quota root.
- [FIX] IMAP: `FETCH` rejects zero part numbers and empty header lists, `BODY[]` without the `s` right leaves `\Seen` unset instead of failing, `BODY[HEADER.FIELDS]` and `ENVELOPE` support raw UTF-8 headers and no longer keep the RFC 5322 quoting of display names.
- [FIX] IMAP: `ID` fields without value, impossible `APPEND` date-times, flags that are not atoms, and an empty `STATUS` item list answer `BAD`.
- [FIX] IMAP: `LIST` and `LSUB` match `INBOX` case-insensitively and qualify another user with the session domain; a name whose first level is `INBOX` in another case is a child of INBOX; `RENAME` refuses a mailbox into its own sub-tree (INBOX excepted); `GETMETADATA` takes its options before the mailbox.
- [FIX] IMAP: `DELETE`, `GETMETADATA`, `SETMETADATA`, `COPY` and `MOVE` no longer reveal mailboxes the user has no `Lookup` right on; refusal texts of `GETACL`, `LISTRIGHTS` and `SETQUOTA` name the mailbox properly.
- [FIX] IMAP selection: `QRESYNC` `SELECT` reports the flag changes since the known mod-sequence, `UIDNEXT` is above every announced UID, `RECENT` no longer exceeds `EXISTS` after an expunge, `COPYUID` lists the UIDs actually copied, and a selection stops tracking a mailbox once the user loses its `Read` right.
- [FIX] Cassandra: the first UIDs allocated by `COPY` and `MOVE` in a new mailbox start at 1.
- [FIX] OpenSearch: an IMAP `TEXT` search also matches the headers, or at least the addresses, subject and `Message-ID` when `opensearch.indexHeaders=false`.
- [FIX] IMAP: `GETMETADATA` accepts `/private`, `/shared` and partial vendor entries (`DEPTH`) and `""` designates the server annotations; a TAB in a `LIST` pattern list is `BAD` instead of looping forever; `ENABLE` lists only the newly enabled extensions; `LISTRIGHTS` lists the always granted rights first; `GETQUOTA`/`GETQUOTAROOT` answer a single `QUOTA` response per root, also for a root without limits; undefined system flags (`\Bogus`) are refused with `BAD`, and stored keywords that are not atoms are no longer written; `QRESYNC` known sequence and UID sets are paired item by item; INBOX as first level of a name only folds the ASCII case.
- [FIX] IMAP: `COMPRESS` requires authentication, pipelined requests are bounded, and a `STARTTLS` followed by pipelined data or queued behind a `LOGIN` is refused.
- [FIX] IMAP framing: literals (spooled to a file or not, several per command, close to 2 GiB) and over-long lines are handled the same whatever the segmentation, lines are no longer scanned quadratically, and a line of `maxLineLength` octets is accepted when its CR and LF arrive apart.
- [FIX] IMAP: authentication failures are counted atomically and the connection is closed at the third one, and `AUTHENTICATE` handles one response per challenge.
- [FIX] Mailbox modification sequences: deleting messages (POP3 `DELE`, JMAP destroy and moves) and `MOVE` raise `HIGHESTMODSEQ` (before the expunge is notified), while a flags update changing nothing does not.
- [FIX] Mailbox: `COPY`/`MOVE` of a single range run entirely under the JVM locker (memory, JPA); a copy by message id is `\Recent` as a range copy and honours `james.mailbox.handleRecent`; `RENAME` creates the missing parents of the target.
- [FIX] ManageSieve `HAVESPACE` rejects an empty script name as `PUTSCRIPT` does.
- [FIX] MDN: an `Error` field ending with whitespace is no longer read as an extension field.
- [FIX] Mailbox export: a failed backup is no longer reported as completed with a truncated archive.
- [FIX] Quota: a zero limit gives a ratio of 0 (nothing used) or 1 instead of `NaN`/`Infinity`, which made the quota search listener dead-letter its events; `GET /quota/users` supports `offset + limit` above 10000.
- [FIX] WebAdmin answers `400` instead of `500` for a JSON `null` body, a body with trailing content or duplicated keys, an invalid DLP regex or missing DLP `rules`, an invalid identity `bcc`/`replyTo`, an out of range vacation date, an empty password at user creation, an invalid sender or recipients of `mail-transfer-service`, a mail repository without protocol, a reprocessing into an unknown queue or processor, a mailbox content clearing on an invalid name, a re-indexing with a non positive `messagesPerSecond` or an unknown `mode`, a mapping of a domain to itself, and a vault criterion with an unparsable or missing value or a non-boolean `hasAttachment`.
- [FIX] WebAdmin: identity routes and `reIndex` of an unknown user answer `404`, a Cassandra upgrade to an unplannable version answers `410`, and error messages of sieve quota, mail queues, tasks, DLP and mappings are readable and correctly typed.
- [FIX] Users: local parts holding invisible characters (soft hyphen, zero-width spaces, control characters) or misplaced dots (`..`, `.a`, `a.`, `a..b`) are refused at user creation; deleting a user removes its delegations; `Delegate/set` refuses delegating an account to its owner.
- [FIX] Recipient rewrite table: a group can no longer be its own member (`409`), and mapping sources without a domain part can be read back (`GET /mappings` no longer answers `400`).
- [FIX] `SMIMECheckSignature` selects the signer certificate named by the signer id, bounds the certification path searches, honours the revocation lists carried by the message and requires the signer certificate to match the sender (otherwise `Signer mismatch`); only well-formed signed messages are recognised as S/MIME signed.
- [FIX] OIDC: the JWKS key set is cached for 10 minutes instead of being fetched for each token.
- [FIX] Sender header checks: the domain of `Sender` must already be local before IDNA mapping, messages with several `From` or `Sender` fields, or header names that are not printable characters followed by `:`, are refused; sender identity refusals answer `550 5.7.1` (`554 5.5.4` for a missing `From`) instead of `503`.
- [FIX] SMTP: line endings are checked once the message size limit is exceeded, `SIZE` is counted as a long (a message over 2 GiB is no longer accepted), and the STARTTLS check is turned back on after `DATA`.
- [FIX] CrowdSec: the client address is checked once the PROXY header is read (SMTP, POP3, IMAP) before any command, decisions are queried by IP (`failClosed` optionally refuses the client on timeout), only a ban refuses a client, and the SMTP session of a banned client is closed; the POP3 check no longer sends an extra `+OK`.
- [FIX] `ClamAVScan`: a mail that could not be scanned is no longer marked clean; the documented `socketTimeout` is accepted.
- [FIX] `ICalendarParser`: inline `ATTACH` values are no longer decoded into temporary files, and the custom timezones of a mail share a bounded budget instead of emptying the ical4j zone ID pool.
- [FIX] Mailets: `AddDeliveredToHeader` replaces the `Delivered-To` fields already present, `UseHeaderRecipients` and `ServerTime` only keep local recipients unless the mail may relay, `Bounce`, `NotifySender` and `NotifyPostmaster` use postmaster as the default sender, `ToSenderFolder` no longer always logs an error, `StripAttachment` counts duplicated names, `MailAttributesListToMimeHeaders` ignores values holding a line break, bounce attachments replace control characters of the Subject, `AttachmentFileNameIs` checks every file name of a part and attached messages, DLP applies the rules of the domain of the authenticated user to a null sender, Rspamd classification reads the last flag header, `ReverseEqualsEhloHeloHandler` calls the reverse DNS check, `DNSRBLHandler` queries IPv6 clients with reversed nibbles, `REQUIRETLS` is recorded whenever the session uses TLS.
- [FIX] `SubAddressing` resolves the `Post` right for the authenticated user; the drop list lower-cases addresses on write and query; `CanSendFrom` grants an alias domain address only when it reaches the user.
- [FIX] JMS mail queue: removal selector values are escaped and recipients are stored without ambiguity (a mail with an unparsable recipient is dequeued in error instead of being lost).
- [FIX] WebAdmin authentication applies whatever the method override and `Accept` header (requests carrying `X-HTTP-Method-Override` are rejected); `Disconnectors` also match the authenticated user; a JMAP WebSocket disconnect closes the socket.
- [FIX] Bounded cost on crafted input: `URIScanner`, `UnitParser`, `MessageContentExtractor`, `SearchUtil`, `MimeDescriptorImpl` embedded messages (64 levels), `SubjectsDto`, `FlowedMessageUtils`, `AddressFields`, the `References` header, `Inet6Network` (an address without prefix defaults to `/128`).
- [FIX] Blob export refuses user names that are not plain file names.
- [FIX] Search: blank message ids are ignored when guessing the thread; `MimeWalk` no longer skips a part with an unknown charset.
- [FIX] Quota: a move to another quota root checks the destination quota; user deletion and rename handle ACL entries without the `Lookup` right; the in-memory mailbox mapper keeps the stored ACL on rename; subscription events are only dispatched for visible mailboxes.
- [FIX] Sieve `vacation`: `:days` only sets how long a sender is remembered, it no longer decides whether the action is active, so a script active for a long time keeps replying. Mails from one sender processed at once get a single reply.
- [FIX] Sieve: the `[SIEVE ERROR]` notification of a failing script is sent even when the original message has a malformed `Content-Disposition`.
- [FIX] MDN: a report holding a line that is not a field is refused instead of silently dropping that line and the following ones.
- [FIX] Mailbox rename: `RENAME "#user" ...` answers that the mailbox is not found instead of a generic `NO` with an error logged.
- [FIX] Search: a `Date` header holding an oversized number no longer fails `SENTBEFORE`, `SENTON` and `SENTSINCE` searches of its mailbox.
- [FIX] `AddFooter` leaves unchanged a mail whose multipart Jakarta Mail cannot parse, instead of sending it to the error processor.
- [FIX] Blob export of more than 2 GiB (for instance the deleted messages vault export of a large mailbox) no longer fails.
- [FIX] OpenSearch: indexed and searched text is normalized to NFC, so a search typed composed finds a mail written decomposed (`e` + U+0301) and the other way round.
- [FIX] Cassandra: a flags update retries only while it fails instead of running up to 1000 no-op iterations for each `STORE`, and the `FETCH` responses of an IMAP `STORE` keep the UID order without `message.write.strong.consistency.unsafe`.
- [FIX] IMAP: with a low `concurrentRequests`, a queued command is always dispatched when a slot frees up, instead of every command of the node waiting forever.
- [FIX] IMAP: changes received while unsolicited responses are written are reported in the next response (no lost `EXPUNGE`, `EXISTS` or `FLAGS`), no `EXPUNGE` follows the completion of `IDLE`, and a completed request no longer clears the heartbeat and the in-flight handle of the next one.
- [FIX] IMAP: non ASCII values (`GETMETADATA`, `ID`, `BODYSTRUCTURE`, `NAMESPACE`, `ACL`, `ENVELOPE`...) are written as literals holding their UTF-8 bytes instead of having their characters replaced by `?`.
- [FIX] The per IP connection limit also applies to the first simultaneous connections of an IP.
- [FIX] JMAP: closing a push connection while a push is being emitted no longer leaves it registered nor aborts the disconnection of the user's other connections; an `Identity/set` update no longer brings back an identity destroyed meanwhile.
- [FIX] RabbitMQ event bus: a key registration cancelled or failed during the bind no longer leaks its listener, and a key stays bound when a listener registers while the last one unbinds, so a node no longer misses the events of that key.
- [FIX] Task manager: a late progress update no longer reverts a completed or cancelled task to in progress.
- [FIX] Mail spooler: concurrent restarts no longer leave a consumer running, a restart before start or on a deactivated spooler does nothing, and the RabbitMQ consumers health check only monitors a running spooler and no longer restarts the event buses and task manager for queues it does not consume (`/healthcheck` no longer reports `RabbitMQConsumers` unhealthy at startup).
- [FIX] Mail queue: temporary files of mails and blob parts are released when a read or the spooler is cancelled or restarted (RabbitMQ dequeuer included), a mail is no longer disposed while still processed, and mails rejected by a stopping spooler are left to the broker for redelivery.
- [FIX] OIDC: a back-channel logout also drops a token whose validation was in flight.
- [FIX] User rename (Postgres): mailboxes only denying rights to the renamed user are migrated, the denial no longer staying on the old name.

#### Security

- [FIX] Mailbox rename: a caller who does not own a mailbox can no longer move it out of its owner's namespace (the `x` right allows renaming and deleting, not taking ownership). JMAP `Mailbox/set` refuses to move another user's shared mailbox under the caller's mailbox.
- [FIX] Mailet errors: the stack trace is no longer copied into the error message of the mail, hence no longer disclosed to senders in bounces.
- [FIX] ManageSieve responses no longer echo client input as quoted strings or literals.
- [FIX] Mailbox rights: removing or deleting messages requires the `e`/`t` rights (`mayRemoveItems` included), flags of `APPEND`, `COPY`, `MOVE` and added messages are filtered by the rights on the target mailbox, `LIST RETURN (STATUS)` and the owner quotas of `Mailbox/get` require the read right, and negative ACL entries are honoured when listing delegated mailboxes and accessible quota roots; a mailbox the user cannot look up is reported as not found.
- [FIX] `/private` mailbox annotations are no longer shared with the users a mailbox is shared with.
- [FIX] IMAP: the size of literals still needed is computed without overflow, and `STARTTLS` injection checks run once a line is complete (no quadratic cost).
- [FIX] JMAP: oversized requests are rejected while being read (`Content-Length` above `maxSizeRequest` before reading), the response of a Web Push server is no longer aggregated in memory, `PushSubscription` answers the same generic error for refused and unknown push hosts, and the URI tags of the server metrics are bounded.
- [FIX] WebAdmin: `X-HTTP-Method-Override` can no longer bypass authentication.
- [FIX] PROXY protocol: commands sent with the header are held until the connection checks pass.
- [FIX] Plain authentication requires TLS in the postgres app and the Spring IMAP processor, and POP3 `USER` follows the policy (neither announced nor accepted before `STLS`).
- [FIX] JMX password files are created readable by their owner only; the connector is not started when they cannot be created.
- [FIX] `scaling-pulsar-smtp` no longer ships a keystore and verifies the sender identity on every listener; `jpa-smtp-app` no longer bounces mail refused for local address or relay.
- [FIX] `RemoteDelivery`: `REQUIRETLS` mail checks the server identity and validates its certificate against the JVM trust store (or the configured socket factory) even with the opportunistic settings of the shipped configurations (RFC 8689), so it no longer goes to any server offering STARTTLS.
- [FIX] Bounded memory on crafted HTML and flowed text: JMAP previews only convert the first 16 KB of the HTML body, HTML to text conversion unwraps formatting elements while parsing, and `FlowedMessageUtils` no longer wraps lines whose quote prefix fills the width, which could exhaust the heap at delivery, indexing or rendering.

#### Upgrades

- [UPGRADE] Postgres JDBC 42.7.14 (CVE-2026-54291), Pulsar client 4.0.14 with OpenTelemetry 1.68.0 (CVE-2026-118259, CVE-2026-45292), snappy 0.5 (CVE-2024-36124); the Spring JPA wiring uses commons-dbcp2.
- [UPGRADE] OpenSearch client: opensearch-java 3.11.0 with Apache HttpClient 5. The connection pool defaults (10 per route, 30 in total) are kept when `opensearch.max.connections*` are not set.

### TMail

#### Added

- Per domain DKIM signing: `/domains/{domain}/dkim` WebAdmin routes store the DKIM selector and private key of a domain, the key being generated by the server when omitted (in new columns of the `domains` table, see upgrade instructions), and the `DomainDKIMSign` mailet signs an email if and only if its `From:` domain has one, optionally only once the DNS record publishes the key (`validateDNSValidityPriorSigning`).
- AI: `list_mailboxes` tool for `GET`/`POST /ai/v1/tools`, listing the user's mailboxes sorted by name with their id, name, JMAP role and email counts, so an assistant can find the mailbox ids that `list_emails` and `search_emails` take. It only reads, so it needs no confirmation.
- ISSUE-3047 `opensearch.mailbox.index.codec` (default `best_compression`) sets the codec of the mailbox index, whose stored fields hold the full text of every mail. It only applies to indices created afterwards.
- `tmail.keystore.max.keys.per.user` (default 10) caps the number of PGP public keys a user can store (#3140): `Keystore/set` rejects a new key beyond it, while re-uploading a stored key is still accepted.
- `AccountActivityListener` publishes each mail delivered into a personal mailbox (Spam and Trash excepted) as a `com.twake.mail.email.received.v1` CloudEvent on a RabbitMQ topic exchange (`activity` by default), for the Twake Workplace components tracking user activity. See the extra listeners documentation.

#### Changes

- `RestrictiveCalDavCollect` with `alignmentMode` `none` or `sameDomain` only forwards a calendar `REQUEST` or `CANCEL`: esn-sabre 2.5.0.3 refuses it unless its `ORGANIZER` is its sender, and refuses an organizer takeover that the sender only claims.
- [ENHANCEMENT] SMTP `AUTH`: TMail follows the James default, `auth.requireSSL` is `true` when unset, for `PLAIN`, `LOGIN`, `XOAUTH2` and `OAUTHBEARER`. Clients authenticating in clear text need `auth.requireSSL=false` or STARTTLS. See the release instructions.
- [ENHANCEMENT] The default `mailetcontainer.xml` of the memory, distributed and postgres apps runs `TMailSubAdressing` before `TmailLocalDelivery`, so that mails to `team+folder@` land in that folder instead of the INBOX. Deployments with their own `mailetcontainer.xml` need to add it.
- [ENHANCEMENT] The shipped configurations set an SMTP `maxmessagesize` on every listener (it was `0`, unbounded) (#3164), and the sample configurations enable opportunistic STARTTLS for outgoing mail (the internal gateway hops of the migration proxy are unchanged).
- [ENHANCEMENT] The shipped `usersrepository.xml` of the memory, distributed and postgres apps hashes passwords with PBKDF2-SHA512 and an explicit iteration count (`PBKDF2-SHA512-210000-512`) instead of a single unsalted SHA-512 round (#3150). Existing digests keep their algorithm and still verify; they are upgraded on the next password change.
- [ENHANCEMENT] JMAP `Email/send` applies `maxSizeAttachmentsPerEmail` and a maximum of 256 attachments, answering `tooLarge`.
- [ENHANCEMENT] Team mailbox identities (and Twake Space ones) are provisioned with sort order 110, after the personal identities of the user, so that users without an LDAP identity no longer send as the team mailbox by default. The LDAP identity is provisioned on INBOX creation even when the user has other identities.
- [ENHANCEMENT] Contact autocomplete normalizes names to NFC and folds accents both ways: a decomposed (NFD) name is found by composed queries and the other way round (#3186).
- [ENHANCEMENT] Labels and JMAP settings are bounded, over WebAdmin and JMAP alike: a label `displayName` is not blank and at most 255 characters, its description at most 4096 characters, and JMAP settings are size-limited.
- [ENHANCEMENT] Username change: on a keyword collision, the label of the new user is kept instead of being replaced by the one of the old user, as rate limits already do.
- [ENHANCEMENT] ISSUE-3199 CalDAV client: events are looked up by UID with a single esn-sabre calendar home event query (`POST /calendars/{userId}/events`) instead of a PROPFIND followed by one `REPORT` per calendar. Requires esn-sabre 2.4.7.2 or later.
- [REFACTORING] The `twake-space` Maven module is renamed `twake-extension` (artifact `twake-extension`, formerly `twake-space`), as it now hosts other Twake Workplace connectors. Java packages, configuration files (`space.properties`) and the Twake Space features are unchanged; only builds depending on the former artifact need to update it.
- [ENHANCEMENT] #3181 The default `cassandra.properties` and `cassandra-driver.conf` of the distributed app carry the values Twake Mail runs with in production: `LOCAL_QUORUM`/`LOCAL_SERIAL` consistency levels, `ONE` for weakly consistent per-DAO reads, low LWT retry counts, read repairs disabled, strong consistency disabled with the optimistic consistency level enabled, and the `cql-requests` session metric. Deployments that kept the former defaults should compare their files.

#### Fixes

- [FIX] Team mailboxes: a custom folder can no longer be moved into a member's personal folders, which made that member its owner and let them revoke the other members.
- [FIX] ISSUE-3018 Postgres app: Lucene search is refused at startup when a `rabbitmq.properties` is present (RabbitMQ or Redis event bus). The Lucene index is local to each node, so it is restricted to single-node deployments using the in-memory event bus. See the RabbitMQ configuration documentation.
- [FIX] Calendar: an event held only by a subscribed calendar the user does not attend (such as the copy a colleague received from Webex) no longer makes accepting fail with "The attendee is not found in the event"; the event is imported.
- ISSUE-3033 Without `twp.rabbitmq.management.uri`, the TWP dead letter health checks use the host of `twp.rabbitmq.uri` (user information dropped) instead of calling TMail's RabbitMQ management API with the TWP credentials.
- [FIX] Migration proxy: the `/mailRepositories` WebAdmin routes are bound (#3122).
- [FIX] Team mailboxes WebAdmin: refusals on `extraSenders` routes no longer mention `extraAcl`; a name starting with `#` answers `400` instead of `500`; `DELETE .../mailboxes/{folder}` no longer deletes the system folders (INBOX, Sent...) and answers `400` for an invalid folder name; `PUT` refuses folder names starting with `#`.
- [FIX] Team mailbox vault restore (`POST /deletedMessages/teamMailbox/{address}?action=restore`) answers `400` when a body is supplied instead of silently restoring everything.
- [FIX] Team mailboxes: deleting one with nested folders no longer leaves its events retried and dead-lettered (degraded `/healthcheck`), and a dangling membership on a team folder whose root is gone no longer makes `GET /users/{u}/team-mailboxes` and `GET /users/{u}/identities` answer `500`.
- [FIX] Team mailboxes: a team's folders are the folders named after it, no longer every folder its address can see: deleting a team or changing its members no longer deletes or rewrites the ACL of another team's shared folder.
- [FIX] Team mailboxes: new folders no longer inherit the `Post`/`Lookup` rights of extra senders, and a deleted team mailbox's events subscribe no one.
- [FIX] `GET /domains/{domain}/tasks` lists the team mailbox vault restore and quota recomputation tasks.
- [FIX] `DELETE /domains/{domain}/contacts/{localPart}` answers `409` for the contact of an existing team mailbox, which used to vanish from the autocomplete.
- [FIX] `TMailSubAdressing`: an undecodable detail (such as `bad%`) delivers to the INBOX instead of failing the mail.
- [FIX] WebAdmin data tiering: `POST /users/{user}/data?tiering=...` answers `404` for an unknown user and `400` unless the tiering is strictly positive.
- [FIX] WebAdmin JMAP settings: a `null` value or body answers `400` instead of `500`, and error messages no longer show Java internals.
- [FIX] WebAdmin rate limits: only `-1` or an integer `>= 0` is accepted (`1.0`, `1e0`, negative values, strings and non-object bodies answer `400`), for users and domains, and error messages describe the field instead of the DTO class.
- [FIX] Postgres: `PublicAssetTotalSizeLimit` is enforced when creating a public asset, as for Cassandra and memory (#3138).
- [FIX] Postgres app: unknown local recipients are rejected at `RCPT` time (`TMailValidRcptHandler`), no longer producing backscatter bounces (#3141).
- [FIX] Encrypted mailbox: the encrypted projection (preview, bodies, attachment blobs) is deleted with the message (expunge, vault expiry, account deletion) (#3139).
- [FIX] Deleted message vault garbage collection purges the entries of every owner present in the vault, including team mailboxes and users removed by the delete-user-data task (#3157).
- [FIX] Secondary blob store: streamed blobs are buffered in heap up to 100 KiB instead of 100 MiB, so parallel uploads no longer exhaust the heap.
- [FIX] OpenSearch contacts: `delete(accountId, address)` works for long or mixed case addresses, so user data deletion, username change and queue removals no longer leave contacts behind.
- [FIX] Contact autocomplete RabbitMQ: the `ssl.*` settings and `useSsl` are applied to the `address.contact.*` connection; with an `amqps://` URI it used to trust any certificate.
- [FIX] JMAP `Email/send` runs James's submitted header field checks, refusing field names read as `From`/`Sender` by mime4j only (`invalidArguments`) and several `From`/`Sender` fields (`forbiddenFrom`) (#3189); blob based `textBody` and `htmlBody` stay resolvable under the attachment size budget.
- [FIX] Rate limiting: `SentRateLimiting` and `ReceivedRateLimiting` key their counters and per-user limits on the canonical user (authenticated user or address without `+detail`), so sub-addresses and aliases no longer bypass per-user limits (#3134).
- [FIX] DMARC report matchers bound the `dkim`/`spf` text accumulation and share the 50 MiB uncompressed budget across all ZIP entries (#3151).
- [FIX] `OBM` LDAP mailing lists with `mailAccess=REJECT` refuse the null sender (GHSA-vvvh-grmj-8xpv).
- [FIX] Redis event bus: a key registration cancelled or failed before the Redis `SADD` completed (IMAP disconnect during `SELECT`, WebSocket closed during push enable) no longer leaves its listener registered forever (#3194).
- [FIX] Twake Space: the team mailbox of a space bound by hand, or whose folders were deleted, gets its missing Drafts, Sent and Trash folders back on the created and synced events, with the members' rights on them (#3209).
- [FIX] Calendar invitations imported from a mail: the import is refused when an owned calendar already holds the UID (or when that cannot be verified), so it can no longer overwrite an owned event; the sender is recorded as `SENT-BY` of the organizer when the `From` is not aligned (with the address encoded) and a warning reports the mismatch; attendees invited through an alias are recognized, and Unicode UIDs are preserved.

#### Security

- SMTP submission (ports 465 and 587): the shipped `smtpserver.xml` (memory, distributed, postgres sample, demo) sets `verifyIdentity` to `true`, so an authenticated user can no longer send with the `MAIL FROM` or `From:` of another local user; aliases and SMTP Auth Delegation still work. Port 25 uses `relaxed`, which checks authenticated sessions the same way. Deployments that copied the former `false` default should update their configuration.
- ISSUE-2940 Calendar `REPLY` mails: the organizer and attendee names, summary and location of the invitation are HTML-escaped in `text/html` template parts, so an external organizer can no longer inject markup.
- [FIX] `Email/send` and the calendar event reply send run the configured `send.validate.rcpt` and `send.extra.validations` before sending, as `EmailSubmission/set` does, including the pending domain sending block of SaaS. `Email/send` reports the rejection in `notCreated`.
- [FIX] Migration proxy: the adapted backends' `smtpserver.xml` verify sender identities as the standard configuration does (`true` on submission ports, `relaxed` on 25 and on the public port 25 of the proxy) (GHSA-8pp8-pcgc-3277), and IMAP `LOGIN` and `AUTHENTICATE PLAIN` honour `plainAuthDisallowed` (GHSA-556m-g3gc-xmmr).
- [FIX] Calendar: inline `ATTACH` values are no longer decoded into temporary files, the custom timezone IDs a calendar registers are bounded, and recurrence expansion is hardened (#3126).
- [FIX] Sabre contacts: the vCards parsed by the contact consumer are bounded (#3128), and cards holding an `AGENT` property are refused (GHSA-5rq9-jf4r-568j), so a crafted card can no longer stall contact indexing and autocomplete updates.
- [FIX] `AiBot/Suggest`: the received email is sent to the LLM as delimited user content (`<email>` tags inside it are defused, nested tags included) instead of a system message, and `ai.jmap.capability.applyWhen` eligibility is enforced before any LLM call (`forbidden` otherwise) (#3152, #3149, #3167).
- [FIX] RAG: path delimiters are rejected in partition names and OpenRAG path segments are percent-encoded (#3153).
- [FIX] Templates provisioning: the source must be a Templates folder of an account of the target's domain, so a tenant administrator can no longer copy (or prune) any folder of another tenant's users.
- [FIX] `Team mailbox` names: `team-mailbox` and `team-mailbox-admin` are reserved (no account, team mailbox, alias or group can take them, case-insensitively), as they own or administer every team mailbox of the domain.
- [FIX] Twake Space: a space is never given a reserved role address (RFC 2142, CA/B Forum, system senders, team mailbox principals); a space named `Admin` gets `admin-2`.
- [FIX] `Filter/set`: a delegate can no longer create, change or remove a rule holding a `forwardTo` (`forbidden`).
- [FIX] Identity annotations under `/private/vendor/tmail/identities` are read-only over IMAP, so a sharee of the INBOX can no longer rewrite the signature, Reply-To and Bcc applied by the Thunderbird add-on.

## [1.0.23.1] - 2026-11-18

### James

#### Added

- JAMES-4235 Lucene as a search implementation for the Postgres app (the distributed apps refuse it), the default of the Postgres single node sample. The index is stored under `var/store/lucene`, or in the folder set by the `james.lucene.index.folder` JVM property.

#### Fixes

- [FIX] JAMES-4240 Per-recipient headers are kept when recipients are rewritten.
- [FIX] JMAP `Email/set` validates the fine-grained rights needed to update flags more strictly.
- [FIX] Recipient rewrite table: configuring it no longer discards the entity validator, so WebAdmin answers `409` instead of `204` for an alias or a group whose source is an existing user, which silently diverted that user's mail. Setting such an alias up is now refused.
- [FIX] JMAP `Email/set` refuses an update leaving an email in no mailbox (`invalidProperties` on `mailboxIds`, RFC 8621): it used to destroy the message. Use destroy to delete an email.
- [FIX] JMAP `Email/set` keyword updates no longer erase IMAP flags that are not keywords (`a+b`, `Foo.Bar`) nor copy `\Deleted` and `\Recent` to the other mailboxes of the message. Removing a keyword from four or more messages also removes its user-flag spelling (`$SEEN` for `$seen`), and a range move to the current mailbox leaves the messages untouched.
- [FIX] JMAP `EmailSubmission/set` answers `invalidArguments` naming the address and the header for an unparsable address header, instead of `serverFail`.
- [FIX] JMAP: attachment names no longer keep the U+061C bidi control, and `header:*:asDate` of an unparsable date with oversized numbers yields `null` instead of failing the whole `Email/get`.
- [FIX] WebAdmin Sieve: a `PUT` script without body answers `400`. Sieve quota files are replaced atomically, so concurrent readers no longer see an empty quota.
- [FIX] POP3 `TOP`: a header line starting with a bare CR is no longer taken for the blank line ending the headers.
- [FIX] Search: the base subject no longer requires nor consumes a stray closing bracket (`[PATCH]] Re: fix`), and a `Date` header holding a line break no longer fails the indexing of a message nor the `SENTDATE` sort.
- [FIX] MDN: extension fields with an empty value survive a format and parse round trip.
- [FIX] `AddFooter` writes the multiparts holding the footer with a fresh boundary, so that a part is no longer cut in two.

#### Security

- [FIX] Mailbox rename: a caller who does not own a mailbox can no longer move it out of its owner's namespace (the `x` right allows renaming and deleting, not taking ownership). JMAP `Mailbox/set` refuses to move another user's shared mailbox under the caller's mailbox.
- [FIX] Mailbox rights: updating or deleting annotations requires the `w` right, and moving messages requires the `t` right on the source mailbox (IMAP `MOVE`, JMAP range move).
- [FIX] JMAP email changes are only propagated to the sharees having the read right, and the `Email/query` view requires it too: lookup-only sharees no longer learn message ids and activity.
- [FIX] JMAP `Email/set` create rejects (`invalidArguments`) addresses holding control characters, `header:` names that are not RFC 5322 field names, header values and message id or URL headers whose line breaks are not folds: they could inject header fields or end the header block early.
- [FIX] Sender header checks (`SenderHeaderVerificationHook`, `SenderHeaderEmailSubmissionSetValidation`) reject a header block holding a bare CR, looked for before the `Sender` field is read.
- [FIX] ManageSieve script names resolving to `.quota` or `.active` once normalised are rejected: a user could overwrite or delete their own quota file and active marker.
- [FIX] IMAP: the tail of a line rejected for its length is discarded whatever the segmentation, instead of being decoded as commands.
- [FIX] Linear time on crafted input: `OnlyText`, `UnwrapText` and the `Date` header comment stripping of the search indexing.

### TMail

#### Added

- AI: `list_mailboxes` tool for `GET`/`POST /ai/v1/tools`, listing the user's mailboxes sorted by name with their id, name, JMAP role and email counts, so an assistant can find the mailbox ids that `list_emails` and `search_emails` take. It only reads, so it needs no confirmation.

#### Changes

- `RestrictiveCalDavCollect` with `alignmentMode` `none` or `sameDomain` only forwards a calendar `REQUEST` or `CANCEL`: esn-sabre 2.5.0.3 refuses it unless its `ORGANIZER` is its sender, and refuses an organizer takeover that the sender only claims.
- [ENHANCEMENT] #3017 The shipped IMAP configurations set `literalSizeLimit` to 20M, announced through `APPENDLIMIT` (RFC 7889): bigger literals are refused before the continuation request instead of being accepted up to 2 GB.

#### Fixes

- [FIX] Team mailboxes: a custom folder can no longer be moved into a member's personal folders, which made that member its owner and let them revoke the other members.
- [FIX] ISSUE-3018 Postgres app: Lucene search is refused at startup when a `rabbitmq.properties` is present (RabbitMQ or Redis event bus). The Lucene index is local to each node, so it is restricted to single-node deployments using the in-memory event bus. See the RabbitMQ configuration documentation.
- [FIX] #2948 IMAP: only names whose first segment is `#TeamMailbox` are mapped into the team namespace; `#TeamMailboxes` or `#TeamMailboxX.sales` are no longer resolved as team mailboxes.
- [FIX] ISSUE-3019 Twake Space: the dead letter queue health check calls the management API of the `rabbitmq.uri` server and its vhost, and no longer sends its credentials to the one of `rabbitmq.properties`. `rabbitmq.management.uri` is added to `space.properties`; without it, the management URI of `rabbitmq.properties` is used on the host of `rabbitmq.uri`, without its user information.
- [FIX] ISSUE-2759 WebAdmin `PUT .../extraAcl/{user}` answers `400` instead of `500` for a user outside the team mailbox domain (#2952).

#### Security

- ISSUE-2940 Calendar `REPLY` mails: the organizer and attendee names, summary and location of the invitation are HTML-escaped in `text/html` template parts, so an external organizer can no longer inject markup.

## [1.0.23] - 2026-11-13

Changes since 1.0.22, including the 1.0.22.1 and 1.0.22.2 tags.

### James

#### Added

- JAMES-4133 Internationalized email (RFC 6531, 6532, 6533 and 6855): SMTP and LMTP accept `SMTPUTF8`, UTF-8 addresses are normalized to NFC, DSN and MDN support UTF-8, `RemoteDelivery` uses `SMTPUTF8` when the remote server offers it, and IMAP advertises `UTF8=ACCEPT`.
- [ENHANCEMENT] JMAP Web Push: optional VAPID (RFC 8292) with `webpush.vapid.public.key`, `webpush.vapid.private.key` and `webpush.vapid.subject` in `jmap.properties`, advertised as `urn:ietf:params:jmap:webpush-vapid`. Pushes ask for a one week `TTL`.
- [ENHANCEMENT] Optional `Sender` header checks: the `SenderHeaderVerificationHook` SMTP hook and the `SenderHeaderEmailSubmissionSetValidation` JMAP validation (for `send.extra.validations`).
- [ENHANCEMENT] JMAP `Email/query` accepts an `OR` of `inMailbox` conditions.

#### Changes

- [ENHANCEMENT] Regex mappings are evaluated with RE2J: at most 500 characters, no `{` nor `}`, no lookaround, backreferences, possessive quantifiers nor atomic groups. Stored mappings breaking these rules are no longer applied. `james.rrt.regex.safe=false` restores `java.util.regex`.
- [ENHANCEMENT] JAMES-4236 WebAdmin `populateEmailQueryView` processes every mailbox of the registered domains rather than every user, and reports `processedMailboxCount` and `failedMailboxCount`.
- JAMES-4236 Delayed sends: the server refuses to start when `delay.sends.enabled` or SMTP `FUTURERELEASE` is configured with the RabbitMQ mail queue, which ignores delays; when delayed sends are disabled (the default), `EmailSubmission/set` rejects a non-zero `holdFor` or `holdUntil` with `invalidArguments` instead of sending at once; `EmailSubmission/set` answers `update` and `destroy` (`cannotUnsend`, `notFound`).
- JAMES-4236 JMAP RFC 8621 alignment: requested nullable properties are returned as `null`, `EmailSubmission/set` reports `forbiddenFrom`, `forbiddenMailFrom` and `invalidEmail`, a property sent both as `foo` and `#foo` is `invalidArguments`, `x-` mailbox names get no role, `null` resets an `Identity/set` property.
- [ENHANCEMENT] JMAP filtering rules: subject, header and starts-with conditions ignore case.
- JAMES-4238 Embedded Artemis mail queue: one JMS session per operation; messages without payload are discarded instead of blocking the queue.
- [ENHANCEMENT] RabbitMQ mail queue: missing dead letter exchanges, queues and bindings are recreated on startup.
- [ENHANCEMENT] LDAP: an empty password is rejected without querying the directory.
- JAMES-4236 JMAP `Mailbox/query`: an empty or missing filter matches every mailbox, a `null` `role` matches the mailboxes without a role, and `filter.role` accepts the roles `Mailbox/get` returns.

#### Fixes

- [FIX] JAMES-4236 `EmailSubmission/set` rejects an `identityId` that is not one of the user's identities with `invalidProperties`. A missing `identityId` is still accepted unless `james.jmap.email.submission.missing.identity.compatibility=false`.
- [FIX] JMAP `Email/query` date filters follow RFC 8621: `before` is exclusive and `after` inclusive. `james.jmap.email.query.date.boundary.backward.compatibility=true` restores the former boundaries.
- [FIX] Domains: A-labels (`xn--`) are read in their Unicode form; domains that IDNA2003 and IDNA2008 resolve differently (`ß`, `ς`, ZWJ, ZWNJ) and A-labels decoding to a capital unknown to IDNA2003 are rejected. Usernames can no longer start with `-` nor `$`.
- [FIX] OpenSearch: `hasAttachment` no longer depends on `indexAttachments`. Messages indexed with `indexAttachments=false` need a reindexing.
- [FIX] IMAP robustness: bounded `SEARCH` nesting, `BAD`/`NO` instead of a closed connection on malformed `SETACL`, `ENABLE`, `ID`, `PARTIAL` and mailbox names, stricter modified UTF-7, sequence sets above 2^31, pipelined commands after a large `APPEND`, ordered responses.
- [FIX] IMAP `QRESYNC` `VANISHED (EARLIER)` reports the expunged UIDs outside the remaining range, and no longer reports unassigned UIDs.
- [FIX] SMTP robustness: duplicated `RCPT` parameters answer `501`, `Received` header with an empty header block. JAMES-4239 `postmaster` is always a valid recipient.
- [FIX] MIME and mailets: unmodified messages are written byte for byte; `StripAttachment` keeps every part when attachment names are duplicated; `AddFooter`, `DSNBounce`, `ICALToHeader`, DKIM and MDN parsing handle malformed input.
- [FIX] Addresses and storage: `MailAddress` parsing is stricter, non-ASCII `From` and `Sender` are read entirely, `Content-Type` without subtype is stored, control characters in attachment names are replaced, `RemoteDelivery` no longer drops IDN recipients.
- [FIX] Unreadable mailbox events and some mail attributes no longer block event processing or requeue mails forever; interleaved per-recipient headers keep their order through the RabbitMQ mail queue.
- [FIX] JMAP: invalid JWTs answer `401`, Web Push accepts browser `p256dh` keys, `Email/set` handles empty raw headers, `Mailbox/set` creation references and the first `Identity/set` update are fixed.
- [FIX] Search: RFC 5256 base subject, UTF-8 safe subject truncation, quote markers of the first line.
- [FIX] JAMES-4236 `Mailbox/set` resolves the parents created in the same call, including long chains, and reports unknown references, failed parents and cycles separately.
- [FIX] Sieve `vacation` follows RFC 5230 and RFC 3834: the reply is marked `Auto-Submitted: auto-replied`, automatic mails and the user's own mails are not answered, and a sender is answered once per `:days`, tracked in the vacation `NotificationRegistry` shared by all nodes instead of a per-node cache.
- [FIX] Vacation `NotificationRegistry`: registering a sender again replaces its entry, the Postgres registry drops expired entries, and the memory one is bounded.
- [FIX] `MailAddress`: addresses differing only by case have the same hash code, as they are equal.
- [FIX] IMAP: a literal followed by a bare LF as the last bytes received is decoded, so the next `APPEND` is answered.
- [FIX] OIDC userinfo: claims compared with configured values (webadmin-proxy restrictions, expected claims, session ids) must be JSON strings.
- [FIX] A mailbox event date without offset is reported as invalid instead of failing the deserialization.

#### Security

- [FIX] JAMES-4210 SMTP `AUTH PLAIN` and `AUTH LOGIN` honour `auth.requireSSL` (SMTP default `false`): when it is `true`, they answer `504` over a clear-text connection. See the release instructions.
- [FIX] Mailbox rights: renaming a mailbox into another owner's namespace requires the `x` right on every moved mailbox, deleting messages requires `t`, IMAP `REPLACE` requires `e` and a read-write selection.
- [FIX] JMAP `Mailbox/set` sharing: only `p` can be granted to `authenticated`, group identifiers are rejected, `sharedWith` updates are applied atomically.
- [FIX] SMTP `verifyIdentity` and `EmailSubmission/set` check the `From` and `Sender` addresses as both jakarta.mail and mime4j read them.
- [FIX] IMAP responses never carry raw line breaks from message values.
- [FIX] JMAP `/download` never renders active content inline.
- [FIX] Bounded recursion and cost on crafted input: IMAP `SEARCH`, MDN reports, `AddFooter`, calendar time zones, regex mappings (RE2J).
- [FIX] Remote values are sanitized before being written in headers and SMTP replies (`ICALToHeader`, DSN, DKIM result, HELO/EHLO validated before being stored, no control characters echoed in replies).
- [FIX] PROXY protocol: bytes buffered while waiting for the header are bounded, on every protocol with `proxyRequired` (CVE-2026-55851).
- [FIX] SMTP `DATA` end detection stays in sync after the size limit is exceeded.
- [FIX] DKIM body hash covers the whole body.
- [FIX] `DKIMHook` checks every `From` mailbox, in every `From` field, and malformed `From` headers, against the protected domain.
- [FIX] Sieve `vacation` ignores a `:from` other than the user's address, and Sieve `reject` sends its MDN to the envelope sender only (RFC 5429).

#### Upgrades

- [UPGRADE] Scala 2.13 → 3.10.
- [UPGRADE] Guava 33.7.2 (CVE-2026-102554), Spring 6.2.19 (CVE-2025-41249, CVE-2026-41848), SCRAM 3.3 (CVE-2026-53712).
- [UPGRADE] RE2J 1.8, ical4j 4.4.0, Jackson 2.23.0, Lucene 10.6.0, jakarta.activation-api 2.1.4, jjwt 0.13.0, amqp-client 5.37.0, Artemis 2.57.0, BouncyCastle 1.86, log4j2 2.26.1, logback 1.6.6, SLF4J 2.0.20, Postgres JDBC 42.7.14 and Micrometer 1.17.2.

### TMail

#### Added

- Twake Space extension (`space.properties`, disabled by default, requires RabbitMQ): gives each TwakeSpace space a team mailbox from the `space` and `admin-panel` events, reports its mail on `activity`, with no table of its own. WebAdmin `POST /spaces?action=sync|purge|reindex` and `GET`/`PUT /domains/{domain}/team-mailboxes/{name}/space`; purging the team mailboxes of deleted spaces needs an external cron.
- AI: `GET /ai/v1/tools` lists mailbox tools for an AI assistant (`list_emails`, `search_emails`, `get_email_details`, `create_draft`) in the OpenAI function-calling format, and `POST /ai/v1/tools` runs a tool call as the authenticated user. Each tool carries a `confirm` flag (`true` for `create_draft`) telling the assistant to ask the user before running it.

#### Changes

- [ENHANCEMENT] The distributed Docker images (`distributed-*`, `distributed-ai-*`) are built from a Dockerfile instead of jib (since 1.0.22.2): they run as the non-root user `james` (uid 1000) and are published for amd64 only. See the release instructions.
- [ENHANCEMENT] `TeamMailboxEventsListener` moves to the Twake Space extension and is configured in `space.properties` instead of `listeners.xml`.
- [ENHANCEMENT] Twake Space replaces `twake-mail-side-service`: bind its team mailboxes to their spaces, see `upgrade-instructions.md`.
- ISSUE-5605 `Email/send` requires a non-empty `From` header (`invalidEmail` otherwise) and answers `forbiddenFrom`, `forbiddenMailFrom` and `noRecipients` instead of `serverFail`.
- ISSUE-5608 JMAP: nullable TMail properties are returned as `null` instead of being left out (`Label/get` `color` and `description`, `CalendarEvent/parse` fields, the encrypted email detailed view).
- ISSUE-2862 IMAP: with the regular path converter, team mailboxes of another domain are listed as `#TeamMailbox.<team>@<domain>`.
- ISSUE-2792 PGP keystore: keys that cannot encrypt and ElGamal keys above 4096 bits are rejected.
- ISSUE-2920 `SignatureText`: `{ldap:NAME}` placeholders are matched case-insensitively, so `{ldap:SN}` and `{ldap:givenname}` resolve against the configured `sn` and `givenName`.
- ISSUE-2793 PGP: messages are encrypted with the valid, encryption-flagged keys or subkeys of the user (GnuPG default keys with an encryption subkey are accepted); sign-only, expired and revoked keys are skipped.

#### Fixes

- [FIX] Distributed Docker image: the JVM flags are on the `java` command line again, as with jib, so that a custom `JAVA_TOOL_OPTIONS` no longer prevents the server from starting (1.0.22.2 regression).
- ISSUE-2788, ISSUE-2796, ISSUE-2801, ISSUE-2802, ISSUE-2803, ISSUE-2804 `CalendarEvent/parse`: day and week based `DURATION` is supported; unparsable `DTSTART`, `DTEND` or `RECURRENCE-ID` and unknown `CLASS`, `STATUS`, `TRANSP` or `PARTSTAT` values are ignored instead of failing the whole invitation.
- ISSUE-2795, ISSUE-2797, ISSUE-2798, ISSUE-2799, ISSUE-2800, ISSUE-2805, ISSUE-2806, ISSUE-2843, ISSUE-2865, ISSUE-2882 Calendar replies and COUNTER acceptance: invalid calendars are an `invalidArguments` error instead of `serverFail`, a missing `DTSTAMP` is added, non-standard components are copied, attendee addresses are percent-encoded and `CALSCALE` is written once.
- ISSUE-2779, ISSUE-2787, ISSUE-2876 `CalendarEvent/reply` leaves cancelled events untouched and targets the master `VEVENT` wherever it is listed.
- ISSUE-2841, ISSUE-2842 Accepting a COUNTER applies all its changes and no longer duplicates attendees differing by case.
- ISSUE-2847, ISSUE-2848, ISSUE-2851, ISSUE-2852, ISSUE-2853, ISSUE-2864 CalDAV client: incomplete DAV answers no longer fail `CalendarEventAttendance/get` or event lookups; zero-length events count as free.
- ISSUE-2863 DAV collect mailets read `mailto:` calendar addresses carrying header fields.
- [FIX] Calendar parsing no longer fails after processing many invitations carrying time zone definitions.
- ISSUE-2790 Mails with a `Content-Type` without subtype are delivered to users having a PGP key.
- ISSUE-2810 The in-memory keystore stores a key uploaded twice only once.
- ISSUE-2789, ISSUE-2866 JMAP Download All truncates long attachment names to 200 bytes, without trailing dots or spaces.
- ISSUE-2791 The Sabre contact consumer tolerates vCards listing the same email address twice.
- [FIX] Sabre contact consumer: updating a domain member's card no longer removes the other domain members from the domain contacts. The addresses dropped from the card are removed when esn-sabre sends the previous card (`oldcarddata`).
- ISSUE-2746, ISSUE-2747, ISSUE-2748, ISSUE-2749, ISSUE-2755 WebAdmin answers `400` with the reason instead of `500` for invalid team mailbox folder names, invalid or other-domain extra senders and team mailbox members, contacts without `emailAddress` and invalid labels.
- ISSUE-2808, ISSUE-2809 JMAP: an unknown calendar reply language or an invalid `Filter/set` `appendIn` mailbox id is an `invalidArguments` error of that method call instead of failing the whole request.
- ISSUE-2883 `Filter/set`: the self-forward check compares parsed addresses.
- ISSUE-2794 WebFinger accepts any absolute URI resource and answers `400` instead of `500` for invalid ones.
- ISSUE-2917 JMAP `Forward/set` no longer stores forwards differing only by case: `ALICE@domain.tld` and `alice@domain.tld` were both stored and `Forward/get` listed the address twice.
- ISSUE-2918 JMAP `Forward/set` rejects the user's own address in `forwards` when `localCopy` is `false` (`invalidArguments`): it was accepted, then read back as `localCopy: true` without forward.
- ISSUE-2913 JMAP `Forward/set` updates are atomic: a failed update leaves the stored forwards unchanged, and the user's own address, in any case, is the local copy instead of a second forward.
- ISSUE-2919 JMAP settings: a non-boolean value (`""`, `yes`, `1`) of `trash.cleanup.enabled` or `spam.cleanup.enabled` is read as disabled instead of reporting the user as failed on every WebAdmin cleanup task run.
- ISSUE-2914 `CalendarEvent/reply` drops the date properties without value (a malformed `CREATED`) instead of failing to send the reply.
- ISSUE-2911, ISSUE-2915 JMAP attachments: an attached message reports the size of its downloaded content, and a `charset` parameter is quoted when needed instead of re-parsing to another charset.
- ISSUE-2912 A mail with a `Content-Type: multipart/encrypted` and no boundary is no longer stored in clear in the encrypted mailbox.
- ISSUE-2916 Encrypted attachment blob ids are only accepted in their canonical form: ids with leading zeros or a sign no longer resolve to the same attachment.

#### Security

- [FIX] `Mailbox/clear` requires the `DeleteMessages` and `PerformExpunge` rights.
- [FIX] `Email/send` checks the `From` and `Sender` addresses as both jakarta.mail and mime4j read them.
- [FIX] Domain signature templates only resolve the `{ldap:…}` attributes read for identities (`extraAttributes` of `IdentityProvisionListener`), never credentials, and HTML-escape them. See the release instructions.
- [FIX] Unauthenticated downloads and public assets are served with `X-Content-Type-Options: nosniff` and `Content-Security-Policy: sandbox`; active content (HTML, SVG, XML) is served as an attachment.
- [FIX] Downloading an encrypted attachment checks that the message is accessible.
- [FIX] `CalDavCollect` and `RestrictiveCalDavCollect` (`strict` and `sameDomain` modes) check the sender alignment of every `VEVENT`, honour `SENT-BY` delegates of the calendar user's domain only, and reject calendar addresses with a fragment. See the release instructions.
- [FIX] Calendar replies select the calendar object whose `VEVENT` `UID` is exactly the requested one; ISSUE-2878 `CalendarEventCounter/accept` checks the organizer of the `VEVENT` it patches.
- ISSUE-2760 JMAP Download All sanitizes ZIP entry names.
- [FIX] Parsing long blob ids and attachment names no longer overflows the stack.
- [FIX] RAG: extracting the latest reply of an email runs in linear time.
- [FIX] PGP keystore: malformed keys are rejected, key packet lengths are validated, and keys are limited to 1 MiB before decoding.

#### Upgrades

- [UPGRADE] Scala 2.13 → 3.10: custom extensions built against TMail Scala classes must be rebuilt; the key order of some JMAP JSON objects changes.
- [UPGRADE] FreeMarker is no longer shipped: it came with ez-vcard and was unused.

## [1.0.22] - 2026-10-14

Changes since 1.0.21.1.

### James

#### Added

- JAMES-4228 `EmailSubmission/set` accepts extra validations configured with `send.extra.validations` in `jmap.properties`; rejected recipients are advertised in the `SetError`.
- [ENHANCEMENT] WebAdmin `GET /users`: `limit` and `anchor` pagination, `query` username prefix search and `domain` filter. Pagination works with LDAP servers capping page sizes.
- [ENHANCEMENT] `SolveMessageInconsistencies` can clean up mailbox entries without backing content.
- [ENHANCEMENT] Blob folder hierarchy is configured with `james.blobstore.folder.hierarchy` (`james.s3.minio.compatibility.mode` remains an alias) and also applies to the file blob store.

#### Changes

- [UPGRADE] The embedded mail queue broker moves from ActiveMQ Classic (KahaDB) to ActiveMQ Artemis. Postgres deployments relying on the embedded mail queue must drain it before upgrading.
- [IMPROVEMENT] RabbitMQ health checks: a single `RabbitMQConsumers` component and a single `RabbitMQDeadLetterQueues` component replace the per consumer and per dead letter queue health checks.
- JAMES-4223 `objectstorage.s3.ifNoneMatch.enable` stays disabled by default.
- [FIX] SMTP: the EHLO reply no longer contains the legacy `AUTH=` line.
- [FIX] JMAP `Email/set` create rejects `bodyStructure` and unknown properties with `invalidProperties` instead of silently dropping them.

#### Fixes

- [FIX] RabbitMQ mail queue consumer health check restarts missing consumers again.
- [FIX] SMTP: consistently validate HELO/EHLO; malformed DSN `NOTIFY`, `ORCPT` and `ENVID` parameters return `501` instead of closing the connection.
- [FIX] WebAdmin `PUT /domainMappings` creates domain mappings rather than domain alias mappings.
- [FIX] Postgres: cancel queries upon jOOQ reactive timeout, buffer the next page locally while paginating, and better support cancellation.
- [FIX] JMAP `Email/get` read level when combined with attachments, and remove bidi control characters from attachment names.
- [FIX] DNS resolution fallback, event bus stop and `@PreDestroy` of provider-built singletons.
- [ENHANCEMENT] Harden the IMAP IDLE lifecycle, log OIDC validation failures and silence WebSocket handshake disconnections.

#### Upgrades

- [UPGRADE] jOOQ 3.20.20, r2dbc-postgresql 1.1.3, Postgres JDBC 42.7.13, log4j2 2.25.5, logback 1.5.38, BouncyCastle 1.85.2, amqp-client 5.35.0, angus-mail 2.0.5, Jsoup 1.23.2, Spark 3.0.5 and Micrometer.

### TMail

#### Added

- ISSUE-2665 Rate limiting on the number of recipients sent per minute, hour and day, configurable per user and per domain through WebAdmin and SaaS subscription messages, with defaults on the `SentRateLimiting` mailet. Requires a schema change.
- SaaS domain activation: persist the mail DNS validation status of SaaS domains, provision domains upon ownership verification, and optionally block outgoing mail of pending domains with the `MailDnsConfigurationValidation` JMAP validation and the `MailDnsConfigurationMailHook` SMTP hook. Requires a schema change.
- ISSUE-2645 The SaaS JMAP capability advertises `mailDnsConfigurationValidated`.
- Delete user data upon Twake Workplace user deletion events (B2C and B2B) when the TWP settings module is enabled.
- ISSUE-2714 Synchronize `appearance.theme` from Twake Workplace common settings; ISSUE-2724 the setting is then read-only.
- ISSUE-2712 Optional `TeamMailboxEventsListener` publishes team mailbox `received` and `sent` events to a RabbitMQ topic exchange.
- ISSUE-2720 `TransitedVia` and `TransitedTwiceVia` matchers for relay loop detection based on `Received` headers.
- `IsALDAPMailingList` accepts the extra filter of `LDAPMailingList`.
- Migration proxy: optional SMTP submission proxy.
- WebAdmin: task cleanup routes on the distributed and Postgres servers.
- [I18N] Spanish, German and Italian calendar reply and DSN templates.
- [ENHANCEMENT] Explicit audit log upon DAV collect mailets.

#### Changes

- ISSUE-2728 Docker images are based on `eclipse-temurin:27-jre-resolute` (formerly `eclipse-temurin:26-jre-noble`).
- ISSUE-2674 TMail RabbitMQ consumers and dead letter queues (event bus partitions, TWP settings, SaaS subscriptions, TWP user deletion) are reported by the James `RabbitMQConsumers` and `RabbitMQDeadLetterQueues` health checks.
- ISSUE-2691 `Forward/set` accepts partial patches.
- ISSUE-2692 `Label/set` removes a label colour with `color: null`.
- ISSUE-2693 `Filter/get` output is a valid `Filter/set` input; mismatching `condition` and `conditionGroup` is a request level `invalidArguments` error.

#### Fixes

- [FIX] RAG: send the email metadata to OpenRAG as an `email` object (`subject`, `preview`) instead of dotted `email.*` keys, and add `created_at` (the internal date of the message).
- [FIX] `objectstorage.s3.ifNoneMatch.enable` is now honored by the TMail S3 blob store.
- [FIX] Search: a single unbalanced double quote no longer breaks subject search.
- [FIX] Support Microsoft Send-By in ORGANIZER validation prior to ITIP processing.
- [FIX] Calendar replies to an invitation for a single occurrence of a recurring event, sent without its master event, no longer fail.
- ISSUE-2682 Register `PopulateEmailQueryViewListener` in the memory server `listeners.xml`.

## [1.0.21.1] - 2026-09-17

Changes since 1.0.20, including the 1.0.21 tag.

### James

#### Added

- JAMES-4225 Cassandra schema version 16: backfill message metadata in `messageIdTable` and `imapUidTable`. Distributed deployments with an older schema version must run the migration through WebAdmin.
- JAMES-4227 Optionally configure the JMAP preview length with `james.jmap.preview.length` (default: 256 characters).
- JAMES-4215 Optional Kerberos realm-to-mail-domain mapping for GSSAPI authentication.
- JAMES-4219 Optional customization of selected SMTP replies.
- [ENHANCEMENT] Disable JMAP WebPush with `webpush.enabled=false` (enabled by default).
- JAMES-4222 Optional unordered S3 listings for Ceph RADOS Gateway with `james.s3.rados.allow.unorder=true`.
- [ENHANCEMENT] WebAdmin: find a dead-lettered event by `eventId` across groups.
- [ENHANCEMENT] SMTP accounts declared in `ConfigurationAuthHook` can opt into sending on behalf of users with `allowUseOtherIdentity` (defaults to `false`).

#### Fixes

- [FIX] PostgreSQL: initialize the HSTORE extension correctly.
- [FIX] Reject OIDC tokens that introspection reports as inactive.
- [FIX] Cassandra 5 compatibility for timestamps and LZ4 compression options.
- [FIX] IMAP: preserve a pipelined command following a literal and improve resource handling.
- [FIX] JMAP downloads: sanitize an empty content type.
- [FIX] SMTP: accept MAC addresses in HELO arguments.
- [FIX] Ignore malformed ICS property values and prevent `IsSMIMESigned` from treating PGP/MIME signatures as S/MIME.

#### Enhancements

- JAMES-4224 New blob IDs default to 128 bits of entropy when `james.blobid.entropy` is unset; existing blobs remain readable. Set it to `256` to retain the former format.
- [ENHANCEMENT] Cassandra no longer writes the unused `messagev3.bodyOctets`, `messageIdTable.flagUser` and `imapUidTable.flagUser` columns. Dropping them is optional after all nodes are upgraded.
- [PERF] Parse Tika content on a parallel scheduler and optionally use native TLS with the Cassandra driver.

#### Upgrades

- [UPGRADE] ActiveMQ Artemis 2.55.0 → 2.56.0.
- [UPGRADE] Netty 4.1.132 → 4.1.135, MIME4J 0.8.14 → 0.8.15 and Cassandra Java driver 4.19.1 → 4.19.3.

### TMail

#### Added

- ISSUE-2608 Optional S3 bucket sharding for Ceph/RADOS deployments, configured with `tmail.blobstore.shards` in `blob.properties`. Sharding is disabled by default and requires a stable bucket layout from the start.
- Migration proxy: IMAP `AUTHENTICATE PLAIN` support.
- ISSUE-2576 Migration proxy: optional Kerberos/GSSAPI mode uses backend administrator delegation and requires verified backend TLS by default; password authentication remains the default mode.
- ISSUE-2585 Migration proxy: when configured with RabbitMQ, consume migration switch events to mark users migrated and disconnect their IMAP sessions, honoring configured queue arguments.
- WebAdmin: list a domain's tasks with `GET /domains/{domain}/tasks`, optionally filtered by status.
- ISSUE-2605 Optional `EnrichACLListener` qualifies local-part-only ACL entries with the mailbox owner's domain.
- [ENHANCEMENT] Bundled Mongolian (`mn`) templates for delivery status notifications and calendar replies; mounted configurations can opt in by adding `mn` to their supported languages.

#### Fixes

- [FIX] Avoid OpenSearch version conflicts when migrating contacts during a username change.

#### Enhancements

- [FIX] Limit DAV error response text in logs and expose it in the `sabreResponse` MDC field.
- ISSUE-2619 Avoid caching duplicated header blobs in the BlobId list DAO.
- [ENHANCEMENT] `UnauthenticatedBlobAccess/set` now returns `validUntil` alongside each created token.

## [1.0.20] - 2026-08-23

### James

#### Added

- JAMES-4210 Protocol-neutral SASL SPI: pluggable, per-server SASL mechanisms for IMAP, SMTP, POP3 and ManageSieve
- JAMES-4215 Optional SASL GSSAPI (Kerberos) mechanism
- JAMES-4215 Make the SMTP maximum line length configurable
- JAMES-4195 JMAP OIDC authentication, with a Redis backed token cache and a backchannel logout route
- JAMES-4216 Allow HTML templating for overquota emails
- JAMES-4209 Distributed app content recovery runner
- [ENHANCEMENT] Optional stricter RRT checks in `ValidRcptHandler` upon email reception
- [ENHANCEMENT] WebAdmin: default to auto-generated credentials, backed by a Guice bean for the default password generation value
- [ENHANCEMENT] Add an `autoMerge` mode (defaults to false) to `SolveMailboxInconsistencies`

#### Fixes

- [FIX] S3: the fallback bucket should not apply the bucket prefix
- [FIX] ManageSieve: adhere to the filename syntax and better validate script names in `SieveFileRepository`
- JAMES-4210 ManageSieve commands after STARTTLS should work
- JAMES-4218 IMAP: selection should reset applicable flags, APPEND should trigger flag unsolicited notifications
- [FIX] IMAP: EXAMINE should honor its read-only promises
- [FIX] IMAP: rare NPE within processor error handling
- [FIX] Handle partial rows in `attachmentV2`
- [FIX] Task manager: tolerate failures for additional information, allow canceling tasks with a truncated history, purge stalled tasks upon cleanup, and handle a missing Cassandra history like Postgres does
- [FIX] Cassandra event store: read snapshots with a single row and include the snapshot in the event batch
- [FIX] `CassandraMailRepository` should be more resilient to extra large mail repositories
- [FIX] `ClearMailRepository` should count only once
- [FIX] Avoid a 500 upon mail repository download
- [FIX] Include more IP ranges in WebPush target validation
- [FIX] Prevent potentially blocking calls upon uploads
- [FIX] JMAP `DownloadRoutes`: avoid a noisy benign `IllegalStateException` upon mid-stream errors
- [FIX] `ICALAttributeDTO` should sanitize an invalid dtstamp
- [FIX] `MessageManager::setFlags` should support overlapping ranges
- JAMES-4214 Pass the message rather than an `InputStream` so that several body parts can be read
- [FIX] RabbitMQ: allow disabling the notification queue auto-delete in favor of `x-expires`
- [FIX] Cassandra folder rename: base decisions on a truth table, use SERIAL for the initial picture, and upfront read the mailbox and its children
- [FIX] User rename: handle submailbox edge cases, simplify the rename dance when the destination exists, and return the correct quota when the target address is not empty
- [FIX] `SolveMailboxInconsistencies`: run several times until convergence, address all possible failures, leverage strong consistency, and recover from duplicated or failed `mailboxPathV3` registrations
- [FIX] Account for consistency choices within `SolveMessageInconsistenciesService` and `RecomputeMailboxCountersService`
- [FIX] Cross domain RRT was listing non existing addresses
- [FIX] Prevent PostgreSQL pool poisoning
- [FIX] `findNonPersonalMailboxes`: handle null rights
- [FIX] `StoreMailboxManager::renameSubMailboxes` should change the namespace
- [FIX] Quote usernames correctly

#### Enhancements

- [ENHANCEMENT] Prevent FETCH fragmentation
- [METRICS] Measure LWT time for UID and ModSeq
- [AUDIT TRAIL] Log the allocated messageId
- [DOCUMENTATION] Provide backup guidance

#### Upgrades

- [UPGRADE] ActiveMQ 6.2.6 → 6.2.7 and Artemis 2.53.0 → 2.55.0 (fixes several CVEs)
- [UPGRADE] RabbitMQ amqp-client 5.25.0 → 5.33.1
- [UPGRADE] jsoup 1.20.1 → 1.23.1. Note that null characters (`\0`) in HTML are now replaced or removed during tokenization rather than preserved.
- Bump `org.postgresql:postgresql` to latest

### TMail

#### Added

- ISSUE-2556 JMAP upload from URL extension: specification, implementation, Guice bindings for all TMail applications, contract tests and documentation. Opt-in through `upload.from.url.enabled`.
- New **migration proxy** application: an IMAP front proxy routing each user to the legacy or to the new backend during a migration, closing IMAP sessions upon migration. Docker images are published, and it is documented.
- ISSUE-2570 Allow not deduplicating in transit blobs, so that mails in transit do not outlive their processing (`mailprocessing.deduplication.enabled=false`)
- ISSUE-2405 Team mailbox migration via scoped IMAP login
- ISSUE-2515 WebAdmin routes to manage mailing lists (read and write)
- ISSUE-2488 Ease the configuration of the mailing list DN
- ISSUE-2464 OBM mailing list: handle the `externalContactEmail` attribute
- [ENHANCEMENT] Support subaddressing for LDAP mailing lists
- ISSUE-2536 WebAdmin: expose the sum of quota, globally and per domain
- ISSUE-2479 WebAdmin: `POST /users?action=reindex` to reindex all users
- ISSUE-2375 WebAdmin tasks to provision the email templates of a reference account into the `Templates` mailbox of a user or of every user of a domain
- ISSUE-2436 New `IsDmarcReportWithIssues` and `IsDmarcReportWithoutIssues` mailet matchers
- Scribe: a dedicated AI chat completion client and its own configuration (`scribe.url`, `scribe.token`), decoupled from the RAG configuration
- ISSUE-2514 Restrict Scribe and the AI label classifier to paying SaaS users through the `applyWhen` filter (`com.linagora.tmail.saas.filter.SaaSPayingUser`)
- ISSUE-2574 Set a distinct `User-Agent` header for DAV clients
- JAMES-4210 Adopt the shared James SASL SPI for TMail IMAP and SMTP, with TMail PLAIN SASL defaults
- Allow sending from, and accepting emails for, aliases of team mailboxes

#### Fixes

- ISSUE-2407 Naming strategy isolation for the event bus notification path: a notification is now only published onto the channels of the event bus that dispatched it
- ISSUE-2508 Downgrade `CalDavCollect` parse failures to WARN
- ISSUE-2456 Close TMail AMQP consumers upon shutdown
- ISSUE-2556 Redact sensitive tokens from remote URLs upon logs
- [FIX] `IllegalStateException` when a download stream fails after commit
- [FIX] `IndexOutOfBoundsException` in `DownloadRoutes` for multi-mailbox messages
- [FIX] `UnsupportedOperationException` when copying calendars with custom `X-` properties
- [FIX] Calendar copy should preserve the timezone binding
- [FIX] NPE in `FirebasePushListener` when the messaging error code is null
- [FIX] `AmqpUri`: `setUri(URI)` no longer throws `URISyntaxException`
- [FIX] Harden Sent contact indexing
- JAMES-4210 Fix a startup race between the Redis binding and the pub/sub subscription

#### Enhancements

- ISSUE-2462 Reuse the James JMAP OIDC authentication implementation. The TMail configuration keys, challenge realm, Redis key prefixes and backchannel logout route are preserved.
- [ENHANCEMENT] `CalDavCollect`: take RRT into account to check the user
- [ENHANCEMENT] WebAdmin: `password.generate` defaults to `false`, preserving the historical TMail behaviour despite the James default change
- [ENHANCEMENT] AI: `openrag.ssl.trust.all.certs` and `scribe.ssl.trust.all.certs` now default to `false` (secure by default)
- [ENHANCEMENT] AI: reorganize the AI packages while keeping the historical fully qualified class names for `AIBaseModule`, `RagDeletionModule`, `LlmClassifierListener`, `RagListener`, `AIBotMailet` and `RecipientsContain`
- [ENHANCEMENT] Allow configuring the SaaS subscription queue names
- ISSUE-2556 Bound the remote decompressor allocation
- ISSUE-2437 Better document the JMAP ecosystem endpoint
- [REFACTOR] Introduce `ManagedRabbitMQConsumer`

## [1.0.19] - 2026-06-08

### James

#### Added

- JAMES-4209 CassandraMessagesDAOV3: optionally write recovery infos
- JAMES-4204 WebAdmin route to restore a mailbox from a backup zip file (with a `force` parameter)
- JAMES-4205 Create default mailboxes after OIDC login
- Support StartTLS, SSL and Proxy protocol for LMTP
- [ENHANCEMENT] Attribute for forwarded mail

#### Fixes

- JAMES-4207 MANAGESIEVE: do not announce capabilities after authentication
- JAMES-4206 Don't log a stacktrace on every ManageSieve logout
- [FIX] Quota recomputation should trigger a `QuotaUpdate` event
- [FIX] MOVE/COPY should not exceed batch size in published events
- Implement negative ACL for JMAP

#### Enhancements

- JAMES-4212 Use a string-based representation for groups
- [ENHANCEMENT] Reduce WebAdmin validation boilerplate
- [ENHANCEMENT] Log stacktraces in DEBUG mode for protocol level failures

#### Upgrades

- [UPGRADE] ical4j 4.1.1 → 4.2.5
- [UPGRADE] commons-text 1.13.1 → 1.15.0
- [UPGRADE] commons-configuration2 2.12.0 → 2.15.0

### TMail

#### Added

- ISSUE-2346 Unauthenticated blob access
- ISSUE-2411 WebAdmin routes to manage JMAP settings (CRUD) and a settings statistics report
- ISSUE-2374 New `SuspiciousDisplayName` and `SuspiciousDomainInDisplayName` mailet matchers (anti-phishing)
- ISSUE-2383 Support signature templates with the combined user repository

#### Fixes

- ISSUE-2407 Do not dispatch Label events on the notification bus
- ISSUE-2391 `CalDavCollect` should not log an error upon malformed organizer
- [FIX] Use the `{{input}}` placeholder for the remote LLM prompt
- [FIX] `RedisOidcToken`: correctly `setReadFrom` for cluster topology

#### Enhancements

- [ENHANCEMENT] Add a Gaussian date decay to the default search sort in order to favour recent messages (distributed, opt-in)
- [ENHANCEMENT] Configurable language for on-prem deployments
- ISSUE-2407 Logs now include the event bus name
- ISSUE-2347 Allow to configure the Redis commands timeout

## [1.0.18] - 2026-05-07

### James

#### Added

- JAMES-4203 Identity events: events are now emitted on identity create/update/delete, enabling reactive integrations via `CustomIdentityDAO`
- JAMES-3893 Allow deleting identities via WebAdmin
- JAMES-4200 ActiveMQ: configuration option to adjust usage limit (`activemq.usageLimit`)

#### Fixes

- JAMES-4193 Correct BoringSSL TLS 1.3 cipher suite sanitizing that inadvertently disabled TLS 1.3
- JAMES-4182 Fix a blocking call in `CassandraAttachmentMapper::loadAttachmentContent`
- [FIX] Improve leak management when an error occurs during blob operations

#### Enhancements

- [ENHANCEMENT] `LeakAware`: explicit resource naming for better auditability of resource leaks
- JAMES-4182 ZstdBlobStoreDAO: new blob store implementation using Zstd compression (S3, file, Cassandra, Postgres backends)
- JAMES-4202 OpenSearch: group single UID clauses into a single term query for better performance
- JAMES-4123 Improvement for deleted message search override: handle the `ALL` criterion

#### Upgrades

- [UPGRADE] Netty 4.1.126.Final → 4.1.132.Final (CVE-2025-67735)
- [UPGRADE] ActiveMQ 6.2.4 → 6.2.5 (CVE-2026-41044, CVE-2026-41043, CVE-2026-40466)
- [UPGRADE] Spark Java 3.0.2 → 3.0.4 (CVE-2026-1605)
- [UPGRADE] MIME4J 0.8.13 → 0.8.14
- [UPGRADE] RSpamD 3.12.0 → 3.14.3
- [UPGRADE] kvrocks 2.12.1 → 2.15.0
- Bump `org.postgresql:postgresql` to latest

### TMail

#### Added

- ISSUE-2325 Domain-based signature engine: webadmin routes to manage per-domain signature templates, Cassandra and Postgres repository implementations, Guice wiring, flexible `IdentityProvisionListener` templates, and full documentation
- ISSUE-2325 Webadmin routes to modify all signatures of domain users at once
- ISSUE-2265 IMAP extension for Identity: expose identity email address in IMAP metadata via `IdentityMetadataListener`; avoid provisioning inbox on identity delete
- ISSUE-2351 `RestrictiveCalDavCollectIntegration`: restrictive CalDAV collection integration tests
- ISSUE-1216 Webadmin: Multi-tenant friendly tasks
- ISSUE-1180 User Data Tiering via tasks
- ISSUE-2327 Leverage optional URL loading for label categorization

#### Fixes

- ISSUE-2331 Fix `KeywordQueryView` with Row-Level Security (RLS) in Postgres
- ISSUE-2377 `TmailLocalDelivery` mailet now supports `onMailetException`
- ISSUE-2350 `CalendarEvent/reply`: be resilient when the referenced event is missing
- [FIX] `CalendarEvent/reply`: warn upon cancelled events
- [FIX] `CalendarEvent/parse`: be lenient on malformed addresses
- [FIX] Limit amount of collected contacts and improve parallelism
- ISSUE-2322 Fix flaky `shouldRemoveAllEmailsFromSearchEngineWhenCollectedContactWithMultipleEmailsIsDeleted` test

#### Enhancements

- ISSUE-5550 Improve RabbitMQ dead lettering
- [ENHANCEMENT] Avoid collecting spam contacts
- ISSUE-1227 Add alignment validation for `CalDavCollect`
- Bind `PopulateKeywordEmailQueryViewTask` module for Postgres app

#### Upgrades

- Switch to JDK 25
- [UPGRADE] netty-tcnative 2.0.65.Final → 2.0.77.Final

## Unspecified

- Renamed listener from `[LlmMailPrioritizationClassifierListener]` to `[LlmMailClassifierListener]` for clarity (#2136)

### Added
- ISSUE-1 Add a memory server application
- ISSUE-6 Produce simple docker images with JIB
