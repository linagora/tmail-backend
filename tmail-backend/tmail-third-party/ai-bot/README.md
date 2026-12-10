# AIBot third party

We provide a mailet extension for OpenAI-compatible APIs integration. The goal is to provide a mail bot at e.g. `gpt@example.com` that replies to users' questions.

## Requirements

Before getting started, make sure you have:
1. **An OpenAI-compatible API** with:
   - A valid API key
   - An API endpoint URL
2. **A suitable LLM model** for your use case

## Backward-Compatible Fully Qualified Class Names

The following classes were renamed as part of code refactoring. Backward-compatible wrappers are provided so that existing configurations continue to work without modification.

| Old FQDN (deprecated, but still works) | New FQDN (recommended) |
|---|---|
| `com.linagora.tmail.mailet.conf.AIBaseModule` | `com.linagora.tmail.common.AIBaseModule` |
| `com.linagora.tmail.mailet.conf.RagDeletionModule` | `com.linagora.tmail.rag.RagDeletionModule` |
| `com.linagora.tmail.mailet.AIBotMailet` | `com.linagora.tmail.aibotreplier.AIBotMailet` |
| `com.linagora.tmail.mailet.RecipientsContain` | `com.linagora.tmail.aibotreplier.RecipientsContain` |
| `com.linagora.tmail.mailet.rag.RagListener` | `com.linagora.tmail.rag.listener.RagListener` |
| `com.linagora.tmail.mailet.rag.RagDeletionListener` | `com.linagora.tmail.rag.listener.RagDeletionListener` |
| `com.linagora.tmail.listener.rag.LlmMailClassifierListener` | `com.linagora.tmail.classifier.listener.LlmMailClassifierListener` |
| `com.linagora.tmail.listener.rag.LlmMailBackendClassifierListener` | `com.linagora.tmail.classifier.listener.LlmMailBackendClassifierListener` |

# The old class names are marked as `@Deprecated` they are  still supported .

## Configuration Files

### API configuration

LLM-specific settings are centralized in the `ai.properties` file, to be placed into the `/root/conf/` directory.

Sample `ai.properties` configuration:
```properties
apiKey=demo
model=lucie
baseURL=https://chat.lucie.example.com
ai.jmap.capability.applyWhen=com.linagora.tmail.saas.filter.SaaSPayingUser
```

**Parameter explanation:**

* `apiKey`: The API key for accessing the LLM API service.
* `baseURL`: Required. The URL of an LLM API compatible with OpenAI, e.g. https://ai.linagora.com/api (for OpenAI itself, https://api.openai.com/v1). The mail of the users and the API key are sent to it, so it must be an `https` URL: a blank value or an `http` URL fails the startup.
* `baseURL.allowHttp`: Optional, defaults to `false`. Set it to `true` to accept an `http` `baseURL`, for instance a local LLM server on a trusted network.
* `model`: The identifier of the LLM that generates the replies. Defaults to `gpt-4o-mini`.
* `timeout`: Optional, duration, defaults to 10 seconds. Timeout for LLM requests.
* `maxConcurrentCalls`: Optional, defaults to `5`. Maximum number of model calls in flight on a node, users together: label classification, reply suggestions and AI bot replies. Scribe relay requests (`/ai/v1/chat/completions`) are not counted. The calls beyond it wait for a call in flight to end. A call waiting for three times `timeout` fails. A sent call receiving no token for three times `timeout`, from its sending or its last token, fails and frees its place: a streamed answer lasts as long as tokens keep coming.
* `modelCacheSize`: Optional, defaults to `1000`. A model, and its HTTP client, is built per user and kind of call: number of them kept to reuse their connections.
* `ai.jmap.capability.applyWhen`: Optional, fully qualified class name of an `ApplyWhenFilter` implementation that determines which users are eligible for the AI bot JMAP capability and ChatCompletion route. If not set, defaults to `com.linagora.tmail.james.jmap.event.ApplyWhenFilter$Always` (all authenticated users are eligible). For SaaS deployments, use `com.linagora.tmail.saas.filter.SaaSPayingUser` to restrict access to paying users only, or `com.linagora.tmail.saas.filter.SaaSScribeEnabled` to require the `ai.scribe` feature in the user's (or else its domain's) SaaS subscription. Custom implementations must implement the `com.linagora.tmail.james.jmap.event.ApplyWhenFilter` interface.

#### Per-user accounting through the deployment's AI gateway

