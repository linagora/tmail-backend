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

package com.linagora.tmail.mailet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import org.apache.james.core.Domain;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.dnsservice.api.InMemoryDNSService;
import org.apache.james.jdkim.api.SignatureRecord;
import org.apache.james.jdkim.mailets.DKIMVerifier;
import org.apache.james.jdkim.mailets.MockPublicKeyRecordRetriever;
import org.apache.james.util.MimeMessageUtil;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailContext;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.MemoryDomainDkimRepository;

import reactor.core.publisher.Mono;

class DomainDKIMSignTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");

    private static KeyPair keyPair;
    private static KeyPair otherKeyPair;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        otherKeyPair = generator.generateKeyPair();
    }

    private static String pem(KeyPair keyPair) {
        return "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(keyPair.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";
    }

    private static String publicKey(KeyPair keyPair) {
        return Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    private static String dnsRecord(KeyPair keyPair) {
        return "v=DKIM1; k=rsa; p=" + publicKey(keyPair) + ";";
    }

    private static DomainDkimConfiguration configuration(String selector, KeyPair keyPair) {
        return new DomainDkimConfiguration(selector, pem(keyPair), publicKey(keyPair));
    }

    private MemoryDomainDkimRepository repository;
    private InMemoryDNSService dnsService;
    private AtomicLong nanoTime;
    private DomainDKIMSign testee;

    @BeforeEach
    void setUp() throws Exception {
        repository = new MemoryDomainDkimRepository();
        dnsService = new InMemoryDNSService();
        nanoTime = new AtomicLong(0);
        testee = new DomainDKIMSign(repository, dnsService, nanoTime::get);
        testee.init(FakeMailetConfig.builder()
            .mailetName("DomainDKIMSign")
            .mailetContext(FakeMailContext.defaultContext())
            .build());
    }

    private DomainDKIMSign validatingDnsTestee() throws MessagingException {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);
        mailet.init(FakeMailetConfig.builder()
            .mailetName("DomainDKIMSign")
            .mailetContext(FakeMailContext.defaultContext())
            .setProperty("validateDNSValidityPriorSigning", "true")
            .build());
        return mailet;
    }

    private void publishDkimRecord(String selector, KeyPair keyPair) {
        dnsService.registerRecord(selector + "._domainkey.domain.tld", List.of(), List.of(), List.of(dnsRecord(keyPair)));
    }

    private Mail mail(String sender) throws MessagingException {
        return mail(sender, sender);
    }

    private Mail mail(String envelopeSender, String fromHeader) throws MessagingException {
        return FakeMail.builder()
            .name("mail")
            .sender(envelopeSender)
            .recipient("bob@external.org")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addFrom(fromHeader)
                .addToRecipient("bob@external.org")
                .setSubject("Hello")
                .setText("Body\r\nline 2\r\n"))
            .build();
    }

    private List<SignatureRecord> verify(Mail mail, String dnsRecord, String selector, String domain) throws Exception {
        ByteArrayOutputStream rawMessage = new ByteArrayOutputStream();
        mail.getMessage().writeTo(rawMessage);
        MimeMessage parsed = MimeMessageUtil.mimeMessageFromStream(new ByteArrayInputStream(rawMessage.toByteArray()));

        return new DKIMVerifier(new MockPublicKeyRecordRetriever(dnsRecord, selector, domain))
            .verifyUsingCRLF(parsed);
    }

    @Test
    void shouldNotSignWhenDomainHasNoDkimConfiguration() throws Exception {
        Mail mail = mail("alice@domain.tld");

        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void shouldNotSignWhenNoFromHeader() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = FakeMail.builder()
            .name("mail")
            .sender("alice@domain.tld")
            .recipient("bob@external.org")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addToRecipient("bob@external.org")
                .setSubject("Bounce")
                .setText("Body"))
            .build();

        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void shouldSignWithTheDomainKeyAndSelector() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");

        testee.service(mail);

        List<SignatureRecord> signatures = verify(mail, dnsRecord(keyPair), "s1", "domain.tld");
        assertThat(signatures).hasSize(1);
        assertThat(signatures.get(0).getDToken()).isEqualTo("domain.tld");
        assertThat(signatures.get(0).getSelector()).isEqualTo("s1");
    }

    @Test
    void shouldNotSignMailsOfOtherDomains() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@other.tld");

        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void shouldTakeKeyRotationIntoAccountAfterCacheRetention() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        testee.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s2", otherKeyPair)).block();
        elapse(DomainDKIMSign.DEFAULT_CACHE_RETENTION.plusSeconds(1));
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        List<SignatureRecord> signatures = verify(mail, dnsRecord(otherKeyPair), "s2", "domain.tld");
        assertThat(signatures).hasSize(1);
        assertThat(signatures.get(0).getSelector()).isEqualTo("s2");
    }

    @Test
    void shouldStopSigningOnceConfigurationIsDeletedAfterCacheRetention() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        testee.service(mail("alice@domain.tld"));

        repository.delete(DOMAIN).block();
        elapse(DomainDKIMSign.DEFAULT_CACHE_RETENTION.plusSeconds(1));
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void shouldFailWhenStoredKeyIsInvalid() throws Exception {
        repository.store(DOMAIN, new DomainDkimConfiguration("s1", "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----", "AAAA")).block();

        assertThatThrownBy(() -> testee.service(mail("alice@domain.tld")))
            .isInstanceOf(Exception.class);
    }

    @Test
    void initShouldRejectTemplatesWithoutDomainPlaceholder() {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .mailetName("DomainDKIMSign")
                .setProperty("signatureTemplate", "v=1; a=rsa-sha256; d=domain.tld; s=%SELECTOR; h=from; bh=; b=;")
                .build()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void initShouldRejectTemplatesWithoutSelectorPlaceholder() {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .mailetName("DomainDKIMSign")
                .setProperty("signatureTemplate", "v=1; a=rsa-sha256; d=%DOMAIN; s=s1; h=from; bh=; b=;")
                .build()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldChooseTheKeyOfTheFromHeaderDomain() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("bounces@other.tld", "alice@domain.tld");

        testee.service(mail);

        List<SignatureRecord> signatures = verify(mail, dnsRecord(keyPair), "s1", "domain.tld");
        assertThat(signatures).hasSize(1);
        assertThat(signatures.get(0).getDToken()).isEqualTo("domain.tld");
    }

    @Test
    void shouldNotSignWhenOnlyTheEnvelopeSenderDomainHasDkim() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld", "alice@other.tld");

        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void shouldSignNullSenderMailsWithAFromHeader() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = FakeMail.builder()
            .name("mail")
            .recipient("bob@external.org")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addFrom("mailer-daemon@domain.tld")
                .addToRecipient("bob@external.org")
                .setSubject("Bounce")
                .setText("Body"))
            .build();

        testee.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    @Test
    void shouldNotSignWhenFromHeaderIsInvalid() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = FakeMail.builder()
            .name("mail")
            .sender("alice@domain.tld")
            .recipient("bob@external.org")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addHeader("From", "not an address <<@>>")
                .addToRecipient("bob@external.org")
                .setSubject("Hello")
                .setText("Body"))
            .build();

        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void dnsValidationShouldNotSignWhenNoDnsRecord() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");

        validatingDnsTestee().service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void dnsValidationShouldNotSignWhenDnsRecordPublishesAnotherKey() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        publishDkimRecord("s1", otherKeyPair);
        Mail mail = mail("alice@domain.tld");

        validatingDnsTestee().service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void dnsValidationShouldNotSignWhenKeyIsPublishedUnderAnotherSelector() throws Exception {
        repository.store(DOMAIN, configuration("s2", keyPair)).block();
        publishDkimRecord("s1", keyPair);
        Mail mail = mail("alice@domain.tld");

        validatingDnsTestee().service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
    }

    @Test
    void dnsValidationShouldSignWhenDnsRecordPublishesTheKey() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        publishDkimRecord("s1", keyPair);
        Mail mail = mail("alice@domain.tld");

        validatingDnsTestee().service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    @Test
    void initShouldRejectInvalidTemplates() {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .mailetName("DomainDKIMSign")
                .mailetContext(FakeMailContext.defaultContext())
                .setProperty("signatureTemplate", "v=1; a=rsa-sha256; d=%MAIL_FROM; s=%SELECTOR; h=from; bh=; b=; %DOMAIN")
                .build()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void initShouldRejectTemplatesWithUnknownAlgorithm() {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .mailetName("DomainDKIMSign")
                .mailetContext(FakeMailContext.defaultContext())
                .setProperty("signatureTemplate", "v=1; a=foo-bar; d=%DOMAIN; s=%SELECTOR; h=from; bh=; b=;")
                .build()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void initShouldAcceptCustomValidTemplates() throws Exception {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService);
        mailet.init(FakeMailetConfig.builder()
            .mailetName("DomainDKIMSign")
            .mailetContext(FakeMailContext.defaultContext())
            .setProperty("signatureTemplate", "v=1; a=rsa-sha256; d=%DOMAIN; s=%SELECTOR; h=from:to; bh=; b=;")
            .build());
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");

        mailet.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    private void elapse(Duration duration) {
        nanoTime.addAndGet(duration.toNanos());
    }

    private DomainDKIMSign testee(Map<String, String> properties) throws MessagingException {
        DomainDKIMSign mailet = new DomainDKIMSign(repository, dnsService, nanoTime::get);
        FakeMailetConfig.Builder config = FakeMailetConfig.builder()
            .mailetName("DomainDKIMSign")
            .mailetContext(FakeMailContext.defaultContext());
        properties.forEach(config::setProperty);
        mailet.init(config.build());
        return mailet;
    }

    @Test
    void keyRotationShouldNotBeVisibleBeforeCacheRetention() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        testee.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s2", otherKeyPair)).block();
        elapse(DomainDKIMSign.DEFAULT_CACHE_RETENTION.minusSeconds(1));
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    @Test
    void absenceOfDkimConfigurationShouldBeCached() throws Exception {
        testee.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        assertThat(mail.getMessage().getHeader("DKIM-Signature")).isNull();
        assertThat(testee.cachedDomainCount()).isEqualTo(1);
    }

    @Test
    void absenceOfDkimConfigurationShouldExpireAfterCacheRetention() throws Exception {
        testee.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        elapse(DomainDKIMSign.DEFAULT_CACHE_RETENTION.plusSeconds(1));
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    @Test
    void cacheShouldNotReadTheRepositoryForEachEmail() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        MemoryDomainDkimRepository countingRepository = new MemoryDomainDkimRepository() {
            @Override
            public Mono<DomainDkimConfiguration> get(Domain domain) {
                reads.incrementAndGet();
                return super.get(domain);
            }
        };
        countingRepository.store(DOMAIN, configuration("s1", keyPair)).block();
        DomainDKIMSign mailet = new DomainDKIMSign(countingRepository, dnsService, nanoTime::get);
        mailet.init(FakeMailetConfig.builder()
            .mailetName("DomainDKIMSign")
            .mailetContext(FakeMailContext.defaultContext())
            .build());

        mailet.service(mail("alice@domain.tld"));
        mailet.service(mail("bob@domain.tld"));
        mailet.service(mail("alice@other.tld"));
        mailet.service(mail("bob@other.tld"));

        assertThat(reads.get()).isEqualTo(2);
    }

    @Test
    void cacheRetentionShouldBeConfigurable() throws Exception {
        DomainDKIMSign mailet = testee(Map.of("cacheRetention", "30s"));
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        mailet.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s2", otherKeyPair)).block();
        elapse(Duration.ofSeconds(31));
        Mail mail = mail("alice@domain.tld");
        mailet.service(mail);

        assertThat(verify(mail, dnsRecord(otherKeyPair), "s2", "domain.tld")).hasSize(1);
    }

    @Test
    void initShouldRejectNonPositiveCacheRetention() {
        assertThatThrownBy(() -> testee(Map.of("cacheRetention", "0s")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failuresShouldNotBeCached() throws Exception {
        repository.store(DOMAIN, new DomainDkimConfiguration("s1", "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----", "AAAA")).block();
        assertThatThrownBy(() -> testee.service(mail("alice@domain.tld")));

        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");
        testee.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
    }

    @Test
    void signersShouldBeCachedByDefault() throws Exception {
        repository.store(DOMAIN, configuration("s1", keyPair)).block();

        testee.service(mail("alice@domain.tld"));
        testee.service(mail("bob@domain.tld"));

        assertThat(testee.cachedDomainCount()).isEqualTo(1);
    }

    @Test
    void cacheShouldBeBoundedByItsMaxSize() throws Exception {
        // Room for a single domain with DKIM
        int weight = testee.weightOf(DOMAIN, configuration("s1", keyPair));
        DomainDKIMSign mailet = testee(Map.of("cacheMaxSize", Integer.toString(weight + weight / 2)));
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        repository.store(Domain.of("other.tld"), configuration("s1", otherKeyPair)).block();

        mailet.service(mail("alice@domain.tld"));
        mailet.service(mail("alice@other.tld"));

        assertThat(mailet.cachedDomainCount()).isEqualTo(1);
    }

    @Test
    void shouldSignWhenCacheIsDisabled() throws Exception {
        DomainDKIMSign mailet = testee(Map.of("cacheEnabled", "false"));
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");

        mailet.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
        assertThat(mailet.cachedDomainCount()).isZero();
    }

    @Test
    void disabledCacheShouldTakeKeyRotationIntoAccountImmediately() throws Exception {
        DomainDKIMSign mailet = testee(Map.of("cacheEnabled", "false"));
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        mailet.service(mail("alice@domain.tld"));

        repository.store(DOMAIN, configuration("s2", otherKeyPair)).block();
        Mail mail = mail("alice@domain.tld");
        mailet.service(mail);

        assertThat(verify(mail, dnsRecord(otherKeyPair), "s2", "domain.tld")).hasSize(1);
    }

    @Test
    void initShouldRejectNonPositiveCacheMaxSize() {
        assertThatThrownBy(() -> testee(Map.of("cacheMaxSize", "0")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void initShouldRejectInvalidCacheMaxSize() {
        assertThatThrownBy(() -> testee(Map.of("cacheMaxSize", "many")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void initShouldRejectUnknownCacheMaxSizeUnit() {
        assertThatThrownBy(() -> testee(Map.of("cacheMaxSize", "1Parsec")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cacheMaxSizeShouldAcceptUnits() throws Exception {
        DomainDKIMSign mailet = testee(Map.of("cacheMaxSize", "1MiB"));
        repository.store(DOMAIN, configuration("s1", keyPair)).block();
        Mail mail = mail("alice@domain.tld");

        mailet.service(mail);

        assertThat(verify(mail, dnsRecord(keyPair), "s1", "domain.tld")).hasSize(1);
        assertThat(mailet.cachedDomainCount()).isEqualTo(1);
    }

    @Test
    void cacheShouldHoldManyDomainsWithoutDkim() throws Exception {
        DomainDKIMSign mailet = testee(Map.of("cacheMaxSize", "1MiB"));

        for (int i = 0; i < 1000; i++) {
            mailet.service(mail("alice@domain" + i + ".tld"));
        }

        assertThat(mailet.cachedDomainCount()).isEqualTo(1000);
    }

    @Test
    void weightOfA2048BitsKeyDomainShouldBeAroundFiveKiB() {
        assertThat(testee.weightOf(DOMAIN, configuration("s1", keyPair)))
            .isBetween(4_000, 6_000);
    }
}
