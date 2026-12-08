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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.linagora.tmail.mailet.UnwrapTnefTest.asBytes;
import static com.linagora.tmail.mailet.UnwrapTnefTest.attachments;
import static com.linagora.tmail.mailet.UnwrapTnefTest.mailOf;
import static com.linagora.tmail.mailet.UnwrapTnefTest.reparse;
import static com.linagora.tmail.mailet.UnwrapTnefTest.textPart;
import static com.linagora.tmail.mailet.UnwrapTnefTest.winmailDatPart;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.mail.MessagingException;

import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.mailbox.tika.TikaConfiguration;
import org.apache.james.mailbox.tika.TikaExtension;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.apache.poi.hmef.attribute.MAPIAttribute;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import com.google.common.collect.ImmutableMap;
import com.google.inject.Guice;
import com.linagora.tmail.mailet.UnwrapTnefTest.ExtractedPart;
import com.linagora.tmail.mailet.UnwrapTnefTest.TnefBuilder;
import com.linagora.tmail.mailet.UnwrapTnefTest.TnefFile;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class UnwrapTnefTikaTest {
    private static final Map<String, String> DEFAULT_PARAMETERS = ImmutableMap.of();

    private Logger logger;
    private Level originalLogLevel;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logger = (Logger) LoggerFactory.getLogger(UnwrapTnef.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        originalLogLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
        logger.setLevel(originalLogLevel);
    }

    @Nested
    class WithTika {
        @RegisterExtension
        static final TikaExtension TIKA = new TikaExtension();

        private TikaConfiguration tika() {
            return tikaAt(TIKA.getIp(), TIKA.getPort());
        }

        @Test
        void shouldExtractTheSameFilesAsPoi() throws Exception {
            assertThat(unwrap(tikaMailet(tika()), fixture()))
                .usingRecursiveComparison()
                .isEqualTo(unwrap(poiMailet(DEFAULT_PARAMETERS), fixture()));
        }

        @Test
        void shouldExtractTheSameFilesAsPoiWithoutRtfBody() throws Exception {
            Map<String, String> parameters = ImmutableMap.of("includeRtfBody", "false");

            assertThat(unwrap(tikaMailet(tika(), parameters), fixture()))
                .usingRecursiveComparison()
                .isEqualTo(unwrap(poiMailet(parameters), fixture()));
        }

        @Test
        void shouldExtractTheSameFilesAsPoiWhenKeepingTheOriginal() throws Exception {
            Map<String, String> parameters = ImmutableMap.of("keepOriginal", "true");

            assertThat(unwrap(tikaMailet(tika(), parameters), fixture()))
                .usingRecursiveComparison()
                .isEqualTo(unwrap(poiMailet(parameters), fixture()));
        }

        @Test
        void filenamesShouldBeSanitizedAsWithPoi() throws Exception {
            byte[] tnef = new TnefBuilder()
                .attachment(file("../../a.txt", "a"))
                .attachment(file("C:\\dir\\b.txt", "b"))
                .attachment(file("c\r\nBcc: x@y.com.txt", "c"))
                .build();

            assertThat(unwrap(tikaMailet(tika()), tnef))
                .usingRecursiveComparison()
                .isEqualTo(unwrap(poiMailet(DEFAULT_PARAMETERS), tnef));
        }

        @Test
        void filenameLeftEmptyShouldBeGenerated() throws Exception {
            byte[] tnef = new TnefBuilder().attachment(file("\u0001\u0002", "a")).build();

            assertThat(unwrap(tikaMailet(tika()), tnef))
                .extracting(ExtractedPart::filename)
                .containsExactly("attachment-1");
        }

        @Test
        void homonymousFilesShouldKeepTheirName() throws Exception {
            byte[] tnef = new TnefBuilder()
                .attachment(file("a.txt", "one"))
                .attachment(file("a.txt", "two"))
                .attachment(file("a.txt", "three"))
                .build();

            assertThat(unwrap(tikaMailet(tika()), tnef))
                .allSatisfy(part -> assertThat(part.filename()).isEqualTo("a.txt"))
                .extracting(part -> new String(part.content(), StandardCharsets.US_ASCII))
                .containsExactlyInAnyOrder("one", "two", "three");
        }

        @Test
        void fileNamedLikeTheRtfBodyShouldNotBeLostWhenRtfBodyIsDisabled() throws Exception {
            byte[] tnef = new TnefBuilder()
                .rtfBody(TnefBuilder.CompressedRtf.uncompressed("{\\rtf1 body}".getBytes(StandardCharsets.US_ASCII)))
                .attachment(file("message.rtf", "attached"))
                .build();

            assertThat(unwrap(tikaMailet(tika(), ImmutableMap.of("includeRtfBody", "false")), tnef))
                .extracting(ExtractedPart::filename, part -> new String(part.content(), StandardCharsets.US_ASCII))
                .containsExactly(tuple("message.rtf", "attached"));
        }

        @Test
        void originalShouldBeKeptWhenTikaOmitsSomeFiles() throws Exception {
            // Tika omits empty files
            byte[] tnef = new TnefBuilder()
                .attachment(file("empty.txt", ""))
                .attachment(file("good.txt", "good"))
                .build();

            assertThat(unwrap(tikaMailet(tika()), tnef))
                .extracting(ExtractedPart::filename)
                .containsExactly("winmail.dat", "good.txt");
            assertThat(warnings()).hasSize(1);
        }

        @Test
        void tnefWithoutFileShouldBeLeftUntouchedWithoutWarning() throws Exception {
            assertUntouched(tikaMailet(tika()), new TnefBuilder().build());
            assertThat(warnings()).isEmpty();
        }

        @Test
        void tnefWithAnEmbeddedMessageShouldBeLeftUntouched() throws Exception {
            // Tika refuses the whole TNEF part (HTTP 422)
            assertUntouched(tikaMailet(tika()), new TnefBuilder()
                .attachment(file("good.txt", "good"))
                .attachmentWithoutData("embedded.msg")
                .build());
            assertFailureLogged();
        }

        @Test
        void rtfBodyBiggerThanTheDefaultTikaLimitShouldBeLeftUntouched() throws Exception {
            assertUntouched(tikaMailet(tika()), new TnefBuilder()
                .bigUncompressedRtfBody()
                .attachment(file("good.txt", "good"))
                .build());
            assertFailureLogged();
        }

        @Test
        void corruptedTnefShouldBeLeftUntouched() throws Exception {
            assertUntouched(tikaMailet(tika()), "not a TNEF".getBytes(StandardCharsets.US_ASCII));
            assertFailureLogged();
        }

        @Test
        void unwrappedMailLargerThanMaxOutputSizeShouldBeLeftUntouched() throws Exception {
            assertUntouched(tikaMailet(tika(), ImmutableMap.of("maxOutputSize", "30K")), fixture());
        }

        @Test
        void exactlyMaxAttachmentsShouldBeUnwrapped() throws Exception {
            // The RTF body does not count
            assertThat(unwrap(tikaMailet(tika(), ImmutableMap.of("maxAttachments", "5")), fixture())).hasSize(6);
        }
    }

    @Nested
    class WithMockedTika {
        private WireMockServer server;

        @BeforeEach
        void start() {
            server = new WireMockServer(wireMockConfig().dynamicPort());
            server.start();
        }

        @AfterEach
        void stop() {
            server.stop();
        }

        private UnwrapTnef mailet(Map<String, String> parameters) throws Exception {
            return tikaMailet(tikaAt("127.0.0.1", server.port()), parameters);
        }

        private void respond(ResponseDefinitionBuilder response) {
            server.stubFor(any(anyUrl()).willReturn(response));
        }

        @Test
        void tnefShouldBeSentToTheUnpackEndpoint() throws Exception {
            respond(aResponse().withBody(zip(file("a.txt", "a"))));

            unwrap(mailet(DEFAULT_PARAMETERS), oneFile());

            server.verify(1, putRequestedFor(urlEqualTo("/unpack"))
                .withHeader("Accept", equalTo("application/zip"))
                .withHeader("Content-Type", equalTo("application/vnd.ms-tnef")));
            assertThat(server.getAllServeEvents().getFirst().getRequest().getBody()).isEqualTo(oneFile());
        }

        @ParameterizedTest
        @ValueSource(ints = {302, 404, 422, 500, 503})
        void unexpectedStatusShouldLeaveTheMailUntouched(int status) throws Exception {
            respond(aResponse().withStatus(status).withBody(zip(file("a.txt", "a"))));

            assertUntouched(mailet(DEFAULT_PARAMETERS), oneFile());
            assertFailureLogged();
        }

        @Test
        void responseOtherThanAZipShouldLeaveTheMailUntouched() throws Exception {
            respond(aResponse().withBody("<html>not a zip</html>"));

            assertUntouched(mailet(DEFAULT_PARAMETERS), oneFile());
            assertFailureLogged();
        }

        @Test
        void truncatedZipShouldLeaveTheMailUntouched() throws Exception {
            byte[] zip = zip(new TnefFile("a.txt", new byte[100_000]), file("b.txt", "b"));
            respond(aResponse().withBody(Arrays.copyOf(zip, 60)));

            assertUntouched(mailet(DEFAULT_PARAMETERS), oneFile());
            assertFailureLogged();
        }

        @Test
        void connectionFailureShouldLeaveTheMailUntouched() throws Exception {
            respond(aResponse().withFault(Fault.MALFORMED_RESPONSE_CHUNK));

            assertUntouched(mailet(DEFAULT_PARAMETERS), oneFile());
            assertFailureLogged();
        }

        @Test
        void slowTikaShouldLeaveTheMailUntouched() throws Exception {
            respond(aResponse().withFixedDelay(20_000).withBody(zip(file("a.txt", "a"))));
            UnwrapTnef mailet = mailet(ImmutableMap.of("tikaTimeout", "500ms"));

            long start = System.nanoTime();
            assertUntouched(mailet, oneFile());

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
            assertFailureLogged();
        }

        @Test
        void timeoutShouldCoverTheWholeResponse() throws Exception {
            // Each chunk comes well before the timeout
            respond(aResponse().withBody(zip(file("a.txt", "a"))).withChunkedDribbleDelay(100, 20_000));
            UnwrapTnef mailet = mailet(ImmutableMap.of("tikaTimeout", "1s"));

            long start = System.nanoTime();
            assertUntouched(mailet, oneFile());

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
            assertFailureLogged();
        }

        @Test
        void responseWithMoreFilesThanMaxAttachmentsShouldLeaveTheMailUntouched() throws Exception {
            // One entry more than the files is tolerated, for the RTF body
            respond(aResponse().withBody(zip(file("a.txt", "a"), file("b.txt", "b"), file("c.txt", "c"))));

            assertUntouched(mailet(ImmutableMap.of("maxAttachments", "1")), oneFile());
            assertLimitLogged();
        }

        @Test
        void extraFileOtherThanTheRtfBodyShouldCountInMaxAttachments() throws Exception {
            respond(aResponse().withBody(zip(file("a.txt", "a"), file("b.txt", "b"))));

            assertUntouched(mailet(ImmutableMap.of("maxAttachments", "1")), oneFile());
            assertLimitLogged();
        }

        @Test
        void highlyCompressedFileLargerThanMaxOutputSizeShouldLeaveTheMailUntouched() throws Exception {
            respond(aResponse().withBody(zip(new TnefFile("bomb.bin", new byte[50 * 1024 * 1024]))));

            assertUntouched(mailet(DEFAULT_PARAMETERS), oneFile());
            assertLimitLogged();
        }

        @Test
        void filesLargerThanMaxOutputSizeInTotalShouldLeaveTheMailUntouched() throws Exception {
            respond(aResponse().withBody(zip(
                new TnefFile("a.bin", new byte[60_000]),
                new TnefFile("b.bin", new byte[60_000]))));

            assertUntouched(mailet(ImmutableMap.of("maxOutputSize", "100K")), oneFile());
            assertLimitLogged();
        }

        @Test
        void pathsOfEntryNamesShouldBeRemoved() throws Exception {
            respond(aResponse().withBody(zip(file("../../etc/a.txt", "a"), file("/b.txt", "b"), file("..\\c.txt", "c"))));

            assertThat(unwrap(mailet(DEFAULT_PARAMETERS), oneFile()))
                .extracting(ExtractedPart::filename)
                .containsExactlyInAnyOrder("a.txt", "b.txt", "c.txt");
        }

        @Test
        void uuidPrefixNotAddedByTikaShouldBeKept() throws Exception {
            String filename = "2c591f57-6828-4994-91f1-9947cc35351c-a.txt";
            respond(aResponse().withBody(zip(file(filename, "a"))));

            assertThat(unwrap(mailet(DEFAULT_PARAMETERS), oneFile()))
                .extracting(ExtractedPart::filename)
                .containsExactly(filename);
        }

        @Test
        void tnefLargerThanMaxTnefSizeShouldNotBeSent() throws Exception {
            assertUntouched(mailet(ImmutableMap.of("maxTnefSize", "1K")), fixture());
            assertThat(server.getAllServeEvents()).isEmpty();
        }

        @Test
        void tnefWithMoreFilesThanMaxAttachmentsShouldNotBeSent() throws Exception {
            assertUntouched(mailet(ImmutableMap.of("maxAttachments", "4")), fixture());
            assertThat(server.getAllServeEvents()).isEmpty();
        }

        @Test
        void mailWithoutTnefShouldNotBeSent() throws Exception {
            Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder().setMultipartWithBodyParts(textPart("Hello")));

            mailet(DEFAULT_PARAMETERS).service(mail);

            assertThat(server.getAllServeEvents()).isEmpty();
        }

        @Test
        void poiModeShouldNotCallTika() throws Exception {
            UnwrapTnef mailet = new UnwrapTnef();
            mailet.setTikaConfiguration(tikaAt("127.0.0.1", server.port()));
            mailet.init(config(ImmutableMap.of("useTika", "false")));

            assertThat(unwrap(mailet, fixture())).hasSize(6);
            assertThat(server.getAllServeEvents()).isEmpty();
        }
    }

    @Test
    void tikaDownShouldLeaveTheMailUntouched() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        assertUntouched(tikaMailet(tikaAt("127.0.0.1", closedPort)), fixture());
        assertFailureLogged();
    }

    @Nested
    class Configuration {
        private final TikaConfiguration enabled = tikaAt("127.0.0.1", 9998);

        private UnwrapTnef guiceMailet(TikaConfiguration tikaConfiguration) {
            return Guice.createInjector(binder -> binder.bind(TikaConfiguration.class).toInstance(tikaConfiguration))
                .getInstance(UnwrapTnef.class);
        }

        private UnwrapTnef guiceMailetWithoutTika() {
            return Guice.createInjector().getInstance(UnwrapTnef.class);
        }

        @Test
        void mailetShouldWorkWithoutTikaBindingByDefault() throws Exception {
            UnwrapTnef mailet = guiceMailetWithoutTika();
            mailet.init(config(DEFAULT_PARAMETERS));

            assertThat(unwrap(mailet, fixture())).hasSize(6);
        }

        @Test
        void initShouldAcceptTikaWhenBound() throws Exception {
            guiceMailet(enabled).init(config(ImmutableMap.of("useTika", "true")));
        }

        @Test
        void initShouldFailWithoutTikaBinding() {
            assertThatThrownBy(() -> guiceMailetWithoutTika().init(config(ImmutableMap.of("useTika", "true"))))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("useTika")
                .hasMessageContaining("tika.properties");
        }

        @Test
        void initShouldFailWhenTikaIsDisabled() {
            assertThatThrownBy(() -> guiceMailet(TikaConfiguration.builder().disabled().build())
                    .init(config(ImmutableMap.of("useTika", "true"))))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("useTika")
                .hasMessageContaining("tika.properties");
        }

        @ParameterizedTest
        @ValueSource(strings = {"invalid", "0", "-1s"})
        void initShouldRejectInvalidTikaTimeout(String timeout) {
            assertThatThrownBy(() -> guiceMailet(enabled).init(config(ImmutableMap.of("useTika", "true", "tikaTimeout", timeout))))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("tikaTimeout");
        }

        @Test
        void initShouldNotAdjustPoiLimits() throws Exception {
            int limit = MAPIAttribute.getMaxRecordLength();

            guiceMailet(enabled).init(config(ImmutableMap.of("useTika", "true", "maxTnefSize", "100M")));

            assertThat(MAPIAttribute.getMaxRecordLength()).isEqualTo(limit);
        }
    }

    private static TikaConfiguration tikaAt(String host, int port) {
        return TikaConfiguration.builder()
            .enabled()
            .host(host)
            .port(port)
            .build();
    }

    private static UnwrapTnef tikaMailet(TikaConfiguration tikaConfiguration) throws MessagingException {
        return tikaMailet(tikaConfiguration, DEFAULT_PARAMETERS);
    }

    private static UnwrapTnef tikaMailet(TikaConfiguration tikaConfiguration, Map<String, String> parameters) throws MessagingException {
        UnwrapTnef mailet = new UnwrapTnef();
        mailet.setTikaConfiguration(tikaConfiguration);
        mailet.init(config(ImmutableMap.<String, String>builder().put("useTika", "true").putAll(parameters).build()));
        return mailet;
    }

    private static UnwrapTnef poiMailet(Map<String, String> parameters) throws MessagingException {
        UnwrapTnef mailet = new UnwrapTnef();
        mailet.init(config(parameters));
        return mailet;
    }

    private static FakeMailetConfig config(Map<String, String> parameters) {
        FakeMailetConfig.Builder builder = FakeMailetConfig.builder();
        parameters.forEach(builder::setProperty);
        return builder.build();
    }

    private static Mail tnefMail(byte[] tnef) throws Exception {
        return mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                winmailDatPart().data(tnef)));
    }

    private static List<ExtractedPart> unwrap(UnwrapTnef mailet, byte[] tnef) throws Exception {
        Mail mail = tnefMail(tnef);
        mailet.service(mail);
        return attachments(reparse(mail.getMessage()));
    }

    private static void assertUntouched(UnwrapTnef mailet, byte[] tnef) throws Exception {
        Mail mail = tnefMail(tnef);
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    private List<ILoggingEvent> warnings() {
        return logs.list.stream()
            .filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
            .toList();
    }

    private void assertFailureLogged() {
        assertThat(warnings())
            .extracting(ILoggingEvent::getFormattedMessage)
            .containsExactly("Failed to unwrap TNEF attachment(s) of mail mail, leaving it untouched");
    }

    private void assertLimitLogged() {
        assertThat(warnings()).isEmpty();
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anySatisfy(message -> assertThat(message).startsWith("Tika response for a TNEF part of mail mail exceeds"));
    }

    private static TnefFile file(String filename, String content) {
        return new TnefFile(filename, content.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oneFile() {
        return new TnefBuilder().attachment(file("a.txt", "a")).build();
    }

    private static byte[] fixture() throws Exception {
        try (InputStream inputStream = UnwrapTnefTikaTest.class.getClassLoader().getResourceAsStream("tnef/quick-winmail.dat")) {
            return inputStream.readAllBytes();
        }
    }

    private static byte[] zip(TnefFile... files) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (TnefFile file : files) {
                zip.putNextEntry(new ZipEntry(file.filename()));
                zip.write(file.content());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