Every model call names the user it is counted against, so that the deployment's AI gateway (LiteLLM) can enforce per-user
quotas. Pointing `baseURL` (and Scribe's `scribe.url`) at the gateway and using the key the gateway issued to Twake Mail
as `apiKey` (and `scribe.token`) is all it takes.

Each request sent to the model carries:

* the body field `user` and the header `x-litellm-customer-id`: `email:<the address of the user>`. HTTP header values must be ASCII: for an internationalized address, the header is omitted and only the body field `user` names the user;
* the headers `x-twake-service-detail` (the kind of call) and `x-twake-initiator` (whether a person asked for it):

| Call | Kind | Initiator | User |
|------|------|-----------|------|
| Label classification of a delivered mail | `mail.classifier` | `system` | the recipient |
| JMAP reply suggestion (`AiBot/Suggest`) | `mail.suggestion` | `user` | the JMAP user |
| Scribe relay (`/ai/v1/chat/completions`) | `mail.scribe` | `user` | the JMAP user |
| AI bot mailet | `mail.bot` | `user` | the sender of the mail |

The Scribe relay also writes the kind and the initiator in the `metadata` object of the request body, as `service_detail`
and `initiator`, replacing the ones the client sent, and replaces any `user` the client sent. The gateway takes the
`metadata` of the body over the headers when it gets both. The other calls can not set the body `metadata` yet
(langchain4j 0.36), hence the headers. The AI bot ignores mails without sender.

#### Per-user AI quotas

The gateway refuses a call once the user it is counted against has used up a quota: status 429, a `Retry-After`
header and an error of type `ai_quota_exceeded` naming the window that blocks (`session`, `week`, `month`, `year` or
`organization`) and the instant it resets, in UTC (or only the fixed message `AI usage limit reached: <window> window.
It resets at <instant>.`). Twake Mail tells such a refusal apart from the other errors, the rate limit of a provider
included:

* `AiBot/Suggest` answers an error of type `ai_quota_exceeded`, with the `window`, `resetsAt` and a `description`, for
  the client to word the refusal in the language and the timezone of the user:

```json
["error", {
  "type": "ai_quota_exceeded",
  "window": "week",
  "resetsAt": "2026-12-13T23:00:00Z",
  "description": "AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z."
}, "c1"]
```

* the AI bot replies to the sender, and only to the sender, which limit is reached and when it resets, in English and
  in UTC;
* the Scribe relay passes the refusal of the gateway on as it is;
* the label classifier, background work counted against the recipient, leaves the mail unclassified: the refusal is
  logged, and the classification is not retried.

For testing purposes only, you can use the langchain4j demo API with `baseURL=http://langchain4j.dev/demo/openai/v1`, `baseURL.allowHttp=true`, the `gpt-4o-mini` model and the `demo` API key. Never point real mail to it: it is a third party server, reached in clear text.

#### Sanity check

Verify your configuration with the following command:

```bash
curl <baseURL>/chat/completions \
  -H "Authorization: Bearer <apiKey>" \
  -H "Content-Type: application/json" \
  -d '{
    "model": "<model>",
    "messages": [
      {
        "role": "system",
        "content": "You are a helpful assistant."
      },
      {
        "role": "user",
        "content": "Why is the sky blue?"
      }
    ]
  }'
```

### Mailet configuration

Modify the `mailetcontainer.xml` file by adding the following lines:

```xml
<processor state="local-delivery" enableJmx="true">
    <matcher name="aibot-allowed" match="org.apache.james.mailetcontainer.impl.matchers.And">
        <!-- Only answer to local users -->
        <matcher match="SenderIsLocal"/>
        <matcher match="com.linagora.tmail.aibotreplier.RecipientsContain={your bot address here}"/>
    </matcher>

    ...
    <mailet match="All" class="com.linagora.tmail.mailets.TmailLocalDelivery">
        <consume>false</consume>
    </mailet>

    <!-- Put the AIBotMailet after LocalDelivery so the GPT reply would come after the asking question -->
    <mailet match="aibot-allowed" class="com.linagora.tmail.aibotreplier.AIBotMailet">
        <botAddress>{your bot address here}</botAddress>
    </mailet>
    <mailet match="All" class="Null"/>
</processor>
```

where `botAddress` is the email address used to send replies generated by the LLM.

### LlmMailPrioritizationClassifierListener

The `LlmMailPrioritizationClassifierListener` is a mailbox listener that analyzes newly delivered emails and determines the appropriate user and system labels for it. Once a label matches the listener automatically  adds the `Label-ID` keyword to the message. This allows email clients to easily classify their emails.

The objective is to automatically categorize incoming emails using a flexible labeling system powered by a Large Language Model (LLM).

Given:

* A list of labels with descriptions
* The content of an email

The LLM determines which labels are relevant and attaches them to the email keywords.
The LLM used for classification is configurable via the ai.properties file.

### Label Types
The system supports two categories of labels:

1. User Labels:
   User labels are the mailbox labels: Defined and managed by end users, Fully customizable and Used for personal organization.

Examples: `AI`, `newsletter`, `finance`
2. System Labels:
   System labels are defined by system administrators ,not editable by users , used for standardized behaviors

Current system labels:

`action-needed` : Indicates that the email requires user attention

#### Configuration

The listener supports two optional parameters:

- **systemPrompt** – Overrides the default system prompt used when asking the LLM to classify the message.
- **maxBodyLength** – Maximum number of characters from the email body included in the LLM prompt (default: 4000). Longer bodies are truncated to prevent exceeding model limits.

#### Sample configuration

```xml
<listeners>
    <listener>
        <class>com.linagora.tmail.classifier.listener.LlmMailClassifierListener</class>
        <configuration>
            <!-- Optional custom system prompt -->
            <systemPrompt>You are an email triage assistant. Return YES or NO only.</systemPrompt>
            <!-- Optional body truncation limit -->
            <maxBodyLength>4000</maxBodyLength>
        </configuration>
    </listener>
</listeners>
```

This listener requires the LLM configuration from `ai.properties` to be correctly set (API key, model, endpoint, etc.).

** Structured logging for review**

When enabled, the AI classifier emits structured logs containing the following information for each email classification:

- **sender**: Email sender address
- **user**: Recipient user address
- **subject**: Email subject line
- **decision**: Classification result (`YES` if action required, `NO` if not)
- **labels suggested**: List of labels suggested by the LLM
- **preview**: First 255 characters of the email content analyzed

This logging mode is useful for reviewing and auditing the classifier's decisions during testing and production deployment.

=== Enable Review Logging

To enable structured logging, add the following property to `jvm.properties`:

```properties
# Enable structured logging for AI mail prioritization review
# Defaults to false
tmail.ai.needsaction.relevance.review=true
```

### Dual Labeling for LLM Predictions Audit

The LLM classifier supports an optional dual labeling mode for tracking classification accuracy. When enabled, each predicted label is applied twice:
- Once with the original label name (e.g., `needs-action`)
- Once with a `-save` suffix (e.g., `needs-action-save`)

This allows you to:
- Compare LLM predictions against user corrections
- Track classification accuracy over time
- Audit LLM performance in production

#### Enable Dual Labeling

To enable dual labeling, add the following property to `jvm.properties`:

```properties
tmail.ai.dual.labeling.enabled=true
```

#### How It Works

When dual labeling is **disabled** (default):
1. LLM predicts labels: `["needs-action", "urgent"]`
2. System applies: `["needs-action", "urgent"]` as flags on the email

When dual labeling is **enabled**:
1. LLM predicts labels: `["needs-action", "urgent"]`
2. System applies: `["needs-action", "needs-action-save", "urgent", "urgent-save"]`
3. Users can modify the original labels in their email client
4. The `-save` labels remain unchanged as the original predictions
5. Later analysis can compare predictions vs. user corrections

This enables post-hoc analysis of prediction accuracy without affecting the user experience.

## Starting the AIBot

###  Clean Install (In-Memory)

The following steps will start the AIBot extension in memory, without rate-limiting.

1. **Compile the extension**

    Build the extension JAR with Maven:

    ```bash
    mvn clean install -DskipTests --am --pl :tmail-ai-bot
    ```

2. **Plug the extension in your TMail application**

      - Copy the generated JAR `target/tmail-ai-bot-jar-with-dependencies.jar` in the `/root/libs/` directory of your TMail application.
      - Declare the plugin in the `extensions.properties` file
          ```bash
          guice.extension.module=com.linagora.tmail.common.AIBaseModule,com.linagora.tmail.jmap.aibot.AiMethodModule
          ```

3. **Run the server**

    Use the following Docker command to run AIBot in memory. Make sure that you have modified the configuration files in the `sample_conf/` directory before running:

    ```bash
    docker run \
      --mount type=bind,source="$PWD/sample_conf/jwt_publickey",target="/root/conf/jwt_publickey" \
      --mount type=bind,source="$PWD/sample_conf/jwt_privatekey",target="/root/conf/jwt_privatekey" \
      --mount type=bind,source="$PWD/sample_conf/mailetcontainer.xml",target="/root/conf/mailetcontainer.xml" \
      --mount type=bind,source="$PWD/sample_conf/ai.properties",target="/root/conf/ai.properties" \
      --mount type=bind,source="$PWD/sample_conf/extensions.properties",target="/root/conf/extensions.properties" \
      --volume "$PWD/target/tmail-ai-bot-jar-with-dependencies.jar:/root/libs/tmail-ai-bot-jar-with-dependencies.jar" \
      linagora/tmail-backend-memory
    ```
### Command with RAG System Integration
> ⚠️ **Disclaimer:** This feature is currently a work in progress and may be subject to changes or improvements. Use it for testing or development purposes only until it is finalized.
To enhance context understanding, AIBot can be extended with a RAG (Retrieval-Augmented Generation) system. This system handles all emails in the mailbox except those in the trash or spam folders.

To enable RAG, you need to mount a configuration file called listeners.xml, which contains the RAG listener:
```xml
<listeners>
   <listener>
      <class>com.linagora.tmail.rag.listener.RagListener</class>
   </listener>
</listeners>
```

An optional `<configuration><applyWhen>` element restricts indexing to the users an `ApplyWhenFilter` accepts, on top of
their `ai.rag.enabled` setting. For SaaS deployments, `com.linagora.tmail.saas.filter.SaaSRagEnabled` requires the
`ai.rag` feature in the user's (or else its domain's) SaaS subscription.

