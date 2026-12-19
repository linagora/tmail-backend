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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.jmap.api.model.AccountId;
import org.apache.james.server.core.MimeMessageSource;
import org.apache.james.server.core.MimeMessageWrapper;
import org.apache.mailet.Attribute;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailContext;
import org.apache.mailet.base.test.FakeMatcherConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.james.jmap.contact.ContactFields;
import com.linagora.tmail.james.jmap.contact.InMemoryEmailAddressContactSearchEngine;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class ContactSuspiciousDisplayNameTest {
    private static final Domain DOMAIN = Domain.of("james.org");
    private static final MailAddress BOB = address("bob@james.org");
    private static final MailAddress ALICE = address("alice@james.org");
    private static final MailAddress JOHN_DOE = address("john-doe@james.org");
    private static final MailAddress EXTERNAL_JOHN = address("john@partner.org");
    private static final MailAddress ATTACKER = address("attacker@evil.org");

    private InMemoryEmailAddressContactSearchEngine contacts;
    private ContactSuspiciousDisplayName testee;

    @BeforeEach
    void setUp() throws Exception {
        contacts = new InMemoryEmailAddressContactSearchEngine();
        testee = new ContactSuspiciousDisplayName(contacts);
        testee.init(FakeMatcherConfig.builder()
            .matcherName("ContactSuspiciousDisplayName")
            .mailetContext(localContext())
            .build());
    }

    @Test
    void shouldNotMatchANameUnknownToTheRecipient() throws Exception {
        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void detectorShouldSupportALongWordOfJoinedLetters() {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");
        List<String> tokens = List.of("John", "Doe");
        List<String> rawWords = List.of("John", "Doe", "a" + ".a".repeat(50_000));
        DisplayNameUsurpationDetector.Sender sender = new DisplayNameUsurpationDetector.Sender(tokens, tokens, rawWords,
            Optional.of(ATTACKER), new DisplayNameUsurpationDetector.Origin.External());

        List<MailAddress> suspicious = Flux.from(new ContactDisplayNameUsurpationDetector(contacts).suspiciousRecipients(sender, List.of(BOB)))
            .collectList()
            .block();

        assertThat(suspicious).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchAPersonalContactSendingFromItsAddress() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", EXTERNAL_JOHN, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchTheNameOfAPersonalContactFromAnotherAddress() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchOnlyTheRecipientsKnowingTheName() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB, ALICE));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldIgnoreAccentsCaseAndOrder() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "Hélène", "Durand");

        Collection<MailAddress> matched = testee.match(mail("DURAND, helene", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchAContactBearingOnlyALongerToken() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "Jeanne", "Doe");

        Collection<MailAddress> matched = testee.match(mail("Jean Doe", ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnExternalMailTakingTheNameOfAUserOfTheDomainEvenFromItsAddress() throws Exception {
        domainContact(JOHN_DOE, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", JOHN_DOE, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchTheAuthenticatedUserOfTheDomain() throws Exception {
        domainContact(JOHN_DOE, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", JOHN_DOE, BOB), JOHN_DOE));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchTheAuthenticatedUserSendingFromAnotherAddress() throws Exception {
        // An alias, a team mailbox: the authenticated user vouches for its own name
        domainContact(JOHN_DOE, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", address("marketing@james.org"), BOB), JOHN_DOE));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnAuthenticatedUserTakingTheNameOfAnotherUser() throws Exception {
        domainContact(JOHN_DOE, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", ALICE, BOB), ALICE));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchAnInternalMailFromTheAddressOfTheUser() throws Exception {
        domainContact(JOHN_DOE, "John", "Doe");

        Collection<MailAddress> matched = testee.match(internal(mail("John Doe", JOHN_DOE, BOB)));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotLetACollectedContactVouchForTheNameOfAUserOfTheDomain() throws Exception {
        // Bob once replied to the attacker, collecting "John Doe <attacker@evil.org>"
        domainContact(JOHN_DOE, "John", "Doe");
        personalContact(BOB, ATTACKER, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotLetACollectedContactVouchForTheNameOfAUserOfTheDomainInAForwardedMail() throws Exception {
        // A forward is sent by a mailet: its From address vouches, but not through a collected contact
        domainContact(JOHN_DOE, "John", "Doe");
        personalContact(BOB, ATTACKER, "John", "Doe");

        Collection<MailAddress> matched = testee.match(internal(mail("John Doe", ATTACKER, BOB)));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchADisplayNameWithinQuotes() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("'John Doe'", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchADisplayNameSeparatedByUnusualSpaces() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John\u00A0Do\u200Be", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Jo\uFE0Fhn Doe", // variation selector
        "Jo\uDB40\uDD00hn Doe", // variation selector supplement
        "Jo\u034Fhn Doe", // combining grapheme joiner
        "John\u3164Doe", // hangul filler
        "John\u115FDoe", // hangul choseong filler
        "John\uFFA0Doe", // halfwidth hangul filler
        "John\u2800Doe", // braille blank
        "Jo\u17B4hn Doe", // khmer inherent vowel
        "Jo\uFFF9hn Doe", // interlinear annotation anchor
        "J\u0585hn Doe", // armenian o
        "J\u03BFhn D\u03BF\u0435"}) // greek and cyrillic o, cyrillic e
    void shouldMatchADisplayNameHoldingCharactersDisplayingAsNothingOrAsASpace(String displayName) throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail(displayName, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\u202EeoD nhoJ", // right to left override
        "\u202DJohn Doe"}) // left to right override
    void shouldMatchADisplayNameReorderingItsText(String displayName) throws Exception {
        // Displayed in another order than written: suspicious without search
        Collection<MailAddress> matched = testee.match(mail(displayName, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\u202B\u0645\u062D\u0645\u062F \u0639\u0644\u064A\u202C", // an arabic name in a right to left embedding
        "\u2067\u0645\u062D\u0645\u062F \u0639\u0644\u064A\u2069", // an arabic name in a right to left isolate
        "\u202C"}) // a lone pop directional formatting
    void shouldNotMatchADisplayNameWithAnEmbeddingOrAnIsolate(String displayName) throws Exception {
        // The letters are displayed in the order they are written
        Collection<MailAddress> matched = testee.match(mail(displayName, ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnEmbeddedDisplayNameOfAContact() throws Exception {
        // Dropped, the embedding does not hide the name
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("\u202BJohn Doe\u202C", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchADisplayNameWithADirectionMark() throws Exception {
        // A mark does not reorder the text
        Collection<MailAddress> matched = testee.match(mail("\u200FJohn Doe", ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchARawUtf8DisplayName() throws Exception {
        // Not encoded (RFC 6532): the message James receives decodes it as UTF-8
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");
        byte[] raw = "From: J\u043Ehn Doe <attacker@evil.com>\r\nSubject: test\r\n\r\nbody\r\n".getBytes(StandardCharsets.UTF_8);
        MimeMessage message = new MimeMessageWrapper(new MimeMessageSource() {
            @Override
            public String getSourceId() {
                return "raw";
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(raw);
            }

            @Override
            public long getMessageSize() {
                return raw.length;
            }
        });

        Collection<MailAddress> matched = testee.match(mail(message, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchAFromHeaderWithSeveralAddresses() throws Exception {
        // A client may display any of them
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addHeader("From", "<noreply@partner.org>, \"Nobody Known\" <attacker@evil.com>")
            .build();

        Collection<MailAddress> matched = testee.match(mail(message, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchSeveralFromHeaders() throws Exception {
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addHeader("From", "<noreply@partner.org>")
            .addHeader("From", "\"Nobody Known\" <attacker@evil.com>")
            .build();

        Collection<MailAddress> matched = testee.match(mail(message, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"Jean Dupont\": attacker@evil.com;", // a group: its name may be displayed
        "Jean Dupont:;", // an empty group
        "undisclosed-senders:;",
        "Jean Dupont", // not an address: may be displayed as is
        "\"Jean Dupont\" attacker@evil.com",
        "Jean Dupont <>",
        "", // a From header holding no address
        " "})
    void shouldMatchAFromHeaderThatIsNotAMailbox(String from) throws Exception {
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .addHeader("From", from)
            .build();

        Collection<MailAddress> matched = testee.match(mail(message, ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchWithoutFromHeader() throws Exception {
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .setSubject("no from")
            .build();

        Collection<MailAddress> matched = testee.match(mail(message, ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchWhenTheCandidatesAreTruncated() throws Exception {
        // The namesake may be among the contacts left out
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("john" + i + "@partner.org"), "John", "Smith" + i);
        }

        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotLetAPersonalNamesakeVouchWhenTheCandidatesAreTruncated() throws Exception {
        // The contact of the domain is left out of the candidates: the collected contact of the attacker can not vouch
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES - 1; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        personalContact(BOB, ATTACKER, "John", "Doe");
        domainContact(address("zjohn@james.org"), "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("John Doe", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchWhenTheContactOfTheFromAddressIsLeftOutOfTheTruncatedCandidates() throws Exception {
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        MailAddress johnDoe = address("zjohn@james.org");
        domainContact(johnDoe, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", johnDoe, BOB), johnDoe));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWhenTheContactOfTheFromAddressIsWrittenInAnotherCase() throws Exception {
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        MailAddress johnDoe = address("zjohn@james.org");
        domainContact(johnDoe, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", address("ZJohn@james.org"), BOB), johnDoe));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldLetAnAuthenticatedSenderVouchWhenTheCandidatesAreTruncated() throws Exception {
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        MailAddress johnDoe = address("zjohn@other.org");
        personalContact(BOB, johnDoe, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", johnDoe, BOB), johnDoe));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldLetTheContactOfTheAuthenticatedUserVouchWhenSendingFromAnAlias() throws Exception {
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        MailAddress johnDoe = address("zjohn@james.org");
        domainContact(johnDoe, "John", "Doe");

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", address("marketing@james.org"), BOB), johnDoe));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchAnAuthenticatedUserWithoutDomainTakingTheNameOfAContact() throws Exception {
        // Without virtual hosting, the authenticated user is bob: no address to look its contacts for
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");
        FakeMail mail = mail("John Doe", address("marketing@james.org"), BOB);
        mail.setAttribute(new Attribute(Mail.SMTP_AUTH_USER, AttributeValue.of("bob")));

        Collection<MailAddress> matched = testee.match(mail);

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldLetAContactOfAnAddressBookVouch() throws Exception {
        for (int i = 0; i < ContactDisplayNameUsurpationDetector.MAX_CANDIDATES; i++) {
            personalContact(BOB, address("a" + i + "@partner.org"), "John", "Smith" + i);
        }
        MailAddress johnDoe = address("zjohn@other.org");
        Mono.from(contacts.index(AccountId.fromUsername(Username.fromMailAddress(BOB)), new ContactFields(johnDoe, "John", "Doe"), "book")).block();

        Collection<MailAddress> matched = testee.match(authenticated(mail("John Doe", johnDoe, BOB), johnDoe));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotSearchAWordSplitByPunctuationAsItIsWritten() throws Exception {
        // "Dupont,Jean" is searched as "dupont" or "jean" by the index: a search of every contact named Jean
        InMemoryEmailAddressContactSearchEngine searchEngine = spy(contacts);
        ContactSuspiciousDisplayName matcher = new ContactSuspiciousDisplayName(searchEngine);
        matcher.init(FakeMatcherConfig.builder()
            .matcherName("ContactSuspiciousDisplayName")
            .mailetContext(localContext())
            .build());

        matcher.match(mail("Dupont,Jean", ATTACKER, BOB));

        verify(searchEngine, never()).autoComplete(any(), eq("Dupont,Jean"), anyInt());
    }

    @Test
    void shouldSearchAWordHoldingPunctuationAsItIsWritten() throws Exception {
        // The contact index stores "O'Brien" as one word: "Brien" does not find it
        InMemoryEmailAddressContactSearchEngine searchEngine = spy(contacts);
        ContactSuspiciousDisplayName matcher = new ContactSuspiciousDisplayName(searchEngine);
        matcher.init(FakeMatcherConfig.builder()
            .matcherName("ContactSuspiciousDisplayName")
            .mailetContext(localContext())
            .build());
        personalContact(BOB, EXTERNAL_JOHN, "John", "O'Brien");

        Collection<MailAddress> matched = matcher.match(mail("John O'Brien", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
        verify(searchEngine).autoComplete(any(), eq("O'Brien"), anyInt());
    }

    @Test
    void shouldMatchAnOversizedDisplayName() throws Exception {
        Collection<MailAddress> matched = testee.match(mail("x".repeat(AbstractSuspiciousDisplayName.MAX_DISPLAY_NAME_LENGTH + 1), ATTACKER, BOB, ALICE));

        assertThat(matched).containsOnly(BOB, ALICE);
    }

    @Test
    void shouldMatchADisplayNameOfTooManyWords() throws Exception {
        Collection<MailAddress> matched = testee.match(mail("a ".repeat(AbstractSuspiciousDisplayName.MAX_DISPLAY_NAME_WORDS + 1), ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchADisplayNameAtTheLimits() throws Exception {
        Collection<MailAddress> matched = testee.match(mail("a ".repeat(AbstractSuspiciousDisplayName.MAX_DISPLAY_NAME_WORDS).trim(), ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldMatchADisplayNameOfCyrillicLookalikes() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("J\u043Ehn D\u043Ee", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchAFullwidthDisplayName() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("\uFF2A\uFF4F\uFF48\uFF4E Doe", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchTheNameOfACyrillicContact() throws Exception {
        // Written as the contact, not folded away from it
        personalContact(BOB, EXTERNAL_JOHN, "\u0418\u0432\u0430\u043D", "\u041F\u0435\u0442\u0440\u043E\u0432");

        Collection<MailAddress> matched = testee.match(mail("\u0418\u0432\u0430\u043D \u041F\u0435\u0442\u0440\u043E\u0432", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldMatchANameOfShortWords() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "Li", "Wu");

        Collection<MailAddress> matched = testee.match(mail("Wu Li", ATTACKER, BOB));

        assertThat(matched).containsOnly(BOB);
    }

    @Test
    void shouldNotMatchANameOfShortWordsWithinOtherWords() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "Eli", "Wuster");

        Collection<MailAddress> matched = testee.match(mail("Li Wu", ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    @Test
    void shouldNotMatchWithoutDisplayName() throws Exception {
        personalContact(BOB, EXTERNAL_JOHN, "John", "Doe");

        Collection<MailAddress> matched = testee.match(mail("", ATTACKER, BOB));

        assertThat(matched).isEmpty();
    }

    // james.org is a local domain
    private static FakeMailContext localContext() {
        FakeMailContext mailetContext = spy(FakeMailContext.defaultContext());
        when(mailetContext.isLocalServer(DOMAIN)).thenReturn(true);
        return mailetContext;
    }

    private void personalContact(MailAddress owner, MailAddress address, String firstname, String surname) {
        Mono.from(contacts.index(AccountId.fromUsername(Username.fromMailAddress(owner)), new ContactFields(address, firstname, surname))).block();
    }

    private void domainContact(MailAddress address, String firstname, String surname) {
        Mono.from(contacts.index(DOMAIN, new ContactFields(address, firstname, surname))).block();
    }

    private static FakeMail authenticated(FakeMail mail, MailAddress user) {
        mail.setAttribute(new Attribute(Mail.SMTP_AUTH_USER, AttributeValue.of(user.asString())));
        return mail;
    }

    private static FakeMail internal(FakeMail mail) {
        mail.setAttribute(Mail.SENT_BY_MAILET_ATTRIBUTE);
        return mail;
    }

    private static FakeMail mail(String displayName, MailAddress from, MailAddress... recipients) throws Exception {
        return mail(MimeMessageBuilder.mimeMessageBuilder()
            .addFrom(new InternetAddress(from.asString(), displayName))
            .build(), from, recipients);
    }

    private static FakeMail mail(MimeMessage message, MailAddress from, MailAddress... recipients) throws Exception {
        return FakeMail.builder()
            .name("test")
            .sender(from)
            .recipients(recipients)
            .mimeMessage(message)
            .build();
    }

    private static MailAddress address(String value) {
        try {
            return new MailAddress(value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
