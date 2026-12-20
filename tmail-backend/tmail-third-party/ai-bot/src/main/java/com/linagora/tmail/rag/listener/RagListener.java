/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/
package com.linagora.tmail.rag.listener;

import static org.apache.mailet.base.DateFormats.RFC822_DATE_FORMAT;

import java.io.IOException;
import java.io.InputStream;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.jmap.api.model.Preview;
import org.apache.james.jmap.mime4j.AvoidBinaryBodyReadingBodyFactory;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageIdManager;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.Role;
import org.apache.james.mailbox.SystemMailboxesProvider;
import org.apache.james.mailbox.events.MailboxEvents;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.model.FetchGroup;
import org.apache.james.mailbox.model.MessageId;
import org.apache.james.mailbox.model.MessageResult;
import org.apache.james.mailbox.model.ThreadId;
import org.apache.james.mailbox.store.mail.ThreadIdGuessingAlgorithm;
import org.apache.james.mime4j.dom.Entity;
import org.apache.james.mime4j.dom.Message;
import org.apache.james.mime4j.dom.Multipart;
import org.apache.james.mime4j.message.DefaultMessageBuilder;
import org.apache.james.mime4j.stream.Field;
import org.apache.james.mime4j.stream.MimeConfig;
import org.apache.james.util.mime.MessageContentExtractor;
import org.apache.james.utils.ClassName;
import org.apache.james.utils.GuiceLoader;
import org.apache.james.utils.NamingScheme;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.inject.Inject;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.utils.DocumentId;
import com.linagora.tmail.rag.utils.LatestEmailReplyExtractor;
import com.linagora.tmail.rag.utils.Partition;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

public class RagListener implements EventListener.ReactiveGroupEventListener {
    public static class RagListenerGroup extends Group {

    }

    private static final Logger LOGGER = LoggerFactory.getLogger(RagListener.class);
    private static final String APPLY_WHEN_PATH = "applyWhen";
    public static final Group GROUP = new RagListenerGroup();

    private final MailboxManager mailboxManager;
    private final MessageIdManager messageIdManager;
    private final SystemMailboxesProvider systemMailboxesProvider;
    private final ThreadIdGuessingAlgorithm threadIdGuessingAlgorithm;
    private final JmapSettingsRepository jmapSettingsRepository;
    private final Partition.Factory partitionFactory;
    private final OpenRagClient openRagClient;
    private final ApplyWhenFilter applyWhenFilter;

    @Inject
    public RagListener(MailboxManager mailboxManager, MessageIdManager messageIdManager, SystemMailboxesProvider systemMailboxesProvider,
                       ThreadIdGuessingAlgorithm threadIdGuessingAlgorithm, JmapSettingsRepository jmapSettingsRepository,
                       Partition.Factory partitionFactory, OpenRagClient openRagClient, GuiceLoader guiceLoader,
                       HierarchicalConfiguration<ImmutableNode> configuration) {
        this.mailboxManager = mailboxManager;
        this.messageIdManager = messageIdManager;
        this.systemMailboxesProvider = systemMailboxesProvider;
        this.threadIdGuessingAlgorithm = threadIdGuessingAlgorithm;
        this.jmapSettingsRepository = jmapSettingsRepository;
        this.partitionFactory = partitionFactory;
        this.openRagClient = openRagClient;
        this.applyWhenFilter = resolveApplyWhenFilter(configuration, guiceLoader);
    }

    @Override
    public ExecutionMode getExecutionMode() {
        return ReactiveGroupEventListener.super.getExecutionMode();
    }

    @Override
    public boolean isHandling(Event event) {
        return event instanceof MailboxEvents.Added addedEvent && addedEvent.isAppended();
    }

    @Override
    public Publisher<Void> reactiveEvent(Event event) {
        if (event instanceof MailboxEvents.Added addedEvent) {
            return handleAddedEvent(addedEvent);
        }
        return Mono.empty();
    }

    private Mono<Void> handleAddedEvent(MailboxEvents.Added addedEvent) {
        return applyWhenFilter.isEligible(addedEvent.getUsername())
            .filter(Boolean::booleanValue)
            .flatMap(isEligible -> isEligible
                ? Mono.just(addedEvent)
                : Mono.empty())
            .filter(MailboxEvents.Added::isAppended)
            .filterWhen(e -> aiRagSettingEnabled(e.getUsername()))
            .filterWhen(this::isNotInRestrictedMailbox)
            .flatMap(any -> {
                LOGGER.info("RAG Listener triggered for mailbox: {}", addedEvent.getMailboxId());
                MailboxSession session = mailboxManager.createSystemSession(addedEvent.getUsername());
                return Mono.from(messageIdManager.getMessagesReactive(addedEvent.getMessageIds(), FetchGroup.FULL_CONTENT, session))
                    .flatMap(messageResult -> addDocumentToRagContext(addedEvent, messageResult, session))
                    .then();
            });
    }