To enable Rag deletions add the following guice module in `extensions.properties`:

```properties
guice.extension.module=...,com.linagora.tmail.rag.RagDeletionModule
```

You need to also add the following keys in `ai.properties` file:

```properties
openrag.url=https://ragondin.linagora.com
openrag.token=fake-token
openrag.ssl.trust.all.certs=false
openrag.partition.pattern={localPart}.twake.{domainName}
```

**Parameters explanation:**

* `openrag.url`: The URL to access the OpenRAG server. Mandatory.
* `openrag.token`: The token for authorization access to the OpenRAG server. Mandatory.
* `openrag.ssl.trust.all.certs`: Bypass OpenRAG ssl certificate validation or not. Optional, defaults to `false` (secure by default). Set to `false` only for local/test deployments with self-signed certificates.
* `openrag.partition.pattern`: Partition pattern for OpenRAG listener. It must contain either both `{localPart}` and `{domainName}`, or `{workspace}`. Optional, defaults to `{localPart}.twake.{domainName}`.
* `openrag.partition.fallback.pattern`: Only used with a `{workspace}` pattern: partition pattern for the users without a workspace. It must contain `{localPart}` and `{domainName}`, and not `{workspace}`. Optional, defaults to `{localPart}.twake.{domainName}`.
* `openrag.partition.workspace.ldap.attribute`: Only used with a `{workspace}` pattern: LDAP attribute of the user entry holding the URL of their Twake Workplace instance. Optional, defaults to `twakeWorkspaceUrl`.

