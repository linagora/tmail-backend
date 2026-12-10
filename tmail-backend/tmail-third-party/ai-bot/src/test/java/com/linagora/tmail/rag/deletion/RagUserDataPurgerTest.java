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

package com.linagora.tmail.rag.deletion;

import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

import jakarta.mail.util.SharedByteArrayInputStream;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MailboxSessionUtil;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.store.StoreMailboxManager;
import org.apache.james.task.Task;
import org.apache.james.task.TaskId;
import org.apache.james.task.TaskManager;
import org.apache.james.user.api.UsersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mockito;

import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.james.jmap.settings.JmapSettings;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepositoryJavaUtils;
import com.linagora.tmail.james.jmap.settings.JmapSettingsUpdateListener;
import com.linagora.tmail.james.jmap.settings.MemoryJmapSettingsRepository;
import com.linagora.tmail.rag.configuration.RagConfig;
import com.linagora.tmail.rag.httpclient.OpenRagClient;
import com.linagora.tmail.rag.utils.Partition;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class RagUserDataPurgerTest {
    private static final Username BOB = Username.of("bob@test.com");
    private static final Username ALICE = Username.of("alice@test.com");
    private static final String BOB_DOCUMENTS = "/indexer/partition/bob\\.twake\\.test\\.com/file/.*";
    private static final String ALICE_DOCUMENTS = "/indexer/partition/alice\\.twake\\.test\\.com/file/.*";
    private static final byte[] CONTENT = "Subject: Test Subject\r\n\r\nBody of the email".getBytes(StandardCharsets.UTF_8);

    @RegisterExtension
    static WireMockAiServerExtension wireMockRagServerExtension = new WireMockAiServerExtension();

    private StoreMailboxManager mailboxManager;
    private JmapSettingsRepository jmapSettingsRepository;
    private JmapSettingsRepositoryJavaUtils jmapSettingsRepositoryUtils;
    private RagUserDataPurger purger;

    @BeforeEach
    void setUp() {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(204, "");

        mailboxManager = InMemoryIntegrationResources.defaultResources().getMailboxManager();

        PropertiesConfiguration configuration = new PropertiesConfiguration();
        configuration.addProperty("openrag.url", wireMockRagServerExtension.getBaseUrl().toString());
        configuration.addProperty("openrag.token", "dummy-token");
        configuration.addProperty("openrag.ssl.trust.all.certs", "true");
        configuration.addProperty("openrag.partition.pattern", "{localPart}.twake.{domainName}");
        RagConfig ragConfig = RagConfig.from(configuration);
        RagDocumentDeleter deleter = new RagDocumentDeleter(mailboxManager, mailboxManager.getMapperFactory(),
            Partition.Factory.fromPattern(ragConfig.getPartitionPattern()), new OpenRagClient(ragConfig));

        UsersRepository usersRepository = mock(UsersRepository.class);
        when(usersRepository.listReactive()).thenReturn(Flux.just(BOB, ALICE));

        jmapSettingsRepository = new MemoryJmapSettingsRepository();
        jmapSettingsRepositoryUtils = new JmapSettingsRepositoryJavaUtils(jmapSettingsRepository);
        purger = new RagUserDataPurger(mailboxManager, deleter, usersRepository, jmapSettingsRepository);
    }

    @Test
    void purgeUserShouldDeleteTheDocumentOfEveryMessageOfTheUser() throws Exception {
        appendMessage(MailboxPath.inbox(BOB));
        appendMessage(MailboxPath.inbox(BOB));
        appendMessage(MailboxPath.forUser(BOB, "other"));

        RagPurgeContext context = new RagPurgeContext();
        purger.purgeUser(BOB, context).block();

        verify(3, deleteRequestedFor(urlMatching(BOB_DOCUMENTS)));
        assertThat(context.snapshot()).isEqualTo(new RagPurgeContext.Snapshot(1, 3, 0));
    }

    @Test
    void purgeUserShouldNotDeleteDocumentsOfOtherUsers() throws Exception {
        appendMessage(MailboxPath.inbox(BOB));
        appendMessage(MailboxPath.inbox(ALICE));

        purger.purgeUser(BOB, new RagPurgeContext()).block();

        verify(0, deleteRequestedFor(urlMatching(ALICE_DOCUMENTS)));
    }

    @Test
    void purgeUserShouldCountFailures() throws Exception {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(500, "");
        appendMessage(MailboxPath.inbox(BOB));

        RagPurgeContext context = new RagPurgeContext();
        purger.purgeUser(BOB, context).block();

        assertThat(context.snapshot()).isEqualTo(new RagPurgeContext.Snapshot(1, 0, 1));
    }

    @Test
    void purgeUsersWithRagDisabledShouldOnlyPurgeOptedOutUsers() throws Exception {
        jmapSettingsRepositoryUtils.reset(BOB, ImmutableMap.of("ai.rag.enabled", "true"));
        appendMessage(MailboxPath.inbox(BOB));
        appendMessage(MailboxPath.inbox(ALICE));

        RagPurgeContext context = new RagPurgeContext();
        purger.purgeUsersWithRagDisabled(context).block();

        verify(0, deleteRequestedFor(urlMatching(BOB_DOCUMENTS)));
        verify(1, deleteRequestedFor(urlMatching(ALICE_DOCUMENTS)));
        assertThat(context.snapshot()).isEqualTo(new RagPurgeContext.Snapshot(1, 1, 0));
    }

    @Test
    void userDeletionStepShouldDeleteDocumentsWhateverTheSetting() throws Exception {
        jmapSettingsRepositoryUtils.reset(BOB, ImmutableMap.of("ai.rag.enabled", "false"));
        appendMessage(MailboxPath.inbox(BOB));

        Mono.from(new RagUserDeletionTaskStep(purger).deleteUserData(BOB)).block();

        verify(1, deleteRequestedFor(urlMatching(BOB_DOCUMENTS)));
    }

    @Test
    void userDeletionStepShouldRunBeforeMailboxesDeletion() {
        assertThat(new RagUserDeletionTaskStep(purger).priority()).isLessThan(5);
    }

    @Test
    void userDeletionStepShouldFailWhenSomeDocumentsCouldNotBeDeleted() throws Exception {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(500, "");
        appendMessage(MailboxPath.inbox(BOB));

        assertThatThrownBy(() -> Mono.from(new RagUserDeletionTaskStep(purger).deleteUserData(BOB)).block())
            .isInstanceOf(RuntimeException.class);
    }

    @Test
    void taskShouldPurgeTheGivenUser() throws Exception {
        jmapSettingsRepositoryUtils.reset(BOB, ImmutableMap.of("ai.rag.enabled", "true"));
        appendMessage(MailboxPath.inbox(BOB));

        RagPurgeTask task = RagPurgeTask.forUser(purger, BOB);

        assertThat(task.run()).isEqualTo(Task.Result.COMPLETED);
        verify(1, deleteRequestedFor(urlMatching(BOB_DOCUMENTS)));
    }

    @Test
    void taskShouldBePartialUponFailures() throws Exception {
        wireMockRagServerExtension.setRagIndexerDeleteResponse(500, "");
        appendMessage(MailboxPath.inbox(ALICE));

        RagPurgeTask task = RagPurgeTask.forUsersWithRagDisabled(purger);

        assertThat(task.run()).isEqualTo(Task.Result.PARTIAL);
        assertThat(task.snapshot().failedMessageCount()).isEqualTo(1);
    }

    @Test
    void optOutShouldSubmitAPurgeTask() {
        TaskManager taskManager = mock(TaskManager.class);
        when(taskManager.submit(any())).thenReturn(TaskId.generateTaskId());

        Mono.from(new RagOptOutListener(taskManager, purger)
            .onUpdate(BOB, settings(Map.of("ai.rag.enabled", "true")), settings(Map.of("ai.rag.enabled", "false"))))
            .block();

        Mockito.verify(taskManager).submit(Mockito.argThat(task -> task instanceof RagPurgeTask purgeTask
            && purgeTask.getUsername().equals(Optional.of(BOB))));
    }

    @Test
    void optOutShouldSubmitAPurgeTaskWhenTheSettingIsRemoved() {
        TaskManager taskManager = mock(TaskManager.class);
        when(taskManager.submit(any())).thenReturn(TaskId.generateTaskId());

        Mono.from(new RagOptOutListener(taskManager, purger)
            .onUpdate(BOB, settings(Map.of("ai.rag.enabled", "true")), JmapSettingsUpdateListener.NO_SETTINGS()))
            .block();

        Mockito.verify(taskManager).submit(any());
    }

    @Test
    void settingsUpdatesNotTurningRagOffShouldNotSubmitAnyTask() {
        TaskManager taskManager = mock(TaskManager.class);
        RagOptOutListener listener = new RagOptOutListener(taskManager, purger);

        Mono.from(listener.onUpdate(BOB, JmapSettingsUpdateListener.NO_SETTINGS(), settings(Map.of("ai.rag.enabled", "true")))).block();
        Mono.from(listener.onUpdate(BOB, settings(Map.of("ai.rag.enabled", "true")), settings(Map.of("ai.rag.enabled", "true", "language", "fr")))).block();
        Mono.from(listener.onUpdate(BOB, JmapSettingsUpdateListener.NO_SETTINGS(), settings(Map.of("ai.rag.enabled", "false")))).block();

        Mockito.verify(taskManager, never()).submit(any());
    }

    private JmapSettings settings(Map<String, String> settings) {
        Username username = Username.of("settings-holder@test.com");
        jmapSettingsRepositoryUtils.reset(username, ImmutableMap.copyOf(settings));
        return Mono.from(jmapSettingsRepository.get(username)).block();
    }

    private void appendMessage(MailboxPath path) throws Exception {
        MailboxSession session = MailboxSessionUtil.create(path.getUser());
        if (!Mono.from(mailboxManager.mailboxExists(path, session)).block()) {
            mailboxManager.createMailbox(path, session);
        }
        mailboxManager.getMailbox(path, session)
            .appendMessage(MessageManager.AppendCommand.from(new SharedByteArrayInputStream(CONTENT)), session);
    }
}
