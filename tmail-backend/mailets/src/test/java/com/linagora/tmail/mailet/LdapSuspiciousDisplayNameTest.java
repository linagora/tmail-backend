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

package com.linagora.tmail.mailet;

import static org.apache.james.user.ldap.DockerLdapSingleton.ADMIN;
import static org.apache.james.user.ldap.DockerLdapSingleton.ADMIN_PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.util.Collection;
import java.util.Optional;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.apache.commons.configuration2.HierarchicalConfiguration;
import org.apache.commons.configuration2.plist.PropertyListConfiguration;
import org.apache.commons.configuration2.tree.ImmutableNode;
import org.apache.james.UserEntityValidator;
import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.rrt.api.RecipientRewriteTableConfiguration;
import org.apache.james.rrt.lib.MappingSource;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.user.ldap.DockerLdapSingleton;
import org.apache.james.user.ldap.LDAPConnectionFactory;
import org.apache.james.user.ldap.LdapGenericContainer;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.mailet.Attribute;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailContext;
import org.apache.mailet.base.test.FakeMatcherConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.common.collect.ImmutableList;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;

class LdapSuspiciousDisplayNameTest {
    static LdapGenericContainer ldapContainer = DockerLdapSingleton.ldapContainer;

    private static final String USER_BASE = "ou=people,dc=james,dc=org";
    private static final String EMPTY_BASE = "ou=empty,dc=james,dc=org";
    private static final MailAddress RECIPIENT = newAddress("recipient@james.org");
    private static final MailAddress SENDER = newAddress("attacker@external.org");
    private static final Domain DOMAIN = Domain.of("james.org");

