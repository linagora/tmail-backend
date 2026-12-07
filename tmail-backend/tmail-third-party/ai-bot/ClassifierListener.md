# LLM Mail Prioritization Classifier Listener

The `LlmMailPrioritizationClassifierListener` is an event-driven listener that automatically analyzes incoming emails
using a Large Language Model (LLM) and assign the most relevant labels. 

When an email is classified as needing action, it is automatically tagged with the `needs-action` flag.

## Configuration

Example:

```xml

<listener>
    <class>com.linagora.tmail.classifier.listener.LlmMailClassifierListener</class>
    <configuration>
        <filter>
            <and>
                <isInINBOX/>
                <isMainRecipient/>
                <not>
                    <isAutoSubmitted/>
                </not>
                <not>
                    <isSpam/>
                </not>
            </and>
        </filter>
        <systemPrompt>
            Classify emails by selecting relevant labels from the provided list.
            Match labels whose descriptions or name align with the email's content, topic, and intent.
            Prioritize specific over generic labels.

            OUTPUT: Comma-separated labelIds (e.g., "needs-action,work" or "personal" or empty).
            Return ONLY label names. No explanations.
        </systemPrompt>
        <maxBodyLength>5000</maxBodyLength>
    </configuration>
</listener>
```

### Configuration Parameters

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `systemPrompt` | String | See DEFAULT_SYSTEM_PROMPT | Custom system prompt sent to the LLM |
| `maxBodyLength` | Integer | 5000 | Maximum length of email body to send to LLM |
| `filter` | Filter DSL | ALL | Filter rules to determine which emails to process |

#### Filter System

The filter system allows you to configure which emails should be processed by the LLM. If no filter is configured, all delivered emails are processed (equivalent to `MessageFilter.ALL`).

##### Heuristic Filters

**1. InboxFilter (`isInINBOX`)**
- Matches only emails delivered to the user's INBOX
- Useful to skip processing for emails in other folders

**2. SpamFilter (`isSpam`)**
- Matches only emails delivered to the user's Spam mailbox
- Useful to skip processing for spam emails

**3. MainRecipientFilter (`isMainRecipient`)**
- Matches only when the user is in the `To` field (not just Cc or Bcc)
- Helps prioritize emails directly addressed to the user

**4. AutoSubmittedFilter (`isAutoSubmitted`)**
- Detects auto-generated emails (per RFC 3834)
- Checks for `Auto-Submitted` header with values other than `no`
- Typically used with `NOT` to exclude automated messages

**5. HasHeaderFilter (`hasHeader`)**
- Matches emails with a specific header
- Optionally checks for a specific header value
- Useful for priority headers like `X-Priority`, `Importance`, etc.

##### Logical Operators

**1. AndFilter (`and`)**
- Matches when ALL child filters match
- Example: Email must be in inbox AND user must be main recipient

**2. OrFilter (`or`)**
- Matches when AT LEAST ONE child filter matches
- Example: Email has priority header OR user is main recipient

**3. NotFilter (`not`)**
- Inverts the result of the child filter
- Example: Exclude auto-submitted messages

### Default System Prompt

The default system prompt instructs the LLM to:
- Classify emails as needing action or not
- Consider urgency, deadlines, and required responses
- Distinguish between informational emails and actionable ones
- Respond with only `true` or `false`

## User Settings

Users can enable or disable the AI label-categorization feature through JMAP settings:

- **[New]Setting Key**: `ai.label-categorization.enabled`
- **[Old]Setting Key**: `ai.needs-action.enabled`
- **Values**: `true` (enabled) or `false` (disabled)
- **Default**: `false` (disabled by default in order to collect explicit user consent)

When disabled, the listener will not process any emails for that user, regardless of filter configuration.

## Quota of AI usage

When a quota service is configured (`quota.url` and `quota.token` in `ai.properties`, see
[the quota of AI usage](README.md#quota-of-ai-usage)), the listener asks it whether the owner of the mailbox may still
consume before it reads a mail. The mail stays unclassified when the quota service refuses. It is classified when the
quota service is down, too slow or does not answer as expected. Without a quota service, the listener asks nobody.

## Best Practices

### Recommended Configurations

1. **Production Environment**:

```xml
   <filter>
       <and>
           <isInINBOX/>
           <or>
             <isMainRecipient>true</isMainRecipient>
             <!-- user might be mentioned in a list, it may be important to process -->
             <hasHeader name="List-Id"/>
           </or>
           <not>
             <and>
               <hasHeader>List-Unsubscribe</hasHeader>
                <not><hasHeader>List-Id</hasHeader></not>
             </and>
           </not> 
           <not><isAutoSubmitted/></not>
           <not><isSpam/></not>
       </and>
   </filter>
```

## Apply When Filter: 

### SaaS Paying User Filter

`com.linagora.tmail.saas.filter.SaaSPayingUser`

The `SaaSPayingUser` filter ensures that the AI processing feature is available **only to users with an active paying SaaS subscription**.

A user is eligible for AI processing only if:

- A SaaS account exists
- The account is enabled
- The user has an active paying status

Users without a SaaS account or users with a non-paying account will not have their emails processed by the AI classifier.

```xml
<listener>
    <class>com.linagora.tmail.classifier.listener.LlmMailClassifierListener</class>
    <configuration>
        <applyWhen>com.linagora.tmail.saas.filter.SaaSPayingUser</applyWhen>
    </configuration>
</listener>

### Security Considerations

1. **Content Privacy**: Email content is sent to the configured LLM provider
2. **User Consent**: Ensure users are aware and have consented to LLM processing
3. **Settings Respect**: Always honor user preference settings