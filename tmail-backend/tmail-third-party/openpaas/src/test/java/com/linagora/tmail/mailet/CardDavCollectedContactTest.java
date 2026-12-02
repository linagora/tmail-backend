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

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.apache.james.core.MailAddress;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.DockerOpenPaasExtension;
import com.linagora.tmail.DockerOpenPaasSetup;
import com.linagora.tmail.OpenPaasUser;
import com.linagora.tmail.api.OpenPaasRestClient;
import com.linagora.tmail.configuration.DavConfiguration;
import com.linagora.tmail.dav.CardDavAddContactProcessor;
import com.linagora.tmail.dav.CardDavUtils;
import com.linagora.tmail.dav.DavClient;
import com.linagora.tmail.james.jmap.contact.ContactFields;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

class CardDavCollectedContactTest {
    private static final String CONTACTS_ADDRESS_BOOK = "contacts";

    @RegisterExtension
    static DockerOpenPaasExtension dockerOpenPaasExtension = new DockerOpenPaasExtension(DockerOpenPaasSetup.SINGLETON);

    private DavClient davClient;
    private CardDavCollectedContact mailet;
    private CardDavAddContactProcessor processor;
    private OpenPaasUser alice;

    @BeforeEach
    void setUp() throws Exception {
        DockerOpenPaasSetup setup = dockerOpenPaasExtension.dockerOpenPaasSetup();
        davClient = new DavClient(setup.davConfiguration());
        OpenPaasRestClient openPaasRestClient = new OpenPaasRestClient(setup.openPaasConfiguration());
        mailet = new CardDavCollectedContact(openPaasRestClient, davClient);
        mailet.init(FakeMailetConfig.builder().mailetName("CardDavCollectedContact").build());
        processor = new CardDavAddContactProcessor(davClient, openPaasRestClient);
        alice = dockerOpenPaasExtension.newTestUser();
    }

    @Test
    void shouldNotCollectRecipientAlreadyInContactsAddressBook() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Paul Known", "mailto:paul@external.test");

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void shouldNotCollectRecipientWhenContactsAddressBookHoldsItWithAnotherCase() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Paul Known", "PAUL@External.Test");

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void shouldNotCollectRecipientWithRegexCharactersAlreadyInContactsAddressBook() throws Exception {
        MailAddress paul = new MailAddress("pa$ul@external.test");
        addToContactsAddressBook("Paul Known", "pa$ul@external.test");

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void shouldNotCollectRecipientHeldAsSecondEmailOfAContact() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Paul Known", List.of(
            "EMAIL;TYPE=work:paul.work@external.test",
            "EMAIL;TYPE=home:paul@external.test"));

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void shouldNotCollectRecipientStoredWithAMailtoPrefix() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Paul Known", List.of("EMAIL:mailto:paul@external.test"));

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void shouldCollectRecipientWhenContactsAddressBookOnlyHoldsALongerAddress() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Other Paul", "xpaul@external.test");

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isTrue();
    }

    @Test
    void shouldCollectUnknownRecipient() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");

        mailet.service(mailFromAliceTo(paul));

        assertThat(isCollected(paul)).isTrue();
    }

    @Test
    void processorShouldNotCollectContactAlreadyInContactsAddressBook() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");
        addToContactsAddressBook("Paul Known", "mailto:paul@external.test");

        Mono.from(processor.process(alice.email(), ContactFields.of(paul, "Paul"))).block();

        assertThat(isCollected(paul)).isFalse();
    }

    @Test
    void processorShouldCollectUnknownContact() throws Exception {
        MailAddress paul = new MailAddress("paul@external.test");

        Mono.from(processor.process(alice.email(), ContactFields.of(paul, "Paul"))).block();

        assertThat(isCollected(paul)).isTrue();
    }

    private FakeMail mailFromAliceTo(MailAddress recipient) throws Exception {
        return FakeMail.builder()
            .name("mail1")
            .sender(alice.email().asString())
            .recipient(recipient)
            .build();
    }

    private boolean isCollected(MailAddress address) {
        return davClient.carddav(alice.email())
            .existsCollectedContact(alice.id(), CardDavUtils.createContactUid(address))
            .block();
    }

    private void addToContactsAddressBook(String fullName, String email) throws Exception {
        addToContactsAddressBook(fullName, List.of("EMAIL;TYPE=work:" + email));
    }

    private void addToContactsAddressBook(String fullName, List<String> emailProperties) throws Exception {
        String uid = UUID.randomUUID().toString();
        String vCard = """
            BEGIN:VCARD
            VERSION:4.0
            UID:%s
            FN:%s
            %s
            END:VCARD
            """.formatted(uid, fullName, String.join("\n", emailProperties)).replace("\n", "\r\n");
        DavConfiguration davConfiguration = dockerOpenPaasExtension.dockerOpenPaasSetup().davConfiguration();
        SslContext sslContext = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
        int status = HttpClient.create()
            .baseUrl(davConfiguration.baseUrl().toString())
            .responseTimeout(Duration.ofSeconds(10))
            .secure(spec -> spec.sslContext(sslContext))
            .headers(headers -> headers
                .add(HttpHeaderNames.AUTHORIZATION, davConfiguration.authenticationToken(alice.email().asString()))
                .add(HttpHeaderNames.CONTENT_TYPE, "text/vcard"))
            .put()
            .uri("/addressbooks/%s/%s/%s.vcf".formatted(alice.id().value(), CONTACTS_ADDRESS_BOOK, uid))
            .send(Mono.just(Unpooled.wrappedBuffer(vCard.getBytes(StandardCharsets.UTF_8))))
            .responseSingle((response, body) -> body.then(Mono.just(response.status().code())))
            .block();
        assertThat(status).isEqualTo(201);
    }
}
