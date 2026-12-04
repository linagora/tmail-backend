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

import static com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.calendar;
import static com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.embeddedAttachments;
import static com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.invitation;
import static com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.mail;
import static com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.reparse;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import jakarta.mail.internet.MimeMessage;

import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.ExecConfig;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.mailet.EmbedCalendarAttachmentsTest.Attachment;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;
import com.linagora.tmail.mailet.utils.HttpCalendarAttachmentDownloader;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpMethod;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * The tdrivePublicLink engine against a real cozy-stack, the backend of Twake Drive, without its drive application:
 * the engine only calls the API of the stack.
 *
 * <p>The stack serves its instances over HTTP on a random port, each instance being identified by its host and port
 * (<code>alice.cozy.localhost:{port}</code>). The mailet, which only accepts HTTPS, sees the URLs of a production
 * deployment (<code>https://alice-drive.cozy.localhost/...</code>): the downloader below sends its requests over HTTP
 * to that port, every host resolving to the loopback address. No volume is mounted: the containers are configured by
 * their environment.</p>
 */
class EmbedCalendarAttachmentsCozyStackTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String ROOT_DOMAIN = "cozy.localhost";
    private static final String DRIVE = "https://alice-drive." + ROOT_DOMAIN;
    private static final String ALLOWED_URLS = DRIVE.replace("alice", "%");
    private static final String ALLOWED_API_URLS = "https://%." + ROOT_DOMAIN;
    private static final int STACK_PORT = 8080;
    private static final String JSON_API = "application/vnd.api+json";
    private static final byte[] PDF = randomBytes(300 * 1024);
    private static final byte[] NOTES = "Meeting notes".getBytes(StandardCharsets.UTF_8);

    private static final Network NETWORK = Network.newNetwork();
    private static final GenericContainer<?> COUCHDB = new GenericContainer<>(DockerImageName.parse("couchdb").withTag("3.5.2"))
        .withNetwork(NETWORK)
        .withNetworkAliases("couchdb")
        .withEnv("COUCHDB_USER", "admin")
        .withEnv("COUCHDB_PASSWORD", "password")
        .withExposedPorts(5984)
        .waitingFor(Wait.forHttp("/_up").forPort(5984).forStatusCode(200))
        .withStartupTimeout(Duration.ofMinutes(1));
    private static final GenericContainer<?> COZY_STACK = new GenericContainer<>(
        DockerImageName.parse("cozy/cozy-stack@sha256:b1c463121ab4da3dad4608e2e7195e89235defb504229b029cff61478b768d11"))
        .withNetwork(NETWORK)
        .dependsOn(COUCHDB)
        .withEnv("COUCHDB_USER", "admin")
        .withEnv("COUCHDB_PASSWORD", "password")
        .withEnv("COZY_ADMIN_PASSPHRASE", "cozy")
        .withEnv("COZY_COUCHDB_URL", "http://admin:password@couchdb:5984/")
        .withEnv("COZY_FS_URL", "file:///var/lib/cozy/storage")
        .withEnv("COZY_HOST", "0.0.0.0")
        .withEnv("COZY_PORT", String.valueOf(STACK_PORT))
        .withEnv("COZY_ADMIN_HOST", "127.0.0.1")
        .withEnv("COZY_SUBDOMAINS", "flat")
        .withCommand("cozy-stack", "serve")
        .withExposedPorts(STACK_PORT)
        .waitingFor(Wait.forHttp("/version").forPort(STACK_PORT).forStatusCode(200))
        .withStartupTimeout(Duration.ofMinutes(1));

    private static int port;
    private static String instance;
    private static String filesToken;
    private static String pdfId;
    private static String reportsId;

    @BeforeAll
    static void setUpCozyStack() throws Exception {
        COZY_STACK.start();
        port = COZY_STACK.getMappedPort(STACK_PORT);
        instance = "alice." + ROOT_DOMAIN + ":" + port;
        cli("instances", "add", instance, "--passphrase", "alice1234", "--email", "alice@" + ROOT_DOMAIN);
        filesToken = cli("instances", "token-cli", instance, "io.cozy.files", "io.cozy.permissions").strip();

        reportsId = createDirectory("io.cozy.files.root-dir", "Reports");
        pdfId = createFile(reportsId, "Report Q3.pdf", "application/pdf", PDF);
    }

    @AfterAll
    static void tearDown() {
        COZY_STACK.stop();
        COUCHDB.stop();
        NETWORK.close();
    }

    private static String cli(String... arguments) throws Exception {
        String[] command = new String[arguments.length + 3];
        command[0] = "cozy-stack";
        command[1] = "--admin-port";
        command[2] = "6060";
        System.arraycopy(arguments, 0, command, 3, arguments.length);
        Container.ExecResult result = COZY_STACK.execInContainer(StandardCharsets.UTF_8, ExecConfig.builder()
            .command(command)
            .envVars(Map.of("COZY_ADMIN_PASSWORD", "cozy"))
            .build());
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout();
    }

    private static byte[] randomBytes(int size) {
        byte[] bytes = new byte[size];
        new Random(42).nextBytes(bytes);
        return bytes;
    }

    /**
     * Every host resolves to the loopback address: the stack routes the requests by their Host header.
     */
    private static HttpClient toLocalStack(HttpClient client) {
        return client.resolver(spec -> spec.hostsFileEntriesResolver((host, types) -> InetAddress.getLoopbackAddress()));
    }

    /**
     * Sends the requests of the mailet over HTTP to the port of the stack.
     */
    private static CalendarAttachmentDownloader downloader() {
        CalendarAttachmentDownloader http = new HttpCalendarAttachmentDownloader(Duration.ofSeconds(5), Duration.ofSeconds(30),
            EmbedCalendarAttachmentsCozyStackTest::toLocalStack);
        return (request, maxSize) -> http.download(new CalendarAttachmentDownloader.Request(
            URI.create("http://" + request.uri().getHost() + ":" + port + request.uri().getRawPath()
                + Optional.ofNullable(request.uri().getRawQuery()).map(query -> "?" + query).orElse("")),
            request.bearerToken(), request.jsonBody()), maxSize);
    }

    private static JsonNode api(HttpMethod method, String path, String token, String contentType, byte[] body) {
        return toLocalStack(HttpClient.create())
            .headers(headers -> headers.set("Authorization", "Bearer " + token).set("Content-Type", contentType))
            .request(method)
            .uri("http://" + instance + path)
            .send(Mono.just(Unpooled.wrappedBuffer(body)))
            .responseSingle((response, content) -> content.asByteArray()
                .defaultIfEmpty(new byte[0])
                .map(bytes -> {
                    assertThat(response.status().code()).as(new String(bytes, StandardCharsets.UTF_8)).isLessThan(300);
                    return bytes;
                }))
            .map(EmbedCalendarAttachmentsCozyStackTest::json)
            .block(Duration.ofSeconds(30));
    }

    private static JsonNode json(byte[] bytes) {
        try {
            return bytes.length == 0 ? OBJECT_MAPPER.createObjectNode() : OBJECT_MAPPER.readTree(bytes);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String createDirectory(String parentId, String name) {
        return api(HttpMethod.POST, "/files/" + parentId + "?Type=directory&Name=" + name, filesToken, JSON_API, new byte[0])
            .path("data").path("id").asText();
    }

    private static String createFile(String parentId, String name, String contentType, byte[] content) {
        return api(HttpMethod.POST, "/files/" + parentId + "?Type=file&Name=" + name.replace(" ", "%20"), filesToken, contentType, content)
            .path("data").path("id").asText();
    }

    /**
     * Shares a file or directory by link, as the drive application does.
     */
    private static JsonNode share(String fileId) {
        return share(fileId, "");
    }

    /**
     * @param attributes extra attributes of the share, e.g. its expiration date or password
     */
    private static JsonNode share(String fileId, String attributes) {
        String permission = "{\"data\":{\"type\":\"io.cozy.permissions\",\"attributes\":{" + attributes + "\"permissions\":{\"files\":"
            + "{\"type\":\"io.cozy.files\",\"verbs\":[\"GET\"],\"values\":[\"" + fileId + "\"]}}}}}";
        return api(HttpMethod.POST, "/permissions?codes=email", filesToken, JSON_API, permission.getBytes(StandardCharsets.UTF_8))
            .path("data");
    }

    private static String shortcode(JsonNode share) {
        return nonBlank(share.path("attributes").path("shortcodes").path("email").asText());
    }

    // A missing code would make the link unrecognized, and the tests of rejected shares pass for the wrong reason
    private static String nonBlank(String code) {
        assertThat(code).isNotBlank();
        return code;
    }

    private static Mail service(String allowedApiUrls, String... attachLines) throws Exception {
        EmbedCalendarAttachments testee = new EmbedCalendarAttachments(downloader());
        testee.init(FakeMailetConfig.builder()
            .mailetName("EmbedCalendarAttachments")
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, ALLOWED_URLS)
            .setProperty(EmbedCalendarAttachments.ALLOWED_API_URLS, allowedApiUrls)
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "10M")
            .setProperty(EmbedCalendarAttachments.MAX_ATTACHMENT_SIZE, "1M")
            .setProperty(EmbedCalendarAttachments.EXTRACTOR_ENGINE, "tdrivePublicLink")
            .build());
        Mail mail = mail(invitation(calendar(attachLines)));
        testee.service(mail);
        return mail;
    }

    private static Map<String, byte[]> unzip(byte[] zip) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zipInputStream = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry entry = zipInputStream.getNextEntry(); entry != null; entry = zipInputStream.getNextEntry()) {
                if (!entry.isDirectory()) {
                    entries.put(entry.getName().substring(entry.getName().lastIndexOf('/') + 1), zipInputStream.readAllBytes());
                }
            }
        }
        return entries;
    }

    private static void assertNothingEmbedded(Mail mail) throws Exception {
        assertThat(embeddedAttachments(reparse(mail.getMessage()))).isEmpty();
    }

    @Test
    void shouldEmbedSharedFiles() throws Exception {
        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share(pdfId)));

        assertThat(embeddedAttachments(reparse(mail.getMessage())))
            .usingRecursiveFieldByFieldElementComparator()
            .containsExactly(new Attachment("Report Q3.pdf", "application/pdf", PDF));
    }

    @Test
    void shouldEmbedFilesSharedWithJwtCodes() throws Exception {
        String jwt = nonBlank(share(pdfId).path("attributes").path("codes").path("email").asText());

        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + jwt);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("Report Q3.pdf");
    }

    @Test
    void shouldEmbedSharedDirectoriesAsZipArchives() throws Exception {
        String minutesId = createDirectory(reportsId, "Minutes");
        createFile(minutesId, "Report Q3.pdf", "application/pdf", PDF);
        createFile(minutesId, "notes.txt", "text/plain", NOTES);

        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share(minutesId)) + "#/");

        assertThat(embeddedAttachments(reparse(mail.getMessage())))
            .singleElement()
            .satisfies(attachment -> {
                assertThat(attachment.filename()).isEqualTo("Minutes.zip");
                assertThat(attachment.contentType()).isEqualTo("application/zip");
                assertThat(unzip(attachment.content()))
                    .containsOnlyKeys("Report Q3.pdf", "notes.txt")
                    .hasEntrySatisfying("Report Q3.pdf", content -> assertThat(content).isEqualTo(PDF))
                    .hasEntrySatisfying("notes.txt", content -> assertThat(content).isEqualTo(NOTES));
            });
    }

    @Test
    void shouldEmbedOnceAFileReferencedByTwoLinks() throws Exception {
        String link = DRIVE + "/public?sharecode=" + shortcode(share(pdfId));

        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + link, "ATTACH:" + link + "#/");

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).hasSize(1);
    }

    @Test
    void shouldSkipExpiredShares() throws Exception {
        JsonNode share = share(pdfId, "\"expires_at\":\"" + Instant.now().minusSeconds(3600) + "\",");


        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share));

        assertNothingEmbedded(mail);
    }

    @Test
    void shouldSkipPasswordProtectedShares() throws Exception {
        JsonNode share = share(pdfId, "\"password\":\"secret\",");

        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share));

        assertNothingEmbedded(mail);
    }

    @Test
    void shouldSkipUnknownSharecodes() throws Exception {
        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=UnknownCode1");

        assertNothingEmbedded(mail);
    }

    @Test
    void shouldSkipFilesLargerThanTheAttachmentLimit() throws Exception {
        String bigId = createFile("io.cozy.files.root-dir", "big.bin", "application/octet-stream", randomBytes(2 * 1024 * 1024));

        Mail mail = service(ALLOWED_API_URLS, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share(bigId)));

        assertNothingEmbedded(mail);
    }

    @Test
    void shouldNotCallApisOfStacksOutsideOfTheAllowedUrls() throws Exception {
        Mail mail = service("https://bob." + ROOT_DOMAIN, "ATTACH:" + DRIVE + "/public?sharecode=" + shortcode(share(pdfId)));

        assertNothingEmbedded(mail);
    }
}
