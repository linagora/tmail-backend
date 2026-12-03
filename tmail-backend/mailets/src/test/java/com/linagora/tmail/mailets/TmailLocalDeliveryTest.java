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

package com.linagora.tmail.mailets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.user.api.UsersRepository;
import org.apache.mailet.Mail;
import org.apache.mailet.ProcessingState;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailContext;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxCallbackNoop;
import com.linagora.tmail.team.TeamMailboxMailReception;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;

import reactor.core.publisher.Mono;

class TmailLocalDeliveryTest {
    private static final Domain DOMAIN = Domain.of("linagora.com");
    private static final Username BOB = Username.fromLocalPartWithDomain("bob", DOMAIN);
    private static final Username SALES = Username.fromLocalPartWithDomain("sales", DOMAIN);

    private InMemoryMailboxManager mailboxManager;
    private TeamMailboxMailReception teamMailboxMailReception;
    private TeamMailbox teamMailbox;
    private FakeMailContext mailetContext;
    private TmailLocalDelivery testee;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources resources = InMemoryIntegrationResources.defaultResources();
        mailboxManager = resources.getMailboxManager();
        StoreSubscriptionManager subscriptionManager = new StoreSubscriptionManager(mailboxManager.getMapperFactory(),
            mailboxManager.getMapperFactory(), mailboxManager.getEventBus());
        TeamMailboxRepositoryImpl teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager, subscriptionManager,
            mailboxManager.getMapperFactory(), TeamMailboxCallbackNoop.asSet());
        teamMailboxMailReception = new TeamMailboxMailReception(mailboxManager);

        teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress(SALES.asString())).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        mailboxManager.createMailbox(MailboxPath.inbox(BOB), mailboxManager.createSystemSession(BOB));

        UsersRepository usersRepository = mock(UsersRepository.class);
        when(usersRepository.supportVirtualHosting()).thenReturn(true);
        when(usersRepository.getUsername(any(MailAddress.class)))
            .thenAnswer(invocation -> Username.fromMailAddress(invocation.getArgument(0)));

        mailetContext = FakeMailContext.builder().logger(mock(Logger.class)).build();
        testee = new TmailLocalDelivery(usersRepository, mailboxManager, teamMailboxRepository, teamMailboxMailReception, new RecordingMetricFactory());
    }

    private void init(FakeMailetConfig.Builder config) throws Exception {
        testee.init(config.mailetName("TmailLocalDelivery").mailetContext(mailetContext).build());
    }

    private Mail mailTo(Username... recipients) throws Exception {
        FakeMail.Builder builder = FakeMail.builder()
            .name("mail")
            .sender("sender@remote.com")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("subject")
                .setText("content"));
        for (Username recipient : recipients) {
            builder.recipient(recipient.asString());
        }
        return builder.build();
    }

    private long teamMailboxInboxCount() throws Exception {
        MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
        return mailboxManager.getMailbox(teamMailbox.inboxPath(), session).getMailboxCounters(session).getCount();
    }

    private long bobInboxCount() throws Exception {
        MailboxSession session = mailboxManager.createSystemSession(BOB);
        return mailboxManager.getMailbox(MailboxPath.inbox(BOB), session).getMailboxCounters(session).getCount();
    }

    @Test
    void teamMailboxShouldReceiveMailsByDefault() throws Exception {
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES));

        assertThat(teamMailboxInboxCount()).isEqualTo(1);
        assertThat(mailetContext.getSentMails()).isEmpty();
    }

    @Test
    void teamMailboxShouldNotReceiveMailsWhenMailReceptionIsDisabled() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES));

        assertThat(teamMailboxInboxCount()).isEqualTo(0);
    }

    @Test
    void refusedMailsShouldBeSentToLocalAddressError() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES));

        assertThat(mailetContext.getSentMails()).hasSize(1);
        FakeMailContext.SentMail sentMail = mailetContext.getSentMails().get(0);
        assertThat(sentMail.getState()).isEqualTo("local-address-error");
        assertThat(sentMail.getRecipients()).containsOnly(new MailAddress(SALES.asString()));
    }

    @Test
    void refusedSubAddressedMailsShouldBeSentToTheRefusedMailProcessor() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(FakeMail.builder()
            .name("mail")
            .sender("sender@remote.com")
            .recipient("sales+folder@linagora.com")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder().setText("content"))
            .build());

        assertThat(teamMailboxInboxCount()).isEqualTo(0);
        assertThat(mailetContext.getSentMails()).hasSize(1);
    }

    @Test
    void refusedUpperCasedMailsShouldBeSentToTheRefusedMailProcessor() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(FakeMail.builder()
            .name("mail")
            .sender("sender@remote.com")
            .recipient("SALES@linagora.com")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder().setText("content"))
            .build());

        assertThat(teamMailboxInboxCount()).isEqualTo(0);
        assertThat(mailetContext.getSentMails()).hasSize(1);
    }

    @Test
    void otherRecipientsShouldStillReceiveMailsWhenATeamMailboxRefusesThem() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES, BOB));

        assertThat(bobInboxCount()).isEqualTo(1);
        assertThat(teamMailboxInboxCount()).isEqualTo(0);
        assertThat(mailetContext.getSentMails()).hasSize(1);
        assertThat(mailetContext.getSentMails().get(0).getRecipients()).containsOnly(new MailAddress(SALES.asString()));
    }

    @Test
    void disabledRemoteMailReceptionShouldNotRefuseMailsUponDelivery() throws Exception {
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES));

        assertThat(teamMailboxInboxCount()).isEqualTo(1);
        assertThat(mailetContext.getSentMails()).isEmpty();
    }

    @Test
    void teamMailboxShouldReceiveMailsWhenMailReceptionIsEnabledAgain() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, true)).block();
        init(FakeMailetConfig.builder());

        testee.service(mailTo(SALES));

        assertThat(teamMailboxInboxCount()).isEqualTo(1);
    }

    @Test
    void requiredProcessingStateShouldBeLocalAddressError() throws Exception {
        init(FakeMailetConfig.builder());

        assertThat(testee.requiredProcessingState()).containsOnly(new ProcessingState("local-address-error"));
    }

    @Test
    void refusedMailsShouldBeConsumed() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();
        init(FakeMailetConfig.builder());
        Mail mail = mailTo(SALES);

        testee.service(mail);

        assertThat(mail.getState()).isEqualTo(Mail.GHOST);
    }
}