    private Mono<Boolean> isNotInRestrictedMailbox(MailboxEvents.Added addedEvent) {
        return Flux.concat(
                systemMailboxesProvider.getMailboxByRole(Role.SPAM, addedEvent.getUsername()),
                systemMailboxesProvider.getMailboxByRole(Role.TRASH, addedEvent.getUsername()))
            .map(MessageManager::getId)
            .collectList()
            .map(mailboxIds -> !mailboxIds.contains(addedEvent.getMailboxId()));
    }

    private ApplyWhenFilter resolveApplyWhenFilter(HierarchicalConfiguration<ImmutableNode> listenerConfig, GuiceLoader guiceLoader) {
        return Optional.ofNullable(listenerConfig.getString(APPLY_WHEN_PATH))
            .filter(applyWhenClassName -> !applyWhenClassName.isBlank())
            .map(applyWhenClassName -> loadApplyWhenFilter(guiceLoader, applyWhenClassName))
            .orElse(new ApplyWhenFilter.Always());
    }

    private ApplyWhenFilter loadApplyWhenFilter(GuiceLoader guiceLoader, String applyWhenClassName) {
        try {
            return guiceLoader.<ApplyWhenFilter>withNamingSheme(NamingScheme.IDENTITY)
                .instantiate(new ClassName(applyWhenClassName));
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to load applyWhen filter `%s`".formatted(applyWhenClassName), e);
        }
    }

    private Mono<String> addDocumentToRagContext(MailboxEvents.Added addedEvent, MessageResult messageResult, MailboxSession session) {
        return asRagLearnableContent(messageResult)
            .doOnSuccess(text -> LOGGER.debug("RAG Listener successfully processed mailContent ***** \n{}\n *****", new DocumentId(messageResult.getMessageId())))
            .flatMap(content -> computeMetaData(messageResult, session)
                .zipWith(partitionFactory.forUsername(addedEvent.getUsername()))
                .flatMap(metaDataAndPartition ->
                    openRagClient.addDocument(
                    metaDataAndPartition.getT2(),
                    new DocumentId(messageResult.getMessageId()),
                    content,
                    metaDataAndPartition.getT1())));
    }