##### Indexing mails in the user's Twake Workplace partition

Twake Assistant (cozy-stack) searches a single OpenRAG partition per user, named after the host of the user's Twake Workplace
instance, e.g. `alice.workplace.example`. That host can not be derived from the mail address, so it is read from the user's
LDAP entry instead:

```properties
openrag.partition.pattern={workspace}
openrag.partition.workspace.ldap.attribute=twakeWorkspaceUrl
```

`{workspace}` is replaced by the host of the URL held by the `openrag.partition.workspace.ldap.attribute` attribute
(e.g. `https://alice.workplace.example/` gives `alice.workplace.example`). The user entry is looked up with the settings of
the LDAP users repository (`usersrepository.xml`), which is thus required. Users whose entry has no such attribute are indexed
in the partition given by `openrag.partition.fallback.pattern`.

Upon deletion, documents are removed from both the workspace partition and the fallback partition, so that mails indexed
before the user got a workspace are cleaned up as well. As users of a workspace share its partition, a document is kept
while another user of the same partition still holds the message. Note that changing the workspace URL of a user does not
migrate already indexed documents: those remain in the former workspace partition.

The RagListener is responsible for processing mailbox events. It is designed to listen for messages being added to a mailbox, at which point it extracts the message content and sends it to the RAG database for indexing and future retrieval. It also listens for message deletion events to remove the corresponding content from the RAG database.

