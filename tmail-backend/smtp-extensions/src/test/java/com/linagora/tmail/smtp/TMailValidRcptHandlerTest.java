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

package com.linagora.tmail.smtp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.MaybeSender;
import org.apache.james.core.Username;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.mailbox.SubscriptionManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.protocols.smtp.SMTPConfiguration;
import org.apache.james.protocols.smtp.SMTPErrorMessages;
import org.apache.james.protocols.smtp.SMTPSession;
import org.apache.james.protocols.smtp.hook.HookReturnCode;
import org.apache.james.rrt.api.RecipientRewriteTableConfiguration;
import org.apache.james.rrt.lib.MappingSource;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxCallbackNoop;
import com.linagora.tmail.team.TeamMailboxMailReception;
import com.linagora.tmail.team.TeamMailboxMember;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;

import reactor.core.publisher.Mono;

class TMailValidRcptHandlerTest {
    public static final Domain DOMAIN = Domain.of("linagora.com");
    public static final Username BOB = Username.fromLocalPartWithDomain("bob", DOMAIN);
    public static final Username SALES = Username.fromLocalPartWithDomain("sales", DOMAIN);
    public static final Username NON_EXISTENT = Username.fromLocalPartWithDomain("non-existent", DOMAIN);
    public static final Username BOB_ALIAS = Username.fromLocalPartWithDomain("bob-alias", DOMAIN);
    public static final Username ADDRESS_ALIAS = Username.fromLocalPartWithDomain("address-alias", DOMAIN);
    public static final Username GROUP = Username.fromLocalPartWithDomain("group", DOMAIN);

    private TMailValidRcptHandler testee;
    private TMailRecipientValidator recipientValidator;
    private TeamMailboxMailReception teamMailboxMailReception;
    private TeamMailbox teamMailbox;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources integrationResources = InMemoryIntegrationResources.defaultResources();
        SubscriptionManager subscriptionManager = new StoreSubscriptionManager(integrationResources.getMailboxManager().getMapperFactory(),
                integrationResources.getMailboxManager().getMapperFactory(), integrationResources.getMailboxManager().getEventBus());

        TeamMailboxRepositoryImpl teamMailboxRepository = new TeamMailboxRepositoryImpl(integrationResources.getMailboxManager(), subscriptionManager, integrationResources.getMailboxManager().getMapperFactory(), java.util.Set.of(new TeamMailboxCallbackNoop()));

        MemoryDomainList domainList = new MemoryDomainList(mock(DNSService.class));
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(DOMAIN);

        MemoryUsersRepository usersRepository = MemoryUsersRepository.withVirtualHosting(domainList);
        usersRepository.addUser(BOB, "12345");

