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
 *******************************************************************/

package com.linagora.tmail.james.jmap.event;

import static org.apache.james.user.ldap.DockerLdapSingleton.ADMIN;
import static org.apache.james.user.ldap.DockerLdapSingleton.ADMIN_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.StringReader;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.google.common.collect.ImmutableList;
import jakarta.mail.internet.AddressException;

import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.XMLConfiguration;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.commons.configuration2.io.FileHandler;
import org.apache.commons.configuration2.plist.PropertyListConfiguration;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.events.InVMEventBus;
import org.apache.james.events.MemoryEventDeadLetters;
import org.apache.james.events.RetryBackoffConfiguration;
import org.apache.james.events.delivery.InVmEventDelivery;
import org.apache.james.jmap.api.identity.DefaultIdentitySupplier;
import org.apache.james.jmap.api.identity.IdentityCreationRequest;
import org.apache.james.jmap.api.identity.IdentityRepository;
import org.apache.james.jmap.api.model.Identity;
import org.apache.james.jmap.memory.identity.MemoryCustomIdentityDAO;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.SubscriptionManager;
import org.apache.james.mailbox.inmemory.InMemoryMailboxManager;
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.store.StoreSubscriptionManager;
import org.apache.james.mailbox.store.mail.MailboxMapper;
import org.apache.james.metrics.api.NoopGaugeRegistry;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.rrt.api.CanSendFrom;
import org.apache.james.rrt.api.RecipientRewriteTableConfiguration;
import org.apache.james.rrt.lib.AliasReverseResolverImpl;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.user.ldap.DockerLdapSingleton;
import org.apache.james.user.ldap.LdapGenericContainer;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.user.ldap.ReadOnlyUsersLDAPRepository;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.james.jmap.settings.JmapSettingsKey;
import com.linagora.tmail.james.jmap.settings.JmapSettingsPatch$;
import com.linagora.tmail.james.jmap.settings.MemoryJmapSettingsRepository;
import com.linagora.tmail.team.TMailCanSendFrom;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxMember;
import com.linagora.tmail.team.TeamMailboxRepository;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

public class IdentityProvisionListenerTest {
    private static final LdapGenericContainer ldapContainer = DockerLdapSingleton.ldapContainer;
    private static final Username USER1 = Username.of("james-user@james.org");
    private static final Username USER2 = Username.of("james-user2@james.org");
    private static final JmapSettingsKey LANGUAGE_KEY = JmapSettingsKey.liftOrThrow("language");
    private static final String EN_TEXT = "Register on https://sign-up.twake.app !";
    private static final String EN_HTML = "<p>Register on <a href=\"https://sign-up.twake.app\">Twake</a> !</p>";
    private static final String FR_TEXT = "Inscrivez vous sur https://sign-up.twake.app !";
    private static final String FR_HTML = "<p>Inscrivez vous sur <a href=\"https://sign-up.twake.app\">Twake</a> !</p>";

    private InMemoryMailboxManager mailboxManager;
    private IdentityRepository identityRepository;
    private IdentityProvisionListener testee;
    private TeamMailboxRepository teamMailboxRepository;
    private MemoryJmapSettingsRepository jmapSettingsRepository;

    private static InVMEventBus createEventBus() {
        return new InVMEventBus(new InVmEventDelivery(new RecordingMetricFactory()), RetryBackoffConfiguration.FAST, new MemoryEventDeadLetters());
    }

    @BeforeAll
    static void setUpAll() {
        ldapContainer.start();
    }

