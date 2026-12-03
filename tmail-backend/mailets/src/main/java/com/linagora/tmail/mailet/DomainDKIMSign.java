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

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.inject.Inject;
import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.jdkim.mailets.DKIMSign;
import org.apache.james.server.core.MailImpl;
import org.apache.james.util.DurationParser;
import org.apache.james.util.SizeFormat;
import org.apache.mailet.Mail;
import org.apache.mailet.MailetConfig;
import org.apache.mailet.MailetContext;
import org.apache.mailet.base.GenericMailet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Preconditions;
import com.linagora.tmail.dkim.DomainDkimConfiguration;
import com.linagora.tmail.dkim.DomainDkimRepository;
import com.linagora.tmail.mailet.dns.DkimDnsValidator;
import com.linagora.tmail.mailet.dns.DnsValidationFailure;

/**
 * DKIM-signs emails with the key of the domain of their {@code From:} header, if and only if that domain has a DKIM
 * configuration (see {@link DomainDkimRepository}, managed through the {@code /domains/{domain}/dkim} WebAdmin routes).
 *
 * Emails whose {@code From:} domain has no DKIM configuration, as well as emails without (valid) {@code From:} header,
 * are left untouched.
 *
 * Signing itself is delegated to James' {@link DKIMSign} mailet. Both the DKIM configuration read and the signer built
 * from it are cached per domain, including the absence of DKIM configuration: changes of the DKIM configuration of a
 * domain are taken into account without restart, after at most the cache retention.
 *
 * Parameters:
 * <ul>
 *     <li>{@code signatureTemplate}: optional, the DKIM signature template. {@code %DOMAIN} and {@code %SELECTOR}
 *     placeholders, both mandatory, are replaced with the domain and its selector. It is validated upon start.
 *     Defaults to {@value DEFAULT_SIGNATURE_TEMPLATE}</li>
 *     <li>{@code forceCRLF}: optional, defaults to true. See {@link DKIMSign}.</li>
 *     <li>{@code cacheEnabled}: optional, defaults to true. When false, the DKIM configuration is read and a signer is
 *     built (which parses the private key, and costs more than signing) for each email.</li>
 *     <li>{@code cacheMaxSize}: optional, defaults to {@code 20MiB}. Maximum (estimated) memory footprint of the
 *     cache, with {@link SizeFormat} units, eg {@code 512KiB}, {@code 20MiB}, defaulting to bytes. A domain with a
 *     2048 bits DKIM key weights around 5 KiB, a domain without DKIM configuration around 150 bytes.</li>
 *     <li>{@code cacheRetention}: optional, defaults to 5 minutes. How long the DKIM configuration of a domain, and its
 *     signer, are cached: the maximum delay before a DKIM configuration change is taken into account.
 *     Duration, unit defaults to seconds, eg {@code 5m}, {@code 30s}.</li>
 *     <li>{@code validateDNSValidityPriorSigning}: optional, defaults to false. When true, emails are only signed if
 *     the DKIM DNS record of the domain ({@code <selector>._domainkey.<domain>}) publishes the stored public key. This
 *     avoids signing with a key not (yet) published, which would make DKIM verification fail.</li>
 * </ul>
 *
 * <pre><code>
 * &lt;mailet match=&quot;All&quot; class=&quot;com.linagora.tmail.mailet.DomainDKIMSign&quot;/&gt;
 * </code></pre>
 */
public class DomainDKIMSign extends GenericMailet {
    private static final Logger LOGGER = LoggerFactory.getLogger(DomainDKIMSign.class);

    public static final String DOMAIN_PLACEHOLDER = "%DOMAIN";
    public static final String SELECTOR_PLACEHOLDER = "%SELECTOR";
    public static final String DEFAULT_SIGNATURE_TEMPLATE = "v=1; a=rsa-sha256; c=relaxed/relaxed; d=%DOMAIN; s=%SELECTOR; " +
        "h=from:to:cc:subject:date:message-id:reply-to:in-reply-to:references:mime-version:content-type; bh=; b=;";

    public static final long DEFAULT_CACHE_MAX_SIZE_IN_BYTES = SizeFormat.Unit.MiB.toByteCount(20);
    // Rough estimates of the memory footprint of cache entries
    private static final int ENTRY_OVERHEAD_IN_BYTES = 128;
    private static final int SIGNER_OVERHEAD_IN_BYTES = 1024;
    public static final Duration DEFAULT_CACHE_RETENTION = Duration.ofMinutes(5);

    private static final Domain VALIDATION_DOMAIN = Domain.of("domain.tld");
    private static final String VALIDATION_SELECTOR = "selector";
    private static final int VALIDATION_KEY_SIZE = 1024;