    private MemoryRecipientRewriteTable recipientRewriteTable;
    private MemoryDomainList domainList;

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
        domainList = new MemoryDomainList((DNSService) null);
        domainList.configure(DomainListConfiguration.DEFAULT);
        domainList.addDomain(DOMAIN);
        recipientRewriteTable = new MemoryRecipientRewriteTable();
        recipientRewriteTable.setDomainList(domainList);
        recipientRewriteTable.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED);
        recipientRewriteTable.setUsersRepository(MemoryUsersRepository.withVirtualHosting(domainList));
        recipientRewriteTable.setUserEntityValidator(UserEntityValidator.NOOP);
    }

    // --- match cases ---

    @Test
    void shouldMatchWhenDisplayNameMatchesLdapUser() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenDisplayNameHasLeadingStopWord() throws Exception {
        // "Mr" is filtered → remaining tokens [John, Doe] → match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Mr John Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenDisplayNameHasParentheses() throws Exception {
        // "(John Doe)" → punctuation stripped → [John, Doe] → match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("(John Doe)", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenDisplayNameHasComma() throws Exception {
        // "John, Doe" → comma stripped → [John, Doe] → match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John, Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenDisplayNameHasDot() throws Exception {
        // "John. Doe." → dots stripped → [John, Doe] → match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John. Doe.", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenShortTokenFiltered() throws Exception {
        // "Jo Doe" → "Jo" < 3 chars filtered → tokens [Doe] → substring match on "John Doe"
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Jo Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWithCustomStopWords() throws Exception {
        // "Dr" added as stop word via condition → "Dr John Doe" → [John, Doe] → match
        LdapSuspiciousDisplayName testee = buildTesteeWithCondition(USER_BASE + "?stopWords=Dr");

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Dr John Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenConditionIsEmpty() throws Exception {
        // empty condition → falls back to configuration.getUserBase() = ou=people,dc=james,dc=org
        LdapSuspiciousDisplayName testee = buildTesteeWithCondition("");

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    // --- origin: from outside, authenticated, internal ---

    @Test
    void shouldMatchAnExternalMailWhateverItsAddresses() throws Exception {
        // From outside, the addresses prove nothing: even the ones of John Doe do not vouch for the sender
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);
        MailAddress johnDoe = newAddress("john-doe@james.org");

        Collection<MailAddress> matched = testee.match(mail("John Doe", johnDoe, johnDoe));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldNotMatchWhenAuthenticatedAsTheLdapUser() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("john-doe@james.org")), "john-doe@james.org"));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenAuthenticatedByJmapAsTheLdapUser() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedByJmap(mailWithFromDisplayName("John Doe", newAddress("john-doe@james.org")), "john-doe@james.org"));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchWhenTheAuthenticatedUserTakesTheDisplayNameOfAnotherUser() throws Exception {
        // bob may change his display name, but not take the one of John Doe
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("bob@james.org")), "bob@james.org"));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldNotMatchWhenTheAuthenticatedUserChangesItsDisplayNameToNoUser() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("Captain Bob", newAddress("bob@james.org")), "bob@james.org"));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenTheAuthenticatedUserSendsFromAnotherAddressUnderItsOwnName() throws Exception {
        // An alias, a team mailbox: the authenticated user vouches for its own name, whatever the address
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("marketing@james.org")), "john-doe@james.org"));

        assertThat(matched).isEmpty();
    }
    @Test
    void shouldNotMatchADelegateSendingUnderTheNameOfTheDelegator() throws Exception {
        // bob sends from the address of John Doe, as SMTP and JMAP checked he can: a delegation
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("john-doe@james.org")), "bob@james.org"));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchWhenTheAuthenticatedUserTakesTheNameOfAnotherSenderOfTheSameAddress() throws Exception {
        // bob and John Doe both send from marketing@james.org: bob does not take the name of John Doe
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("marketing@james.org")), "bob@james.org"));

        assertThat(matched).containsOnly(RECIPIENT);
    }
    @Test
    void shouldNotMatchAnInternalMailFromTheAddressOfTheLdapUser() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("john-doe@james.org"))));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchAnInternalMailFromAnAliasOfTheLdapUser() throws Exception {
        // The alias stands for the user, as RRT resolves it
        recipientRewriteTable.addAliasMapping(MappingSource.fromUser("jdoe", DOMAIN), "john-doe@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("jdoe@james.org"))));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchAnInternalMailFromADomainAliasOfTheLdapUser() throws Exception {
        domainList.addDomain(Domain.of("alias.org"));
        recipientRewriteTable.addDomainAliasMapping(MappingSource.fromDomain(Domain.of("alias.org")), DOMAIN);
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("john-doe@alias.org"))));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnInternalMailFromAnAliasOfSeveralUsers() throws Exception {
        // Shared by several users: it is the address of none of them
        recipientRewriteTable.addAliasMapping(MappingSource.fromUser("team", DOMAIN), "john-doe@james.org");
        recipientRewriteTable.addAliasMapping(MappingSource.fromUser("team", DOMAIN), "bob@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("team@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAnInternalMailFromAnAliasOfTheLdapUserThatIsAlsoAGroup() throws Exception {
        // Shared with bob through the group: not the address of John Doe
        recipientRewriteTable.addAliasMapping(MappingSource.fromUser("team", DOMAIN), "john-doe@james.org");
        recipientRewriteTable.addGroupMapping(MappingSource.fromUser("team", DOMAIN), "bob@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("team@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAnInternalMailFromAGroupOfTheLdapUser() throws Exception {
        recipientRewriteTable.addGroupMapping(MappingSource.fromUser("team", DOMAIN), "john-doe@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("team@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAnInternalMailFromAnAddressForwardedToTheLdapUser() throws Exception {
        recipientRewriteTable.addForwardMapping(MappingSource.fromUser("someone", DOMAIN), "john-doe@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("someone@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAnExternalMailFromAnAliasOfTheLdapUser() throws Exception {
        // From outside, the addresses prove nothing: they are not resolved
        recipientRewriteTable.addAliasMapping(MappingSource.fromUser("jdoe", DOMAIN), "john-doe@james.org");
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", newAddress("jdoe@james.org")));

        assertThat(matched).containsOnly(RECIPIENT);
    }
    @Test
    void shouldMatchWhenSenderIsAnUnrelatedLocalAddress() throws Exception {
        // jdoe@james.org is not an alias of john-doe@james.org → John Doe cannot send from it → suspicious
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("jdoe@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenSenderIsNotAValidUsername() throws Exception {
        // -jdoe@james.org is a valid mail address but not a valid username: nobody can vouch for it → suspicious
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("-jdoe@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAnInternalMailFromATeamMailbox() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("marketing@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }
    // --- tenants: the domains of the recipients ---

    @Test
    void shouldNotMatchWhenTheLdapUserIsNotInTheDomainOfTheRecipients() throws Exception {
        // John Doe is a user of james.org: a mail to another tenant does not usurp him
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER, newAddress("recipient@other.org")));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchOnlyTheRecipientsOfTheTenantOfTheLdapUser() throws Exception {
        // From outside, each recipient learns only about its own tenant
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER, newAddress("recipient@other.org"), RECIPIENT));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchWhenTheAuthenticatedUserTakesTheNameOfAUserOfTheTenantOfTheRecipient() throws Exception {
        // The homonyms are searched in the tenant of the recipient too
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("John Doe", newAddress("bob@other.org")), "bob@other.org"));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldNotMatchWhenTheAuthenticatedUserTakesTheNameOfAUserOfNeitherTenant() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(
            mailWithFromDisplayName("John Doe", newAddress("bob@other.org"), newAddress("recipient@other.org")), "bob@other.org"));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAForwardedExternalMailTakingTheNameOfAUserOfTheTenantOfTheRecipient() throws Exception {
        // A forward is sent by a mailet: its From address, of another tenant, does not hide the homonyms of the recipient
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", SENDER)));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldNotSearchTheTenantOfTheFromAddressOfAMailSentByAMailet() throws Exception {
        // A forward to another tenant: its recipient learns nothing about the users of the tenant of the From address
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(internal(
            mailWithFromDisplayName("John Doe", newAddress("x@james.org"), newAddress("recipient@other.org"))));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenAnAuthenticatedHomonymSendsAmongManyHomonyms() throws Exception {
        // Too many homonyms to be listed: LDAP is asked whether the authenticated user is one of them
        withHomonyms(LdapDisplayNameUsurpationDetector.MAX_HOMONYMS + 5, () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(authenticatedBySmtp(
                mailWithFromDisplayName("Homonym", newAddress("marketing@james.org")), "homonym-0@james.org"));

            assertThat(matched).isEmpty();
        });
    }

    @Test
    void shouldMatchWhenAnAuthenticatedUserTakesANameOfManyHomonyms() throws Exception {
        withHomonyms(LdapDisplayNameUsurpationDetector.MAX_HOMONYMS + 5, () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(authenticatedBySmtp(
                mailWithFromDisplayName("Homonym", newAddress("marketing@james.org")), "bob@james.org"));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }
    @Test
    void shouldMatchAllTheRecipientsWhenTheAuthenticatedUserTakesTheNameOfAUserOfItsTenant() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(authenticatedBySmtp(
            mailWithFromDisplayName("John Doe", newAddress("bob@james.org"), newAddress("recipient@other.org"), RECIPIENT), "bob@james.org"));

        assertThat(matched).containsOnly(newAddress("recipient@other.org"), RECIPIENT);
    }

    @Test
    void shouldMatchWhenTheRecipientIsInADomainAliasOfTheDomainOfTheLdapUser() throws Exception {
        // other.org is a domain alias of james.org, where John Doe is defined
        domainList.addDomain(Domain.of("other.org"));
        recipientRewriteTable.addDomainAliasMapping(MappingSource.fromDomain(Domain.of("other.org")), DOMAIN);
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER, newAddress("recipient@other.org")));

        assertThat(matched).containsOnly(newAddress("recipient@other.org"));
    }

    @Test
    void shouldMatchWhenTheRecipientIsInADomainMappedToTheDomainOfTheLdapUser() throws Exception {
        domainList.addDomain(Domain.of("other.org"));
        recipientRewriteTable.addDomainMapping(MappingSource.fromDomain(Domain.of("other.org")), DOMAIN);
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER, newAddress("recipient@other.org")));

        assertThat(matched).containsOnly(newAddress("recipient@other.org"));
    }

    @Test
    void shouldFollowASingleDomainMapping() throws Exception {
        // first.org → second.org → james.org: only second.org is searched
        domainList.addDomain(Domain.of("first.org"));
        domainList.addDomain(Domain.of("second.org"));
        recipientRewriteTable.addDomainAliasMapping(MappingSource.fromDomain(Domain.of("first.org")), Domain.of("second.org"));
        recipientRewriteTable.addDomainAliasMapping(MappingSource.fromDomain(Domain.of("second.org")), DOMAIN);
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER, newAddress("recipient@first.org")));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldReadTheDomainOfTheLdapUserFromTheConfiguredMailAttribute() throws Exception {
        // uid holds no domain: with it as the mail attribute, John Doe is in no tenant
        LdapSuspiciousDisplayName testee = buildTesteeWithCondition(USER_BASE + "?mailAttribute=uid");

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    // --- cost bounded by the sender, not by the number of matching users ---

    @ParameterizedTest
    @ValueSource(ints = {LdapDisplayNameUsurpationDetector.MAX_HOMONYMS, LdapDisplayNameUsurpationDetector.MAX_HOMONYMS + 1})
    void shouldMatchWhenTheSenderIsOnlyASecondUsernameValueOfAHomonym(int homonymCount) throws Exception {
        // The username of homonym-0 is its first mail value: alice@james.org, its second one, does not vouch for alice
        withHomonyms(homonymCount, Optional.of("alice@james.org"), () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(authenticatedBySmtp(mailWithFromDisplayName("Homonym", newAddress("alice@james.org")), "alice@james.org"));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldNotMatchAnInternalMailFromTheAddressOfOneOfManyHomonyms() throws Exception {
        int homonymCount = LdapDisplayNameUsurpationDetector.MAX_HOMONYMS + 5;
        withHomonyms(homonymCount, () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("Homonym", newAddress("homonym-" + (homonymCount - 1) + "@james.org"))));

            assertThat(matched).isEmpty();
        });
    }
    // --- no-match cases ---

    @Test
    void shouldNotMatchWhenOnlyFirstTokenMatchesAnEntry() throws Exception {
        // "Alice Doe" → (&(displayName=*Alice*)(displayName=*Doe*)) → "John Doe" lacks "Alice" → no match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Alice Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenOnlyLastTokenMatchesAnEntry() throws Exception {
        // "John Martin" → (&(displayName=*John*)(displayName=*Martin*)) → "John Doe" lacks "Martin" → no match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Martin", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenDisplayNameUnknownInLdap() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Alice Martin", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenNoDisplayName() throws Exception {
        // From: <attacker@external.org> — no personal name
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addFrom(new InternetAddress("attacker@external.org"))
            .build();
        FakeMail mail = FakeMail.builder()
            .name("test")
            .sender(SENDER)
            .recipient(RECIPIENT)
            .mimeMessage(message)
            .build();

        Collection<MailAddress> matched = testee.match(mail);

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenNoFromHeader() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder().build();
        FakeMail mail = FakeMail.builder()
            .name("test")
            .sender(SENDER)
            .recipient(RECIPIENT)
            .mimeMessage(message)
            .build();

        Collection<MailAddress> matched = testee.match(mail);

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenUserBasePointsToEmptyOU() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(EMPTY_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenAllTokensShorterThanThreeChars() throws Exception {
        // "Jo Do" → both < 3 chars → no tokens → no match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Jo Do", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenOnlyStopWordsRemainAfterTokenizing() throws Exception {
        // "Mr Mme" → both are stop words → no tokens → no match
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Mr Mme", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenCustomStopWordsDoNotFilterDefaultOnes() throws Exception {
        // condition replaces stop words with only "Dr" → "Mme" is no longer a stop word
        // "Mme John Doe" → tokens [Mme, John, Doe] → (&(*Mme*)(*John*)(*Doe*)) → "John Doe" lacks "Mme" → no match
        LdapSuspiciousDisplayName testee = buildTesteeWithCondition(USER_BASE + "?stopWords=Dr");

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Mme John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchADisplayNameOfCyrillicLookalikes() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("J\u043Ehn D\u043Ee", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchAFullwidthDisplayName() throws Exception {
        LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("\uFF2A\uFF4F\uFF48\uFF4E Doe", SENDER));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldMatchTheWholeNameOfShortWords() throws Exception {
        withUser("li-wu", "Li Wu", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Mr li wu", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldMatchANameOfShortWordsWithinALongerDisplayName() throws Exception {
        withUser("li-wu", "Dr Li Wu (Sales)", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Li Wu", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldNotMatchANameOfShortWordsWithinOtherWords() throws Exception {
        // "eli wuster" holds "li wu", not as whole words
        withUser("eli-wuster", "Eli Wuster", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Li Wu", SENDER));

            assertThat(matched).isEmpty();
        });
    }

    @Test
    void shouldMatchANameOfShortWordsInAnyOrder() throws Exception {
        withUser("li-wu", "Li Wu", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Wu Li", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldMatchANameOfShortWordsOfLookalikes() throws Exception {
        withUser("li-wu", "Li Wu", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("L\u0456 Wu", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldMatchANameOfShortWordsAmongFalsePositives() throws Exception {
        withUser("eli-wuster", "Eli Wuster", () -> withUser("li-wu", "Li Wu", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Li Wu", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        }));
    }

    @Test
    void shouldNotMatchTheAuthenticatedUserOfAShortName() throws Exception {
        withUser("li-wu", "Li Wu", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(authenticatedBySmtp(
                mailWithFromDisplayName("Li Wu", newAddress("li-wu@james.org")), "li-wu@james.org"));

            assertThat(matched).isEmpty();
        });
    }

    @Test
    void shouldSearchTheUsersUnderTheBaseOfTheirDomain() throws Exception {
        LDAPConnectionPool pool = new LDAPConnectionFactory(LdapRepositoryConfiguration.from(ldapRepositoryConfiguration(ldapContainer)))
            .getLdapConnectionPool();
        try {
            pool.add("dn: ou=other,dc=james,dc=org", "objectClass: organizationalUnit", "ou: other");
            pool.add("dn: uid=alice-other,ou=other,dc=james,dc=org",
                "objectClass: inetOrgPerson",
                "uid: alice-other",
                "cn: alice-other",
                "sn: Other",
                "displayName: Alice Other",
                "mail: alice@other.org");
            HierarchicalConfiguration<ImmutableNode> configuration = ldapRepositoryConfiguration(ldapContainer);
            configuration.addProperty("domains.other.org", "ou=other,dc=james,dc=org");
            LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
                LdapRepositoryConfiguration.from(configuration), recipientRewriteTable);
            testee.init(FakeMatcherConfig.builder()
                .matcherName("LdapSuspiciousDisplayName")
                .mailetContext(localContext())
                .build());

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("Alice Other", SENDER, newAddress("bob@other.org"), RECIPIENT));

            assertThat(matched).containsOnly(newAddress("bob@other.org"));
        } finally {
            pool.delete("uid=alice-other,ou=other,dc=james,dc=org");
            pool.delete("ou=other,dc=james,dc=org");
            pool.close();
        }
    }

    @Test
    void shouldNotMatchAnInternalMailFromTheAddressOfTheLdapUserWithoutVirtualHosting() throws Exception {
        // Usernames are local parts: the From address john-doe@james.org is the user john-doe
        LdapSuspiciousDisplayName testee = testeeWithoutVirtualHosting();

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("john-doe@james.org"))));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnInternalMailFromARemoteAddressWithTheLocalPartOfTheLdapUserWithoutVirtualHosting() throws Exception {
        // john-doe@attacker.com is not the user john-doe
        LdapSuspiciousDisplayName testee = testeeWithoutVirtualHosting();

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("john-doe@attacker.com"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    private LdapSuspiciousDisplayName testeeWithoutVirtualHosting() throws Exception {
        HierarchicalConfiguration<ImmutableNode> configuration = ldapRepositoryConfiguration(ldapContainer);
        configuration.setProperty("supportsVirtualHosting", false);
        configuration.setProperty("[@userIdAttribute]", "uid");
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
            LdapRepositoryConfiguration.from(configuration), recipientRewriteTable);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("LdapSuspiciousDisplayName")
            .mailetContext(localContext())
            .build());
        return testee;
    }

    @Test
    void shouldMatchAShortNameHoldingPunctuationAsItIsStored() throws Exception {
        // "O'Li" is no "O" and "Li" separated by spaces: it is also searched as it is written
        withUser("o-li", "O'Li", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("O'Li", SENDER));

            assertThat(matched).containsOnly(RECIPIENT);
        });
    }

    @Test
    void shouldNotMatchEveryUserWhenTheWrittenNameIsAStopWord() throws Exception {
        // The written form "O'Li" is a stop word: only "O" and "Li" are searched, which no user bears
        LdapSuspiciousDisplayName testee = buildTesteeWithCondition("?stopWords=O'Li");

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("O'Li", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldSearchOnlyTheUserBaseOfTheConditionWithVirtualHosting() throws Exception {
        HierarchicalConfiguration<ImmutableNode> configuration = ldapRepositoryConfiguration(ldapContainer);
        configuration.addProperty("domains.james.org", USER_BASE);
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
            LdapRepositoryConfiguration.from(configuration), recipientRewriteTable);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("LdapSuspiciousDisplayName")
            .mailetContext(localContext())
            .condition("ou=empty,dc=james,dc=org")
            .build());

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldSearchOnlyTheUserBaseOfTheConditionWithoutVirtualHosting() throws Exception {
        HierarchicalConfiguration<ImmutableNode> configuration = ldapRepositoryConfiguration(ldapContainer);
        configuration.setProperty("supportsVirtualHosting", false);
        configuration.setProperty("[@userIdAttribute]", "uid");
        configuration.addProperty("domains.james.org", USER_BASE);
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
            LdapRepositoryConfiguration.from(configuration), recipientRewriteTable);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("LdapSuspiciousDisplayName")
            .mailetContext(localContext())
            .condition("ou=empty,dc=james,dc=org")
            .build());

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnInternalMailFromALocalPartThatIsNoUsernameWithoutVirtualHosting() throws Exception {
        // owner@james.org is a valid address, owner no valid username (an ACL name): it vouches for nobody
        LdapSuspiciousDisplayName testee = testeeWithoutVirtualHosting();

        Collection<MailAddress> matched = testee.match(internal(mailWithFromDisplayName("John Doe", newAddress("owner@james.org"))));

        assertThat(matched).containsOnly(RECIPIENT);
    }

    @Test
    void shouldCountTheCharactersOfAWordAsDisplayed() throws Exception {
        // "𝐋𝐢" (mathematical bold) is two characters, as "Li": a short word, whole in the display name ("Eli Wuster" is
        // no "Li Wu"), not a token searched in it
        withUser("eli-wuster", "Eli Wuster", () -> {
            LdapSuspiciousDisplayName testee = buildTestee(USER_BASE);

            Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("𝐋𝐢 Wu", SENDER));

            assertThat(matched).isEmpty();
        });
    }

    @Test
    void shouldSearchOnlyTheUsersOfTheUsersRepository() throws Exception {
        // The filter of usersrepository.xml leaves John Doe out of the users
        HierarchicalConfiguration<ImmutableNode> configuration = ldapRepositoryConfiguration(ldapContainer);
        configuration.addProperty("[@filter]", "(!(mail=john-doe@james.org))");
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
            LdapRepositoryConfiguration.from(configuration), recipientRewriteTable);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("LdapSuspiciousDisplayName")
            .mailetContext(localContext())
            .build());

        Collection<MailAddress> matched = testee.match(mailWithFromDisplayName("John Doe", SENDER));

        assertThat(matched).isEmpty();
    }

    // --- helpers ---

    private LdapSuspiciousDisplayName buildTestee(String userBase) throws Exception {
        return buildTesteeWithCondition(userBase);
    }

    private LdapSuspiciousDisplayName buildTesteeWithCondition(String condition) throws Exception {
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(
            LdapRepositoryConfiguration.from(ldapRepositoryConfiguration(ldapContainer)), recipientRewriteTable);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("LdapSuspiciousDisplayName")
            .mailetContext(localContext())
            .condition(condition)
            .build());
        return testee;
    }

    private static FakeMail authenticatedBySmtp(FakeMail mail, String user) {
        mail.setAttribute(new Attribute(Mail.SMTP_AUTH_USER, AttributeValue.of(user)));
        return mail;
    }

    private static FakeMail authenticatedByJmap(FakeMail mail, String user) {
        mail.setAttribute(new Attribute(Mail.JMAP_AUTH_USER, AttributeValue.of(user)));
        return mail;
    }

    private static FakeMail internal(FakeMail mail) {
        mail.setAttribute(Mail.SENT_BY_MAILET_ATTRIBUTE);
        return mail;
    }

    private FakeMail mail(String displayName, MailAddress from, MailAddress envelopeSender) throws Exception {
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addFrom(new InternetAddress(from.asString(), displayName))
            .build();
        return FakeMail.builder()
            .name("test")
            .sender(envelopeSender)
            .recipient(RECIPIENT)
            .mimeMessage(message)
            .build();
    }

    private FakeMail mailWithFromDisplayName(String displayName, MailAddress sender) throws Exception {
        return mailWithFromDisplayName(displayName, sender, RECIPIENT);
    }

    private FakeMail mailWithFromDisplayName(String displayName, MailAddress sender, MailAddress... recipients) throws Exception {
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addFrom(new InternetAddress(sender.asString(), displayName))
            .build();
        return FakeMail.builder()
            .name("test")
            .sender(sender)
            .recipients(recipients)
            .mimeMessage(message)
            .build();
    }

    static HierarchicalConfiguration<ImmutableNode> ldapRepositoryConfiguration(LdapGenericContainer ldapContainer) {
        PropertyListConfiguration configuration = new PropertyListConfiguration();
        configuration.addProperty("[@ldapHost]", ldapContainer.getLdapHost());
        configuration.addProperty("[@principal]", "cn=admin,dc=james,dc=org");
        configuration.addProperty("[@credentials]", ADMIN_PASSWORD);
        configuration.addProperty("[@userBase]", USER_BASE);
        configuration.addProperty("[@userObjectClass]", "inetOrgPerson");
        configuration.addProperty("[@userIdAttribute]", "mail");
        configuration.addProperty("supportsVirtualHosting", true);
        configuration.addProperty("[@administratorId]", ADMIN.asString());
        configuration.addProperty("[@connectionTimeout]", "2000");
        configuration.addProperty("[@readTimeout]", "2000");
        return configuration;
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private void withHomonyms(int count, ThrowingRunnable test) throws Exception {
        withHomonyms(count, Optional.empty(), test);
    }

    // The first homonym may have a second mail value
    private void withHomonyms(int count, Optional<String> secondMailOfTheFirst, ThrowingRunnable test) throws Exception {
        LDAPConnectionPool pool = new LDAPConnectionFactory(LdapRepositoryConfiguration.from(ldapRepositoryConfiguration(ldapContainer)))
            .getLdapConnectionPool();
        try {
            for (int i = 0; i < count; i++) {
                ImmutableList.Builder<String> entry = ImmutableList.<String>builder().add(
                    "dn: uid=homonym-" + i + ",ou=people,dc=james,dc=org",
                    "objectClass: inetOrgPerson",
                    "uid: homonym-" + i,
                    "cn: homonym-" + i,
                    "sn: Homonym",
                    "displayName: Homonym " + i,
                    "mail: homonym-" + i + "@james.org");
                if (i == 0) {
                    secondMailOfTheFirst.ifPresent(mail -> entry.add("mail: " + mail));
                }
                pool.add(entry.build().toArray(String[]::new));
            }
            test.run();
        } finally {
            for (int i = 0; i < count; i++) {
                try {
                    pool.delete("uid=homonym-" + i + ",ou=people,dc=james,dc=org");
                } catch (LDAPException e) {
                    // best effort cleanup
                }
            }
            pool.close();
        }
    }

    private void withUser(String uid, String displayName, ThrowingRunnable test) throws Exception {
        LDAPConnectionPool pool = new LDAPConnectionFactory(LdapRepositoryConfiguration.from(ldapRepositoryConfiguration(ldapContainer)))
            .getLdapConnectionPool();
        try {
            pool.add("dn: uid=" + uid + ",ou=people,dc=james,dc=org",
                "objectClass: inetOrgPerson",
                "uid: " + uid,
                "cn: " + uid,
                "sn: " + uid,
                "displayName: " + displayName,
                "mail: " + uid + "@james.org");
            test.run();
        } finally {
            pool.delete("uid=" + uid + ",ou=people,dc=james,dc=org");
            pool.close();
        }
    }

    // The local domains are the ones of the domain list
    private FakeMailContext localContext() {
        FakeMailContext mailetContext = spy(FakeMailContext.defaultContext());
        doAnswer(invocation -> domainList.containsDomain(invocation.getArgument(0))).when(mailetContext).isLocalServer(any());
        return mailetContext;
    }

    private static MailAddress newAddress(String address) {
        try {
            return new MailAddress(address);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