The RagListener will process the text content of new incoming emails and update the RAG database accordingly.

#### User Settings

Users can enable or disable the RAG feature through JMAP settings:

- **Setting Key**: `ai.rag.enabled`
- **Values**: `true` (enabled) or `false` (disabled)
- **Default**: `false` (disabled by default to collect explicit user consent)

When disabled, the listener will not process any emails for that user.

Older received emails are not pushed to the database for now.

#### Removing the user's documents

With `com.linagora.tmail.rag.RagDeletionModule`, the documents of a user are removed from OpenRAG, whatever their
`ai.rag.enabled` setting:

- when one of their messages is deleted;
- when they turn `ai.rag.enabled` from `true` to `false` with `Settings/set`: a `RagPurgeTask` removing all their documents is submitted;
- when their data is deleted (`POST /users/{username}?action=deleteData`): the `RagUserDeletionTaskStep` runs before their mailboxes are deleted.

OpenRAG documents can not be listed by owner, so the purge goes through the messages of the user. Documents of users
deleted before this behaviour are thus out of reach of TMail.

To remove the documents of every user whose `ai.rag.enabled` setting is off (e.g. users who opted out before this
behaviour), run the following WebAdmin task:

```bash
curl -XPOST http://ip:port/rag?action=purge
```

It returns the task id. The task details report `purgedUserCount`, `purgedMessageCount` and `failedMessageCount`; the
task is `failed` when some documents could not be removed and can then be run again.

To enable this functionality, add the following mount to your Docker command:
```bash
      --mount type=bind,source="$PWD/sample_conf/listener.xml",target="/root/conf/listeners.xml" \
```
***the final docker command to run the server with RAG listener will be looking like this:***
```bash
    docker run \
      --mount type=bind,source="$PWD/sample_conf/jwt_publickey",target="/root/conf/jwt_publickey" \
      --mount type=bind,source="$PWD/sample_conf/jwt_privatekey",target="/root/conf/jwt_privatekey" \
      --mount type=bind,source="$PWD/sample_conf/mailetcontainer.xml",target="/root/conf/mailetcontainer.xml" \
      --mount type=bind,source="$PWD/sample_conf/ai.properties",target="/root/conf/ai.properties" \
      --mount type=bind,source="$PWD/sample_conf/extensions.properties",target="/root/conf/extensions.properties" \
      --mount type=bind,source="$PWD/sample_conf/listeners.xml",target="/root/conf/listeners.xml" \
      --volume "$PWD/target/tmail-ai-bot-jar-with-dependencies.jar:/root/libs/tmail-ai-bot-jar-with-dependencies.jar" \
      linagora/tmail-backend-memory
```

### Scribe Configuration

The Scribe feature provides a JMAP endpoint for AI chat completions (`/ai/v1/chat/completions`). It is decoupled from the RAG configuration to allow using a different AI endpoint.

To enable Scribe, add the following keys in your `ai.properties` file:

```properties
scribe.url=https://chat.lucie.example.com
scribe.token=fake-token
scribe.ssl.trust.all.certs=false
```

**Parameters explanation:**

* `scribe.url`: The URL of the AI endpoint for chat completions (e.g., Mistral API). Mandatory.
* `scribe.token`: The authorization token for the Scribe AI endpoint. Mandatory.
* `scribe.ssl.trust.all.certs`: Whether to trust all SSL certificates. Optional, defaults to `false` (secure by default). Set to `true` only for local/test deployments with self-signed certificates.

**Backward compatibility:** If `scribe.token` and `scribe.url` are not provided, Scribe falls back to the legacy properties `apiKey` and `baseURL`.


### With the demo server

You can test the AIBot extension with the demo server.

Sample configuration files are located in the `demo/tmail` directory. Modify these files as needed, and proceed with the [demo instructions](../../../demo/README.md). The default bot address is `gpt@tmail.com`.

## AI tools for the assistant

The AI module exposes the tools an AI assistant can use on the user's mailbox (`list_emails`, `search_emails`,
`get_email_details`, `create_draft`,...) on `/ai/v1/tools`: `GET` lists them in the OpenAI function-calling format,
`POST` runs a tool call. See [AIToolsRoutes.adoc](AIToolsRoutes.adoc).

## Considerations for deployment