    private Mono<Map<String, Object>> computeMetaData(MessageResult messageResult, MailboxSession session) {
        try {
            Message mimeMessage = parseMessage(messageResult.getFullContent().getInputStream());
            String text = new MessageContentExtractor()
                .extract(mimeMessage)
                .getTextBody()
                .orElse("");

            String subject = Optional.ofNullable(mimeMessage.getSubject()).orElse("");
            String datetime = formatInstant(mimeMessage.getDate());
            // The internal date is when the message entered the mailbox, the closest thing an email has to a creation date
            String createdAt = formatInstant(messageResult.getInternalDate());
            Map<String, String> email = Map.of(
                "subject", subject,
                "preview", Preview.compute(text).getValue());

            return mimeMessageIdToMailboxMessageId(messageResult.getThreadId(), getInReplyTo(mimeMessage), session)
                .map(MessageId::serialize)
                .defaultIfEmpty("")
                .publishOn(Schedulers.parallel())
                .map(parentId -> Map.<String, Object>of(
                    "email", email,
                    "datetime", datetime,
                    "created_at", createdAt,
                    "parent_id", parentId,
                    "relationship_id", messageResult.getThreadId().serialize(),
                    "doctype", "com.linagora.email"));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String formatInstant(Date date) {
        return date == null
            ? ""
            : DateTimeFormatter.ISO_INSTANT.format(date.toInstant());
    }

    private Mono<MessageId> mimeMessageIdToMailboxMessageId(ThreadId threadId, String mimeMessageID, MailboxSession session) {
        if (mimeMessageID.isEmpty()) {
            return Mono.empty();
        }
        return threadIdGuessingAlgorithm.getMessageIdsInThread(threadId, session)
            .collectList()
            .flatMapMany(messageIds -> messageIdManager.getMessagesReactive(messageIds, FetchGroup.HEADERS, session))
            .filter(message -> messageMatchesInReplyTo(message, mimeMessageID))
            .next()
            .map(MessageResult::getMessageId);
    }

    private boolean messageMatchesInReplyTo(MessageResult message, String expectedValue) {
        try {
            Message mimeMessage = parseMessage(message.getFullContent().getInputStream());
            Field field = mimeMessage.getHeader().getField("Message-ID");
            String messageId = field == null ? "" : stripSurroundingAngleBrackets(field.getBody().trim());
            return messageId.equals(expectedValue);
        } catch (IOException | MailboxException e) {
            throw new RuntimeException(e);
        }
    }

    private String getInReplyTo(Message mimeMessage) {
        String inReplyTo = mimeMessage.getHeader().getField("In-Reply-To") == null ? "" : mimeMessage.getHeader().getField("In-Reply-To")
            .getBody()
            .trim();
        return stripSurroundingAngleBrackets(inReplyTo);
    }

    private String stripSurroundingAngleBrackets(String raw) {
        if (raw.length() > 0 && raw.charAt(0) == '<') {
            raw = raw.substring(1);
        }
        if (raw.length() > 0 && raw.charAt(raw.length() - 1) == '>') {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw;
    }

    private Mono<String> asRagLearnableContent(MessageResult messageResult) {
        return Mono.fromCallable(() -> {
            Message mimeMessage = parseMessage(messageResult.getFullContent().getInputStream());
            StringBuilder markdownBuilder = new StringBuilder();
            LatestEmailReplyExtractor replyExtractor = new LatestEmailReplyExtractor.RegexBased();
            markdownBuilder.append("# Email Headers\n\n");
            markdownBuilder.append(mimeMessage.getSubject() != null ? "Subject: " + mimeMessage.getSubject().trim() : "Subject: ");
            markdownBuilder.append(mimeMessage.getFrom() != null ? "\nFrom: " + mimeMessage.getFrom().stream()
                .map(Object::toString)
                .collect(Collectors.joining(", ")) : "");
            markdownBuilder.append(mimeMessage.getTo() != null ? "\nTo: " + mimeMessage.getTo().stream()
                .map(Object::toString)
                .collect(Collectors.joining(", ")) : "");
            markdownBuilder.append(mimeMessage.getCc() != null ? "\nCc: " + mimeMessage.getCc().stream()
                .map(Object::toString)
                .collect(Collectors.joining(", ")) : "");
            if (mimeMessage.getDate() != null) {
                markdownBuilder.append("\nDate: " + mimeMessage.getDate()
                    .toInstant()
                    .atZone(ZoneId.of("UTC"))
                    .format(RFC822_DATE_FORMAT));
            } else {
                markdownBuilder.append("\nDate: ");
            }
            List<String> attachmentNames = findAttachmentNames(mimeMessage);
            if (!attachmentNames.isEmpty()) {
                markdownBuilder.append("\nAttachments: " + String.join(", ", attachmentNames));
            }
            markdownBuilder.append("\n\n# Email Content\n\n");
            markdownBuilder.append(new MessageContentExtractor()
                .extract(mimeMessage)
                .getTextBody()
                .map(replyExtractor::cleanQuotedContent)
                .orElse(""));
            return markdownBuilder.toString();
        });
    }

    private Message parseMessage(InputStream inputStream) throws IOException {
        DefaultMessageBuilder defaultMessageBuilder = new DefaultMessageBuilder();
        defaultMessageBuilder.setMimeEntityConfig(MimeConfig.PERMISSIVE);
        defaultMessageBuilder.setBodyFactory(new AvoidBinaryBodyReadingBodyFactory());
        return defaultMessageBuilder.parseMessage(inputStream);
    }

    private Mono<Boolean> aiRagSettingEnabled(Username username) {
        return Mono.from(jmapSettingsRepository.get(username))
            .map(JmapSettings::aiRagEnable)
            .defaultIfEmpty(JmapSettings.AI_RAG_DISABLE_DEFAULT_VALUE())
            .filter(Boolean::booleanValue);
    }

    // Walked with an explicit stack: the nesting of the parts of an incoming mail is not bounded
    static List<String> findAttachmentNames(Entity entity) {
        List<String> attachmentNames = new ArrayList<>();
        Deque<Entity> toVisit = new ArrayDeque<>();
        toVisit.push(entity);
        while (!toVisit.isEmpty()) {
            Entity current = toVisit.pop();
            if (current.getBody() instanceof Multipart multipart) {
                List<Entity> parts = multipart.getBodyParts();
                for (int i = parts.size() - 1; i >= 0; i--) {
                    toVisit.push(parts.get(i));
                }
            } else if ("attachment".equalsIgnoreCase(current.getDispositionType())) {
                String fileName = current.getFilename();
                if (fileName != null && !fileName.trim().isEmpty()) {
                    attachmentNames.add(fileName);
                }
            }
        }
        return attachmentNames;
    }

    @Override
    public Group getDefaultGroup() {
        return GROUP;
    }

    @VisibleForTesting
    public RagListener(MailboxManager mailboxManager, MessageIdManager messageIdManager, SystemMailboxesProvider systemMailboxesProvider,
                       ThreadIdGuessingAlgorithm threadIdGuessingAlgorithm, JmapSettingsRepository jmapSettingsRepository,
                       Partition.Factory partitionFactory, OpenRagClient openRagClient, ApplyWhenFilter applyWhenFilter) {
        this.mailboxManager = mailboxManager;
        this.messageIdManager = messageIdManager;
        this.systemMailboxesProvider = systemMailboxesProvider;
        this.threadIdGuessingAlgorithm = threadIdGuessingAlgorithm;
        this.jmapSettingsRepository = jmapSettingsRepository;
        this.partitionFactory = partitionFactory;
        this.openRagClient = openRagClient;
        this.applyWhenFilter = applyWhenFilter;
    }
}