    @AfterAll
    static void afterAll() {
        ldapContainer.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        InMemoryIntegrationResources resources = InMemoryIntegrationResources.defaultResources();
        mailboxManager = resources.getMailboxManager();
        SubscriptionManager subscriptionManager = new StoreSubscriptionManager(mailboxManager.getMapperFactory(),
            mailboxManager.getMapperFactory(), mailboxManager.getEventBus());
        teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager, subscriptionManager, mailboxManager.getMapperFactory(), Set.of());
        LdapRepositoryConfiguration ldapRepositoryConfiguration = LdapRepositoryConfiguration.from(ldapRepositoryConfigurationWithVirtualHosting(ldapContainer));
        identityRepository = new IdentityRepository(new MemoryCustomIdentityDAO(createEventBus()),
            createDefaultIdentitySupplier(ldapRepositoryConfiguration, teamMailboxRepository, mailboxManager));
        jmapSettingsRepository = new MemoryJmapSettingsRepository();
        testee = new IdentityProvisionListener(ldapRepositoryConfiguration, identityRepository,
            new DefaultSignatureTextFactory(jmapSettingsRepository, signatureConfiguration("en")), ImmutableList.of());
        mailboxManager.getEventBus().register(testee);
    }

    @Test
    void shouldProvisionDefaultIdentityWhenInboxCreated() {
        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().name()).isEqualTo("firstname1 surname1");
            softly.assertThat(userSetIdentities.getFirst().email()).isEqualTo(USER1.asString());
            softly.assertThat(userSetIdentities.getFirst().sortOrder()).isEqualTo(0);
            softly.assertThat(userSetIdentities.getFirst().mayDelete()).isEqualTo(true);
        });
    }

    @Test
    void shouldProvisionDefaultIdentityWhenTeamMailboxIdentityProvisionedBeforeInboxCreation() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        MailAddress user1Address = USER1.asMailAddress();
        List<Identity> defaultIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .filter(identity -> identity.email().equals(user1Address))
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(defaultIdentities).hasSize(1);
            softly.assertThat(defaultIdentities.getFirst().name()).isEqualTo("firstname1 surname1");
            softly.assertThat(defaultIdentities.getFirst().sortOrder()).isEqualTo(0);
        });
    }

    @Test
    void teamMailboxIdentityShouldComeAfterServerSetIdentity() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        MailAddress user1Address = USER1.asMailAddress();
        Identity serverSetIdentity = Flux.from(identityRepository.list(USER1))
            .filter(identity -> !identity.mayDelete())
            .filter(identity -> identity.email().equals(user1Address))
            .blockFirst();
        Identity teamMailboxIdentity = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .blockFirst();

        assertThat(teamMailboxIdentity.sortOrder()).isGreaterThan(serverSetIdentity.sortOrder());
    }

    @Test
    void shouldNotProvisionDefaultIdentityWhenOtherMailboxThanInboxCreated() {
        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.forUser(USER1, "Trash"), mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        assertThat(userSetIdentities).hasSize(0);
    }

    @Test
    void shouldNotProvisionDefaultIdentityWhenTeamMailboxCreated() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("teamMailbox@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(teamMailbox.owner()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        assertThat(userSetIdentities).hasSize(0);
    }

    @Test
    void shouldNotProvisionDefaultIdentityWhenUserAlreadyHasOne() throws AddressException {
        IdentityCreationRequest creationRequest = IdentityCreationRequestBuilder.builder()
            .email(USER1.asMailAddress())
            .name("user defined identity")
            .sortOrder(1)
            .textSignature("textSignature 1")
            .htmlSignature("htmlSignature 1")
            .build();
        Identity userDefinedIdentity = Mono.from(identityRepository.save(USER1, creationRequest)).block();

        // trigger INBOX creation
        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst()).isEqualTo(userDefinedIdentity);
        });
    }

    @Test
    void shouldNotImpactOtherUserIdentity() {
        // trigger INBOX creation for USER1
        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        // should not provision USER2 identity
        List<Identity> user2DefinedIdentities = Flux.from(identityRepository.list(USER2))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        assertThat(user2DefinedIdentities).isEmpty();
    }

    @Test
    void shouldProvisionDefaultLanguageSignatureWhenUserLanguageIsAbsent() {
        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1),
                mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo(EN_TEXT);
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo(EN_HTML);
        });
    }

    @Test
    void shouldProvisionConfiguredLanguageSignatureWhenLanguageIsSupported() {
        Mono.from(jmapSettingsRepository.updatePartial(USER1, JmapSettingsPatch$.MODULE$.toUpsert(LANGUAGE_KEY, "fr"))).block();

        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1),
                mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo(FR_TEXT);
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo(FR_HTML);
        });
    }

    @Test
    void shouldProvisionDefaultLanguageSignatureWhenLanguageIsNotSupported() {
        Mono.from(jmapSettingsRepository.updatePartial(USER1, JmapSettingsPatch$.MODULE$.toUpsert(LANGUAGE_KEY, "de"))).block();

        Mono.from(mailboxManager.createMailboxReactive(MailboxPath.inbox(USER1),
                mailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(identityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo(EN_TEXT);
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo(EN_HTML);
        });
    }

    private HierarchicalConfiguration<ImmutableNode> ldapRepositoryConfigurationWithVirtualHosting(LdapGenericContainer ldapContainer) {
        return ldapRepositoryConfigurationWithVirtualHosting(ldapContainer, Optional.of(ADMIN));
    }

    private HierarchicalConfiguration<ImmutableNode> ldapRepositoryConfigurationWithVirtualHosting(LdapGenericContainer ldapContainer, Optional<Username> administrator) {
        PropertyListConfiguration configuration = baseConfiguration(ldapContainer);
        configuration.addProperty("[@userIdAttribute]", "mail");
        configuration.addProperty("supportsVirtualHosting", true);
        administrator.ifPresent(username -> configuration.addProperty("[@administratorId]", username.asString()));
        return configuration;
    }

    private PropertyListConfiguration baseConfiguration(LdapGenericContainer ldapContainer) {
        PropertyListConfiguration configuration = new PropertyListConfiguration();
        configuration.addProperty("[@ldapHost]", ldapContainer.getLdapHost());
        configuration.addProperty("[@principal]", "cn=admin,dc=james,dc=org");
        configuration.addProperty("[@credentials]", ADMIN_PASSWORD);
        configuration.addProperty("[@userBase]", "ou=people,dc=james,dc=org");
        configuration.addProperty("[@userObjectClass]", "inetOrgPerson");
        configuration.addProperty("[@connectionTimeout]", "2000");
        configuration.addProperty("[@readTimeout]", "2000");
        return configuration;
    }

    @Test
    void shouldProvisionTeamMailboxIdentityWhenMemberAdded() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> identities = Flux.from(identityRepository.list(USER1))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(identities).hasSize(1);
            softly.assertThat(identities.getFirst().name()).isEqualTo("marketing");
            softly.assertThat(identities.getFirst().email()).isEqualTo(teamMailbox.asMailAddress());
            softly.assertThat(identities.getFirst().sortOrder()).isEqualTo(110);
            softly.assertThat(identities.getFirst().mayDelete()).isEqualTo(true);
        });
    }

    @Test
    void shouldProvisionTeamMailboxIdentityWhenExtraSenderAdded() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
        mailboxManager.applyRightsCommand(
            teamMailbox.mailboxPath(),
            MailboxACL.command().forUser(USER1).rights(MailboxACL.Right.Post).asAddition(),
            session);

        List<Identity> identities = Flux.from(identityRepository.list(USER1))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(identities).hasSize(1);
            softly.assertThat(identities.getFirst().name()).isEqualTo("marketing");
            softly.assertThat(identities.getFirst().email()).isEqualTo(teamMailbox.asMailAddress());
            softly.assertThat(identities.getFirst().sortOrder()).isEqualTo(110);
            softly.assertThat(identities.getFirst().mayDelete()).isEqualTo(true);
        });
    }

    private List<Identity> teamMailboxIdentities(Username user, TeamMailbox teamMailbox) {
        return Flux.from(identityRepository.list(user))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .collectList()
            .block();
    }

    private void addMember(TeamMailbox teamMailbox, TeamMailboxMember member) {
        Mono.from(teamMailboxRepository.addMember(teamMailbox, member))
            .subscribeOn(Schedulers.boundedElastic())
            .block();
    }

    @Test
    void shouldNotProvisionTeamMailboxIdentityWhenReaderAdded() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        addMember(teamMailbox, TeamMailboxMember.asReader(USER1));

        assertThat(teamMailboxIdentities(USER1, teamMailbox)).isEmpty();
    }

    @Test
    void shouldRemoveTeamMailboxIdentityWhenMemberDemotedToReader() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        addMember(teamMailbox, TeamMailboxMember.asMember(USER1));

        addMember(teamMailbox, TeamMailboxMember.asReader(USER1));

        assertThat(teamMailboxIdentities(USER1, teamMailbox)).isEmpty();
    }

    @Test
    void shouldProvisionTeamMailboxIdentityWhenReaderPromotedToMember() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        addMember(teamMailbox, TeamMailboxMember.asReader(USER1));

        addMember(teamMailbox, TeamMailboxMember.asMember(USER1));

        assertThat(teamMailboxIdentities(USER1, teamMailbox))
            .filteredOn(Identity::mayDelete)
            .hasSize(1);
    }

    @Test
    void shouldRemoveTeamMailboxIdentityWhenMemberRemoved() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        Mono.from(teamMailboxRepository.removeMember(teamMailbox, USER1))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> identities = Flux.from(identityRepository.list(USER1))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .collectList()
            .block();

        assertThat(identities).isEmpty();
    }

    @Test
    void shouldRemoveTeamMailboxIdentityWhenExtraSenderRemoved() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
        mailboxManager.applyRightsCommand(
            teamMailbox.mailboxPath(),
            MailboxACL.command().forUser(USER1).rights(MailboxACL.Right.Post).asAddition(),
            session);
        mailboxManager.applyRightsCommand(
            teamMailbox.mailboxPath(),
            MailboxACL.command().forUser(USER1).rights(MailboxACL.Right.Post).asRemoval(),
            session);

        List<Identity> identities = Flux.from(identityRepository.list(USER1))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .collectList()
            .block();

        assertThat(identities).isEmpty();
    }

    @Test
    void shouldNotProvisionDuplicateTeamMailboxIdentityOnIdempotentAdd() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
        mailboxManager.applyRightsCommand(
            teamMailbox.mailboxPath(),
            MailboxACL.command().forUser(USER1).rights(MailboxACL.Right.Post).asAddition(),
            session);
        // second time: idempotent, should not create a second identity
        mailboxManager.applyRightsCommand(
            teamMailbox.mailboxPath(),
            MailboxACL.command().forUser(USER1).rights(MailboxACL.Right.Post).asAddition(),
            session);

        List<Identity> identities = Flux.from(identityRepository.list(USER1))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        assertThat(identities).hasSize(1);
    }

    @Test
    void shouldProvisionTeamMailboxIdentityOnceTheNegativePostEntryIsRemoved() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        apply(teamMailbox, negativePostEntry().asAddition());

        addMember(teamMailbox, TeamMailboxMember.asMember(USER1));
        assertThat(teamMailboxIdentities(USER1, teamMailbox)).isEmpty();

        apply(teamMailbox, negativePostEntry().asRemoval());
        assertThat(teamMailboxIdentities(USER1, teamMailbox))
            .filteredOn(Identity::mayDelete)
            .hasSize(1);
    }

    @Test
    void shouldRemoveTeamMailboxIdentityWhenANegativePostEntryIsAdded() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        addMember(teamMailbox, TeamMailboxMember.asMember(USER1));

        apply(teamMailbox, negativePostEntry().asAddition());

        assertThat(teamMailboxIdentities(USER1, teamMailbox)).isEmpty();
    }

    @Test
    void shouldProvisionTheOtherUsersAddedAlongAUserWithANegativePostEntry() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        apply(teamMailbox, negativePostEntry().asAddition());
        MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
        MailboxACL.Rfc4314Rights post = new MailboxACL.Rfc4314Rights(MailboxACL.Right.Post);

        mailboxManager.setRights(teamMailbox.mailboxPath(),
            mailboxManager.listRights(teamMailbox.mailboxPath(), session)
                .union(MailboxACL.EntryKey.createUserEntryKey(USER1), post)
                .union(MailboxACL.EntryKey.createUserEntryKey(USER2), post),
            session);

        assertThat(teamMailboxIdentities(USER1, teamMailbox)).isEmpty();
        assertThat(teamMailboxIdentities(USER2, teamMailbox))
            .filteredOn(Identity::mayDelete)
            .hasSize(1);
    }

    @Test
    void shouldProvisionTeamMailboxIdentityWhenAnotherEntryIsNotAUsername() throws Exception {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        MailboxMapper mapper = mailboxManager.getMapperFactory().getMailboxMapper(mailboxManager.createSystemSession(teamMailbox.owner()));
        mapper.findMailboxByPath(teamMailbox.mailboxPath())
            .flatMap(mailbox -> mapper.updateACL(mailbox, MailboxACL.command()
                .key(MailboxACL.EntryKey.createUserEntryKey("a@b@c"))
                .rights(new MailboxACL.Rfc4314Rights(MailboxACL.Right.Post))
                .asAddition()))
            .block();

        addMember(teamMailbox, TeamMailboxMember.asMember(USER1));

        assertThat(teamMailboxIdentities(USER1, teamMailbox))
            .filteredOn(Identity::mayDelete)
            .hasSize(1);
    }

    private MailboxACL.ACLCommand.Builder negativePostEntry() throws Exception {
        return MailboxACL.command()
            .key(MailboxACL.EntryKey.createUserEntryKey(USER1, true))
            .rights(MailboxACL.Right.Post);
    }

    private void apply(TeamMailbox teamMailbox, MailboxACL.ACLCommand command) throws Exception {
        mailboxManager.applyRightsCommand(teamMailbox.mailboxPath(), command, mailboxManager.createSystemSession(teamMailbox.admin()));
    }

    @Test
    void shouldNotProvisionTeamMailboxIdentityForSystemUsers() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();

        List<Identity> adminIdentities = Flux.from(identityRepository.list(teamMailbox.admin()))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();
        List<Identity> selfIdentities = Flux.from(identityRepository.list(teamMailbox.self()))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        assertThat(adminIdentities).isEmpty();
        assertThat(selfIdentities).isEmpty();
    }

    @Test
    void shouldNotImpactOtherUserTeamMailboxIdentity() throws AddressException {
        TeamMailbox teamMailbox = TeamMailbox.asTeamMailbox(new MailAddress("marketing@james.org")).get();
        Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox)).block();
        Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> user2Identities = Flux.from(identityRepository.list(USER2))
            .filter(identity -> identity.email().equals(teamMailbox.asMailAddress()))
            .collectList()
            .block();

        assertThat(user2Identities).isEmpty();
    }

    @Test
    void shouldInterpolateLdapAttributesInSignatureOnInboxCreation() throws Exception {
        LdapRepositoryConfiguration ldapRepositoryConfiguration = LdapRepositoryConfiguration.from(ldapRepositoryConfigurationWithVirtualHosting(ldapContainer));
        InMemoryIntegrationResources freshResources = InMemoryIntegrationResources.defaultResources();
        InMemoryMailboxManager freshMailboxManager = freshResources.getMailboxManager();
        SubscriptionManager freshSubscriptionManager = new StoreSubscriptionManager(freshMailboxManager.getMapperFactory(),
            freshMailboxManager.getMapperFactory(), freshMailboxManager.getEventBus());
        TeamMailboxRepository freshTeamMailboxRepository = new TeamMailboxRepositoryImpl(freshMailboxManager, freshSubscriptionManager, freshMailboxManager.getMapperFactory(), Set.of());
        IdentityRepository freshIdentityRepository = new IdentityRepository(new MemoryCustomIdentityDAO(createEventBus()),
            createDefaultIdentitySupplier(ldapRepositoryConfiguration, freshTeamMailboxRepository, freshMailboxManager));
        IdentityProvisionListener freshTestee = new IdentityProvisionListener(ldapRepositoryConfiguration, freshIdentityRepository,
            new DefaultSignatureTextFactory(new MemoryJmapSettingsRepository(),
                signatureConfigurationWithLdapPlaceholders()), ImmutableList.of());
        freshMailboxManager.getEventBus().register(freshTestee);

        Mono.from(freshMailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), freshMailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(freshIdentityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo("firstname1 surname1");
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo("<p>firstname1 surname1</p>");
        });
    }

    @Test
    void shouldInterpolateExtraLdapAttributeInSignatureOnInboxCreation() throws Exception {
        LdapRepositoryConfiguration ldapRepositoryConfiguration = LdapRepositoryConfiguration.from(ldapRepositoryConfigurationWithVirtualHosting(ldapContainer));
        InMemoryIntegrationResources freshResources = InMemoryIntegrationResources.defaultResources();
        InMemoryMailboxManager freshMailboxManager = freshResources.getMailboxManager();
        SubscriptionManager freshSubscriptionManager = new StoreSubscriptionManager(freshMailboxManager.getMapperFactory(),
            freshMailboxManager.getMapperFactory(), freshMailboxManager.getEventBus());
        TeamMailboxRepository freshTeamMailboxRepository = new TeamMailboxRepositoryImpl(freshMailboxManager, freshSubscriptionManager, freshMailboxManager.getMapperFactory(), Set.of());
        IdentityRepository freshIdentityRepository = new IdentityRepository(new MemoryCustomIdentityDAO(createEventBus()),
            createDefaultIdentitySupplier(ldapRepositoryConfiguration, freshTeamMailboxRepository, freshMailboxManager));
        IdentityProvisionListener freshTestee = new IdentityProvisionListener(ldapRepositoryConfiguration, freshIdentityRepository,
            new DefaultSignatureTextFactory(new MemoryJmapSettingsRepository(),
                signatureConfigurationWithExtraAttribute()), ImmutableList.of("description"));
        freshMailboxManager.getEventBus().register(freshTestee);

        Mono.from(freshMailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), freshMailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(freshIdentityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo("James user 1");
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo("<p>James user 1</p>");
        });
    }

    @Test
    void shouldLeaveUnknownLdapPlaceholdersAsIsOnInboxCreation() throws Exception {
        LdapRepositoryConfiguration ldapRepositoryConfiguration = LdapRepositoryConfiguration.from(ldapRepositoryConfigurationWithVirtualHosting(ldapContainer));
        InMemoryIntegrationResources freshResources = InMemoryIntegrationResources.defaultResources();
        InMemoryMailboxManager freshMailboxManager = freshResources.getMailboxManager();
        SubscriptionManager freshSubscriptionManager = new StoreSubscriptionManager(freshMailboxManager.getMapperFactory(),
            freshMailboxManager.getMapperFactory(), freshMailboxManager.getEventBus());
        TeamMailboxRepository freshTeamMailboxRepository = new TeamMailboxRepositoryImpl(freshMailboxManager, freshSubscriptionManager, freshMailboxManager.getMapperFactory(), Set.of());
        IdentityRepository freshIdentityRepository = new IdentityRepository(new MemoryCustomIdentityDAO(createEventBus()),
            createDefaultIdentitySupplier(ldapRepositoryConfiguration, freshTeamMailboxRepository, freshMailboxManager));
        IdentityProvisionListener freshTestee = new IdentityProvisionListener(ldapRepositoryConfiguration, freshIdentityRepository,
            new DefaultSignatureTextFactory(new MemoryJmapSettingsRepository(),
                signatureConfigurationWithUnknownPlaceholder()), ImmutableList.of());
        freshMailboxManager.getEventBus().register(freshTestee);

        Mono.from(freshMailboxManager.createMailboxReactive(MailboxPath.inbox(USER1), freshMailboxManager.createSystemSession(USER1)))
            .subscribeOn(Schedulers.boundedElastic())
            .block();

        List<Identity> userSetIdentities = Flux.from(freshIdentityRepository.list(USER1))
            .filter(Identity::mayDelete)
            .collectList()
            .block();

        SoftAssertions.assertSoftly(softly -> {
            softly.assertThat(userSetIdentities).hasSize(1);
            softly.assertThat(userSetIdentities.getFirst().textSignature()).isEqualTo("Hello {ldap:noSuchAttr}");
            softly.assertThat(userSetIdentities.getFirst().htmlSignature()).isEqualTo("<p>Hello {ldap:noSuchAttr}</p>");
        });
    }

    private DefaultIdentitySupplier createDefaultIdentitySupplier(LdapRepositoryConfiguration ldapRepositoryConfiguration,
                                                                  TeamMailboxRepository teamMailboxRepository,
                                                                  InMemoryMailboxManager mailboxManager) throws Exception {
        MemoryDomainList domainList = new MemoryDomainList(mock(DNSService.class));
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(Domain.of("james.org"));
        ReadOnlyUsersLDAPRepository ldapUserRepository = new ReadOnlyUsersLDAPRepository(domainList, new NoopGaugeRegistry(), ldapRepositoryConfiguration);
        ldapUserRepository.init();
        MemoryRecipientRewriteTable rrt = new MemoryRecipientRewriteTable();
        rrt.setUsersRepository(ldapUserRepository);
        rrt.setDomainList(domainList);
        rrt.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED);
        CanSendFrom canSendFrom = new TMailCanSendFrom(new AliasReverseResolverImpl(rrt), teamMailboxRepository, mailboxManager);

        return new DefaultIdentitySupplier(canSendFrom, ldapUserRepository);
    }

    private HierarchicalConfiguration<ImmutableNode> signatureConfiguration(String defaultLanguage) {
        return configuration("""
            <listeners>
                <listener>
                    <configuration>
                        <defaultText>
                            <defaultLanguage>%s</defaultLanguage>
                            <en>
                                <textSignature><![CDATA[%s]]></textSignature>
                                <htmlSignature><![CDATA[%s]]></htmlSignature>
                            </en>
                            <fr>
                                <textSignature><![CDATA[%s]]></textSignature>
                                <htmlSignature><![CDATA[%s]]></htmlSignature>
                            </fr>
                        </defaultText>
                    </configuration>
                </listener>
            </listeners>
            """.formatted(defaultLanguage, EN_TEXT, EN_HTML, FR_TEXT, FR_HTML));
    }

    private HierarchicalConfiguration<ImmutableNode> signatureConfigurationWithLdapPlaceholders() {
        return configuration("""
            <listeners>
                <listener>
                    <configuration>
                        <defaultText>
                            <defaultLanguage>en</defaultLanguage>
                            <en>
                                <textSignature><![CDATA[{ldap:givenName} {ldap:sn}]]></textSignature>
                                <htmlSignature><![CDATA[<p>{ldap:givenName} {ldap:sn}</p>]]></htmlSignature>
                            </en>
                        </defaultText>
                    </configuration>
                </listener>
            </listeners>
            """);
    }

    private HierarchicalConfiguration<ImmutableNode> signatureConfigurationWithExtraAttribute() {
        return configuration("""
            <listeners>
                <listener>
                    <configuration>
                        <defaultText>
                            <defaultLanguage>en</defaultLanguage>
                            <en>
                                <textSignature><![CDATA[{ldap:description}]]></textSignature>
                                <htmlSignature><![CDATA[<p>{ldap:description}</p>]]></htmlSignature>
                            </en>
                        </defaultText>
                    </configuration>
                </listener>
            </listeners>
            """);
    }

    private HierarchicalConfiguration<ImmutableNode> signatureConfigurationWithUnknownPlaceholder() {
        return configuration("""
            <listeners>
                <listener>
                    <configuration>
                        <defaultText>
                            <defaultLanguage>en</defaultLanguage>
                            <en>
                                <textSignature><![CDATA[Hello {ldap:noSuchAttr}]]></textSignature>
                                <htmlSignature><![CDATA[<p>Hello {ldap:noSuchAttr}</p>]]></htmlSignature>
                            </en>
                        </defaultText>
                    </configuration>
                </listener>
            </listeners>
            """);
    }

    private HierarchicalConfiguration<ImmutableNode> configuration(String rawConfiguration) {
        XMLConfiguration configuration = new XMLConfiguration();
        try {
            FileHandler fileHandler = new FileHandler(configuration);
            fileHandler.load(new StringReader(rawConfiguration));
        } catch (ConfigurationException e) {
            throw new RuntimeException(e);
        }
        return configuration.configurationAt("listener.configuration");
    }
}