> [!NOTE] Scope of this section
> 
> AIBot is still in development phase. It lacks the robustness, scalability and security hardening required for real-world deployment.
>
> This section provides general guidance for operators who still wish to experiment with deploying AIBot in a production environment. These recommendations are **not a substitute for comprehensive security practices** and should be treated as starting points for curious readers.

<details>
  <summary>Read more...</summary>

---
The AIBot extension must be defended against [cybersecurity attacks](https://genai.owasp.org/llm-top-10/) for production deployment. Recommended configuration steps are described below.

### Rate-limiting

This section provides more details on configuring rate limits for AIBot.

#### Threat model

Rate-limiting is critical to mitigate [Denial of Service attacks on LLMs](https://genai.owasp.org/llmrisk/llm102025-unbounded-consumption/). Indeed, a malicious user could send a high volume of emails to AIBot, forcing the extension to make API requests to the LLM service for each interaction. This could lead to:

- **Server overload** on the email or the LLM provider, potentially causing service degradation or complete unavailability.
- [**Denial of Wallet**](https://www.sciencedirect.com/science/article/pii/S221421262100079X) due to API credit overconsumption, which could cause financial exhaustion and service blocking by the LLM provider.

#### Configuration

Use the [`rate-limiter` mailet](https://github.com/apache/james-project/tree/master/server/mailet/rate-limiter) from Apache James by following its setup instructions.

We suggest to add at least two rate-limiting rules in `mailetcontainer.xml` such as below:

```xml
<processor state="local-delivery" enableJmx="true">
    <matcher name="aibot-allowed" match="org.apache.james.mailetcontainer.impl.matchers.And">
        <matcher match="com.linagora.tmail.aibotreplier.RecipientsContain={your bot address here}"/>
        <matcher match="SenderIsLocal"/>
    </matcher>
    ...
    <mailet match="All" class="com.linagora.tmail.mailets.TmailLocalDelivery">
        <consume>false</consume>
    </mailet>

    <!-- Put the rate limit before AIBotMailet -->
    <mailet match="aibot-allowed" class="PerSenderRateLimit">
        <keyPrefix>AIBotPerSenderRateLimit</keyPrefix>
        <duration>1d</duration>
        <precision>1h</precision>
        <count>100</count>
        <size>100K</size>
        <exceededProcessor>tooMuchMails</exceededProcessor>
    </mailet>
    <mailet match="aibot-allowed" class="PerRecipientRateLimit">
        <keyPrefix>AIBotRecipientRateLimit</keyPrefix>
        <duration>1d</duration>
        <precision>1h</precision>
        <count>1000</count>
        <size>100K</size>
        <exceededProcessor>tooMuchMails</exceededProcessor>
    </mailet>
    <mailet match="aibot-allowed" class="com.linagora.tmail.aibotreplier.AIBotMailet">
        <botAddress>{your bot address here}</botAddress>
    </mailet>
    <mailet match="All" class="Null"/>
</processor>

<processor state="tooMuchMails" enableJmx="true">
    <mailet match="All" class="Bounce">
        <message>Rate limit exceeded!</message>
    </mailet>
</processor>
```

**Configuration explanation:**

1. **PerSenderRateLimit**

    This mailet bounds the mails _per sender_ to the bot address, which addresses Denial of Service attacks.

2. **PerRecipientRateLimit**

    This mailet bounds all the mails received by AIBot, regardless of the sender, preventing [Denial of Wallet attacks](https://genai.owasp.org/llmrisk/llm102025-unbounded-consumption/).

You must modify these values taking into account your threat model (e.g. number of email accounts used for DDoS) and LLM-specific factors such as budget, server performance and context size. Beware that the email headers add a constant factor to all mails, and the traffic volume of an email thread is quadratic with respect to its length. You may also configure [throttling](https://github.com/apache/james-project/tree/master/server/mailet/rate-limiter#throttling) if the bot answers don't need to be instantaneous.

### Controlling costs of LLM answers

LLMs can consume significant amounts of API credits, especially when generating long responses. If left unbounded, this can lead to Denial of Wallet attacks.

If you can configure the default chat parameters of your model, we recommend to set the following parameters according to your needs:

- maximum completion tokens 
- reasoning effort (if applicable)

</details>

## Troubleshooting

### No response received

1. [Verify your API configuration](#sanity-check)
2. Make sure the same bot address is used in the `aibot-allowed` matcher and in the `AIBotMailet` in `mailetcontainer.xml`

### API quota issues

Demo APIs often have usage quotas. Ensure your requests are not being rate limited due to heavy usage or automated scripts.