    private record DomainSigner(DomainDkimConfiguration configuration, DKIMSign signer) {
    }

    private static class SignerCreationException extends RuntimeException {
        SignerCreationException(MessagingException cause) {
            super(cause);
        }
    }

    private final DomainDkimRepository repository;
    private final DNSService dnsService;
    private final Ticker ticker;
    private Optional<Cache<Domain, Optional<DomainSigner>>> signers;
    private String signatureTemplate;
    private boolean forceCRLF;
    private boolean validateDNSValidityPriorSigning;

    @Inject
    public DomainDKIMSign(DomainDkimRepository repository, DNSService dnsService) {
        this(repository, dnsService, Ticker.systemTicker());
    }

    @VisibleForTesting
    DomainDKIMSign(DomainDkimRepository repository, DNSService dnsService, Ticker ticker) {
        this.repository = repository;
        this.dnsService = dnsService;
        this.ticker = ticker;
    }

    @Override
    public void init() throws MessagingException {
        signatureTemplate = getInitParameter("signatureTemplate", DEFAULT_SIGNATURE_TEMPLATE);
        forceCRLF = getInitParameter("forceCRLF", true);
        validateDNSValidityPriorSigning = getInitParameter("validateDNSValidityPriorSigning", false);
        signers = createSignerCache();

        Preconditions.checkArgument(signatureTemplate.contains(DOMAIN_PLACEHOLDER),
            "'signatureTemplate' must contain the %s placeholder", DOMAIN_PLACEHOLDER);
        Preconditions.checkArgument(signatureTemplate.contains(SELECTOR_PLACEHOLDER),
            "'signatureTemplate' must contain the %s placeholder", SELECTOR_PLACEHOLDER);
        validateSignatureTemplate();
    }

    private Optional<Cache<Domain, Optional<DomainSigner>>> createSignerCache() {
        if (!getInitParameter("cacheEnabled", true)) {
            return Optional.empty();
        }
        long maxSize = getInitParameterAsOptional("cacheMaxSize")
            .map(SizeFormat::parseAsByteCount)
            .orElse(DEFAULT_CACHE_MAX_SIZE_IN_BYTES);
        Preconditions.checkArgument(maxSize > 0, "'cacheMaxSize' must be strictly positive, got %s", maxSize);
        Duration retention = getInitParameterAsOptional("cacheRetention")
            .map(value -> DurationParser.parse(value, ChronoUnit.SECONDS))
            .orElse(DEFAULT_CACHE_RETENTION);
        Preconditions.checkArgument(retention.isPositive(), "'cacheRetention' must be strictly positive, got %s", retention);

        return Optional.of(Caffeine.newBuilder()
            .maximumWeight(maxSize)
            .<Domain, Optional<DomainSigner>>weigher(this::weight)
            .expireAfterWrite(retention)
            .ticker(ticker)
            .build());
    }

    /**
     * Estimates the memory footprint of a cache entry: the DKIM configuration strings (Java compact strings: one byte
     * per ASCII character), the private key being held twice (as PEM, and parsed by the signer), and fixed overheads.
     */
    private int weight(Domain domain, Optional<DomainSigner> signer) {
        int entryWeight = ENTRY_OVERHEAD_IN_BYTES + domain.asString().length();
        return signer.map(DomainSigner::configuration)
            .map(configuration -> entryWeight + SIGNER_OVERHEAD_IN_BYTES
                + signatureTemplate.length()
                + configuration.selector().length()
                + 2 * configuration.privateKey().length()
                + configuration.publicKey().length())
            .orElse(entryWeight);
    }

    @VisibleForTesting
    int weightOf(Domain domain, DomainDkimConfiguration configuration) {
        return weight(domain, Optional.of(new DomainSigner(configuration, null)));
    }

    @VisibleForTesting
    long cachedDomainCount() {
        return signers.map(cache -> {
            cache.cleanUp();
            return cache.estimatedSize();
        }).orElse(0L);
    }