        MemoryRecipientRewriteTable rrt = new MemoryRecipientRewriteTable();
        rrt.setUsersRepository(usersRepository);
        rrt.setDomainList(domainList);
        rrt.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED);
        rrt.addAliasMapping(MappingSource.fromUser(BOB_ALIAS), BOB.asString());
        rrt.addGroupMapping(MappingSource.fromUser(GROUP), BOB.asString());
        rrt.addAddressMapping(MappingSource.fromUser(ADDRESS_ALIAS), BOB.asString());

        teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress(SALES.asString())).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(BOB))).block();

        recipientValidator = new TMailRecipientValidator(usersRepository, rrt, domainList, teamMailboxRepository);
        teamMailboxMailReception = new TeamMailboxMailReception(integrationResources.getMailboxManager());
        testee = new TMailValidRcptHandler(recipientValidator, teamMailboxMailReception);
    }

    private SMTPSession unauthenticatedSession() {
        SMTPSession session = mock(SMTPSession.class);
        SMTPConfiguration configuration = mock(SMTPConfiguration.class);
        when(configuration.errorMessages()).thenReturn(SMTPErrorMessages.DEFAULT);
        when(session.getConfiguration()).thenReturn(configuration);
        return session;
    }

    private SMTPSession authenticatedSession() {
        SMTPSession session = unauthenticatedSession();
        when(session.getUsername()).thenReturn(BOB);
        return session;
    }

    private HookReturnCode.Action rcpt(SMTPSession session, String recipient) throws Exception {
        return testee.doRcpt(session, MaybeSender.nullSender(), new MailAddress(recipient))
            .getResult()
            .getAction();
    }

    @Test
    void remoteSendersShouldReachTeamMailboxesByDefault() throws Exception {
        assertThat(rcpt(unauthenticatedSession(), SALES.asString())).isEqualTo(HookReturnCode.Action.DECLINED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sales@linagora.com", "sales+detail@linagora.com", "SALES@linagora.com"})
    void remoteSendersShouldBeRejectedWhenRemoteMailReceptionIsDisabled(String address) throws Exception {
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, false)).block();

        assertThat(rcpt(unauthenticatedSession(), address)).isEqualTo(HookReturnCode.Action.DENY);
    }

    @Test
    void authenticatedSendersShouldReachTeamMailboxesWhenRemoteMailReceptionIsDisabled() throws Exception {
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, false)).block();

        assertThat(rcpt(authenticatedSession(), SALES.asString())).isEqualTo(HookReturnCode.Action.DECLINED);
    }

    @Test
    void remoteSendersShouldBeRejectedWhenMailReceptionIsDisabled() throws Exception {
        Mono.from(teamMailboxMailReception.setMailReceptionEnabled(teamMailbox, false)).block();

        assertThat(rcpt(unauthenticatedSession(), SALES.asString())).isEqualTo(HookReturnCode.Action.DENY);
    }

    @Test
    void remoteSendersShouldReachTeamMailboxesWhenRemoteMailReceptionIsEnabledAgain() throws Exception {
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, false)).block();
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, true)).block();

        assertThat(rcpt(unauthenticatedSession(), SALES.asString())).isEqualTo(HookReturnCode.Action.DECLINED);
    }

    @Test
    void disabledRemoteMailReceptionShouldNotImpactUsers() throws Exception {
        Mono.from(teamMailboxMailReception.setRemoteMailReceptionEnabled(teamMailbox, false)).block();

        assertThat(rcpt(unauthenticatedSession(), BOB.asString())).isEqualTo(HookReturnCode.Action.DECLINED);
    }

    @Test
    void unknownRecipientsShouldStillBeRejected() throws Exception {
        assertThat(rcpt(unauthenticatedSession(), NON_EXISTENT.asString())).isEqualTo(HookReturnCode.Action.DENY);
    }

    @Test
    void shouldHandleUsers() throws Exception {
        assertThat(recipientValidator.mailboxExists(new MailAddress(BOB.asString()))).isTrue();
    }

    @Test
    void shouldHandleTeams() throws Exception {
        assertThat(recipientValidator.mailboxExists(new MailAddress(SALES.asString()))).isTrue();
    }

    @Test
    void shouldNotHandleNonExistentRecipients() throws Exception {
        assertThat(recipientValidator.mailboxExists(new MailAddress(NON_EXISTENT.asString()))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "bob@linagora.com",
        "bob+detail@linagora.com",
        "bob-alias@linagora.com",
        "group@linagora.com",
        "address-alias@linagora.com",
        "sales@linagora.com",
        "sales+detail@linagora.com"
    })
    void shouldHandleLocalResources(String address) throws Exception {
        assertThat(testee.isValidRecipient(mock(SMTPSession.class), new MailAddress(address)))
            .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "notFound@linagora.com",
        "bob@notFound.com",
        "not.found@linagora.com"
    })
    void shouldNotHandeRemoteResources(String address) throws Exception {
        assertThat(testee.isValidRecipient(mock(SMTPSession.class), new MailAddress(address)))
            .isFalse();
    }
}