    /**
     * Signs a sample email with a throw-away key so that an invalid template fails upon start, and not upon each email.
     */
    private void validateSignatureTemplate() throws MessagingException {
        DomainDkimConfiguration validationConfiguration = validationConfiguration();
        MailImpl sample = MailImpl.builder()
            .name("dkim-signature-template-validation")
            .sender("sender@" + VALIDATION_DOMAIN.asString())
            .addRecipient("recipient@" + VALIDATION_DOMAIN.asString())
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addFrom("sender@" + VALIDATION_DOMAIN.asString())
                .addToRecipient("recipient@" + VALIDATION_DOMAIN.asString())
                .setSubject("DKIM signature template validation")
                .setText("Validation"))
            .build();
        try {
            createSigner(VALIDATION_DOMAIN, validationConfiguration).service(sample);
        } catch (MessagingException | RuntimeException e) {
            throw new IllegalArgumentException("Invalid 'signatureTemplate': " + signatureTemplate, e);
        } finally {
            sample.dispose();
        }
    }

    private static DomainDkimConfiguration validationConfiguration() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(VALIDATION_KEY_SIZE);
            byte[] privateKey = generator.generateKeyPair().getPrivate().getEncoded();
            String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(privateKey) + "\n-----END PRIVATE KEY-----\n";
            // The public key is not used for signing
            return new DomainDkimConfiguration(VALIDATION_SELECTOR, pem, "unused");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("RSA is not supported by this JVM", e);
        }
    }

    @Override
    public void service(Mail mail) throws MessagingException {
        Optional<Domain> maybeDomain = fromHeaderDomain(mail.getMessage());
        if (maybeDomain.isEmpty()) {
            return;
        }
        Domain domain = maybeDomain.get();

        Optional<DomainSigner> signer = signer(domain);
        if (signer.isEmpty()) {
            return;
        }
        if (validateDNSValidityPriorSigning && !isPublishedInDns(domain, signer.get().configuration())) {
            return;
        }

        signer.get().signer().service(mail);
    }

    @VisibleForTesting
    static Optional<Domain> fromHeaderDomain(MimeMessage message) throws MessagingException {
        Address[] from;
        try {
            from = message.getFrom();
        } catch (AddressException e) {
            return Optional.empty();
        }
        if (from == null || from.length == 0 || !(from[0] instanceof InternetAddress internetAddress)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new MailAddress(internetAddress.getAddress()).getDomain());
        } catch (AddressException e) {
            return Optional.empty();
        }
    }

    private boolean isPublishedInDns(Domain domain, DomainDkimConfiguration configuration) {
        Optional<DnsValidationFailure.DkimValidationFailure> failure = new DkimDnsValidator(dnsService, List.of(configuration.publicKey()))
            .validate(domain, configuration.selector());
        failure.ifPresent(dkimFailure -> LOGGER.warn("Not DKIM signing email of domain {}: {}", domain.asString(), dkimFailure.message()));
        return failure.isEmpty();
    }

    private Optional<DomainSigner> signer(Domain domain) throws MessagingException {
        if (signers.isEmpty()) {
            return loadSigner(domain);
        }
        try {
            // Failed loads are not cached
            return signers.get().get(domain, this::loadSignerUnchecked);
        } catch (SignerCreationException e) {
            throw (MessagingException) e.getCause();
        }
    }

    private Optional<DomainSigner> loadSignerUnchecked(Domain domain) {
        try {
            return loadSigner(domain);
        } catch (MessagingException e) {
            throw new SignerCreationException(e);
        }
    }

    private Optional<DomainSigner> loadSigner(Domain domain) throws MessagingException {
        Optional<DomainDkimConfiguration> configuration = repository.get(domain).blockOptional();
        if (configuration.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new DomainSigner(configuration.get(), createSigner(domain, configuration.get())));
    }

    private DKIMSign createSigner(Domain domain, DomainDkimConfiguration configuration) throws MessagingException {
        LOGGER.debug("Building DKIM signer for domain {} with selector {}", domain.asString(), configuration.selector());
        Map<String, String> parameters = Map.of(
            "signatureTemplate", signatureTemplate
                .replace(DOMAIN_PLACEHOLDER, domain.asString())
                .replace(SELECTOR_PLACEHOLDER, configuration.selector()),
            "privateKey", configuration.privateKey(),
            "forceCRLF", Boolean.toString(forceCRLF));

        // The private key is inlined: DKIMSign never needs to read it from the FileSystem
        DKIMSign dkimSign = new DKIMSign(null);
        dkimSign.init(new DelegateMailetConfig(getMailetConfig(), parameters));
        return dkimSign;
    }

    private record DelegateMailetConfig(MailetConfig delegate, Map<String, String> parameters) implements MailetConfig {
        @Override
        public String getInitParameter(String name) {
            return parameters.get(name);
        }

        @Override
        public Iterator<String> getInitParameterNames() {
            return parameters.keySet().iterator();
        }

        @Override
        public MailetContext getMailetContext() {
            return delegate.getMailetContext();
        }

        @Override
        public String getMailetName() {
            return delegate.getMailetName();
        }

        @Override
        public String toString() {
            // Never expose the private key
            return "DelegateMailetConfig{mailetName=" + delegate.getMailetName() + "}";
        }
    }

    @Override
    public String getMailetInfo() {
        return "DomainDKIMSign Mailet";
    }
}
