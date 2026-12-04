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

import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.google.common.base.Strings;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadFailedException;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.FileTooLargeException;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class EmbedCalendarAttachmentsTest {
    record Attachment(String filename, String contentType, byte[] content) {
    }

    record Call(URI uri, long maxSize, Optional<String> bearerToken, Optional<String> jsonBody) {
    }

    static class FakeDownloader implements CalendarAttachmentDownloader {
        final Map<String, DownloadedFile> files = new ConcurrentHashMap<>();
        final List<Call> requests = new CopyOnWriteArrayList<>();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxInFlight = new AtomicInteger();
        final Set<String> hanging = ConcurrentHashMap.newKeySet();
        boolean deferred = false;

        void serve(String uri, byte[] content, Optional<String> contentType, Optional<String> contentDisposition) {
            files.put(uri, new DownloadedFile(content, contentType, contentDisposition));
        }

        void serve(String uri, String content) {
            serve(uri, content.getBytes(StandardCharsets.UTF_8), Optional.empty(), Optional.empty());
        }

        @Override
        public Mono<DownloadedFile> download(CalendarAttachmentDownloader.Request request, long maxSize) {
            URI uri = request.uri();
            return Mono.defer(() -> {
                requests.add(new Call(uri, maxSize, request.bearerToken(),
                    request.jsonBody()));
                DownloadedFile file = files.get(uri.toString());
                if (file == null) {
                    return Mono.error(new DownloadFailedException("Unexpected HTTP status 404"));
                }
                if (file.content().length > maxSize) {
                    return Mono.error(new FileTooLargeException(maxSize));
                }
                if (hanging.contains(uri.toString())) {
                    return Mono.never();
                }
                maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                // Deferred downloads complete asynchronously so that several of them may overlap
                Mono<DownloadedFile> download = deferred ? Mono.delay(Duration.ofMillis(50)).thenReturn(file) : Mono.just(file);
                // Before propagating the value, which synchronously starts the next download
                return download.doOnSuccess(any -> inFlight.decrementAndGet());
            });
        }
    }

    private static final Session SESSION = Session.getDefaultInstance(new Properties());
    private static final String DRIVE_URL = "https://alice-drive.example.com/files/downloads/token/report.pdf";
    private static final String OTHER_DRIVE_URL = "https://bob-drive.example.com/files/downloads/token/notes.txt";
    private static final byte[] PDF = "%PDF-1.4 fake pdf content".getBytes(StandardCharsets.UTF_8);

    private FakeDownloader downloader;
    private EmbedCalendarAttachments testee;

    @BeforeEach
    void setUp() throws MessagingException {
        downloader = new FakeDownloader();
        testee = new EmbedCalendarAttachments(downloader);
        testee.init(config("1M"));
    }

    private static FakeMailetConfig config(String maxMessageSize) {
        return FakeMailetConfig.builder()
            .mailetName("EmbedCalendarAttachments")
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com, https://drive.example.org")
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, maxMessageSize)
            .build();
    }

    static String calendar(String... attachLines) {
        return "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nMETHOD:REQUEST\r\nBEGIN:VEVENT\r\nUID:abc\r\nSUMMARY:Meeting\r\n"
            + String.join("", List.of(attachLines).stream().map(line -> line + "\r\n").toList())
            + "END:VEVENT\r\nEND:VCALENDAR\r\n";
    }

    static String invitation(String calendar) {
        return "From: alice@example.com\r\n"
            + "To: bob@external.com\r\n"
            + "Subject: Meeting\r\n"
            + "Message-ID: <invite@example.com>\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"outer\"\r\n"
            + "\r\n"
            + "--outer\r\n"
            + "Content-Type: multipart/alternative; boundary=\"inner\"\r\n"
            + "\r\n"
            + "--inner\r\n"
            + "Content-Type: text/plain; charset=UTF-8\r\n"
            + "\r\n"
            + "You are invited\r\n"
            + "--inner\r\n"
            + "Content-Type: text/calendar; charset=UTF-8; method=REQUEST\r\n"
            + "\r\n"
            + calendar
            + "--inner--\r\n"
            + "--outer\r\n"
            + "Content-Type: application/ics; name=\"invite.ics\"\r\n"
            + "Content-Disposition: attachment; filename=\"invite.ics\"\r\n"
            + "Content-Transfer-Encoding: base64\r\n"
            + "\r\n"
            + Base64.getMimeEncoder().encodeToString(calendar.getBytes(StandardCharsets.UTF_8)) + "\r\n"
            + "--outer--\r\n";
    }

    static Mail mail(String rawMessage) throws MessagingException {
        return FakeMail.builder()
            .name("mail")
            .mimeMessage(new MimeMessage(SESSION, new ByteArrayInputStream(rawMessage.getBytes(StandardCharsets.UTF_8))))
            .build();
    }

    static MimeMessage reparse(MimeMessage message) throws Exception {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        message.writeTo(outputStream);
        return new MimeMessage(SESSION, new ByteArrayInputStream(outputStream.toByteArray()));
    }

    private static byte[] serialize(MimeMessage message) throws Exception {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        message.writeTo(outputStream);
        return outputStream.toByteArray();
    }

    static List<Attachment> embeddedAttachments(MimeMessage message) throws Exception {
        List<Attachment> attachments = new ArrayList<>();
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        for (int i = 0; i < multipart.getCount(); i++) {
            BodyPart part = multipart.getBodyPart(i);
            if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition()) && !part.getFileName().endsWith(".ics")) {
                attachments.add(new Attachment(part.getFileName(), part.getContentType().split(";")[0].trim(),
                    part.getInputStream().readAllBytes()));
            }
        }
        return attachments;
    }

    @Test
    void shouldEmbedDriveAttachment() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FMTTYPE=application/pdf;FILENAME=Report Q3.pdf:" + DRIVE_URL)));

        testee.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(embeddedAttachments(message))
            .usingRecursiveFieldByFieldElementComparator()
            .containsExactly(new Attachment("Report Q3.pdf", "application/pdf", PDF));
    }

    @Test
    void shouldKeepOriginalParts() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        assertThat(multipart.getCount()).isEqualTo(3);
        assertThat(multipart.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(multipart.getBodyPart(1).getFileName()).isEqualTo("invite.ics");
        assertThat(message.getMessageID()).isEqualTo("<invite@example.com>");
        assertThat(message.getSubject()).isEqualTo("Meeting");
    }

    @Test
    void shouldDownloadEachUrlOnce() throws Exception {
        // The calendar is both in the alternative and attached
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL, "ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(downloader.requests).hasSize(1);
        assertThat(embeddedAttachments(reparse(mail.getMessage()))).hasSize(1);
    }

    @Test
    void shouldEmbedOnceAFileReferencedByTwoCalendars() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: text/calendar; method=REQUEST\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b\r\n"
            + "Content-Type: text/calendar; method=REQUEST\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL.replace("https://alice-drive.example.com", "HTTPS://Alice-Drive.example.com.:443"))
            + "--b--\r\n");

        testee.service(mail);

        assertThat(downloader.requests).extracting(Call::uri).containsExactly(URI.create(DRIVE_URL));
        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("report.pdf");
    }

    @Test
    void shouldLeaveMailsWithNestedSignedPartsUntouched() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: text/calendar\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b\r\n"
            + "Content-Type: multipart/signed; protocol=\"application/pkcs7-signature\"; boundary=\"s\"\r\n"
            + "\r\n"
            + "--s\r\n"
            + "Content-Type: text/plain\r\n"
            + "\r\n"
            + "signed\r\n"
            + "--s\r\n"
            + "Content-Type: application/pkcs7-signature\r\n"
            + "\r\n"
            + "c2ln\r\n"
            + "--s--\r\n"
            + "--b--\r\n");
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldEmbedDownloadedFilesWhenTotalTimeoutIsReached() throws Exception {
        testee.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
            .setProperty(EmbedCalendarAttachments.TOTAL_TIMEOUT, "1s")
            .build());
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        downloader.serve(OTHER_DRIVE_URL, "notes");
        downloader.hanging.add(OTHER_DRIVE_URL);
        Mail mail = mail(invitation(calendar("ATTACH:" + OTHER_DRIVE_URL, "ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("report.pdf");
    }

    @Test
    void shouldKeepTheCharsetOfTextFiles() throws Exception {
        downloader.serve(OTHER_DRIVE_URL, "Réunion".getBytes(StandardCharsets.UTF_8), Optional.of("text/plain; charset=UTF-8; format=flowed"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + OTHER_DRIVE_URL)));

        testee.service(mail);

        MimeMultipart multipart = (MimeMultipart) reparse(mail.getMessage()).getContent();
        BodyPart part = multipart.getBodyPart(multipart.getCount() - 1);
        assertThat(new ContentType(part.getContentType()).getParameter("charset")).isEqualTo("UTF-8");
        assertThat(new ContentType(part.getContentType()).getParameter("format")).isNull();
        assertThat(new String(part.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("Réunion");
    }

    @Test
    void shouldLeaveMailUntouchedWhenTheExactSizeExceedsMaxMessageSize() throws Exception {
        // The copy grows beyond what the budget accounted for: only the exact size check catches it
        EmbedCalendarAttachments paddingMailet = new EmbedCalendarAttachments(downloader) {
            @Override
            MimeMessage copyOf(MimeMessage original) throws MessagingException {
                MimeMessage copy = super.copyOf(original);
                copy.addHeader("X-Padding", Strings.repeat("a", 2 * 1024 * 1024));
                return copy;
            }
        };
        paddingMailet.init(config("1M"));
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));
        MimeMessage original = mail.getMessage();

        paddingMailet.service(mail);

        assertThat(downloader.requests).hasSize(1);
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldLeaveMailsDeeperThanTheMimeDepthLimitUntouched() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        StringBuilder nested = new StringBuilder("Content-Type: multipart/signed; protocol=\"application/pkcs7-signature\"; boundary=\"signed\"\r\n\r\n"
            + "--signed\r\nContent-Type: text/plain\r\n\r\nsigned\r\n"
            + "--signed\r\nContent-Type: application/pkcs7-signature\r\n\r\nc2ln\r\n--signed--\r\n");
        for (int i = 0; i < EmbedCalendarAttachments.MAX_MIME_DEPTH; i++) {
            nested = new StringBuilder("Content-Type: multipart/mixed; boundary=\"n" + i + "\"\r\n\r\n--n" + i + "\r\n" + nested + "--n" + i + "--\r\n");
        }
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: text/calendar\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b\r\n"
            + nested
            + "--b--\r\n");
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldAccountForLongNonAsciiFilenames() throws Exception {
        String cjkFilename = "\u4F1A".repeat(250) + ".pdf";
        byte[] notes = "notes".getBytes(StandardCharsets.UTF_8);
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        downloader.serve(OTHER_DRIVE_URL, notes, Optional.of("text/plain"), Optional.empty());
        String rawMessage = invitation(calendar("ATTACH;FILENAME=" + cjkFilename + ":" + DRIVE_URL, "ATTACH:" + OTHER_DRIVE_URL));
        long originalSize = mail(rawMessage).getMessageSize();
        // Fits both files with the fixed part overhead only, not the RFC 2231 encoded CJK filename
        long maxMessageSize = originalSize + 2048 + EmbedCalendarAttachments.encodedPartSize(PDF.length)
            + EmbedCalendarAttachments.encodedPartSize(notes.length) + 200;
        testee.init(config(maxMessageSize + "B"));
        Mail mail = mail(rawMessage);

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("notes.txt");
        assertThat((long) serialize(mail.getMessage()).length).isLessThanOrEqualTo(maxMessageSize);
    }

    @Test
    void filenameOverheadShouldBoundTheEncodedFilenameHeaders() throws Exception {
        String cjkFilename = "\u4F1A".repeat(250) + ".pdf";
        MimeBodyPart part = new MimeBodyPart();
        part.setContent("", "application/pdf");
        part.setFileName(cjkFilename);
        part.setDisposition(Part.ATTACHMENT);
        MimeMessage message = new MimeMessage(SESSION);
        message.setContent(new MimeMultipart(part));
        // Updates the headers of the part, as when embedding
        message.saveChanges();
        long headersSize = Collections.list(part.getAllHeaderLines()).stream().mapToLong(line -> line.length() + 2).sum();

        assertThat(EmbedCalendarAttachments.filenameOverhead(cjkFilename)).isGreaterThan(headersSize);
    }

    @Test
    void shouldLabelTextFilesWithoutCharsetWithTheDetectedOne() throws Exception {
        downloader.serve("https://alice-drive.example.com/ascii.txt", "plain".getBytes(StandardCharsets.US_ASCII), Optional.empty(), Optional.empty());
        downloader.serve("https://alice-drive.example.com/utf8.txt", "Réunion".getBytes(StandardCharsets.UTF_8), Optional.of("text/plain"), Optional.empty());
        downloader.serve("https://alice-drive.example.com/latin1.csv", "Réunion".getBytes(StandardCharsets.ISO_8859_1), Optional.of("text/csv"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FMTTYPE=text/plain:https://alice-drive.example.com/ascii.txt",
            "ATTACH:https://alice-drive.example.com/utf8.txt", "ATTACH:https://alice-drive.example.com/latin1.csv")));

        testee.service(mail);

        MimeMultipart multipart = (MimeMultipart) reparse(mail.getMessage()).getContent();
        List<String> contentTypes = new ArrayList<>();
        for (int i = 2; i < multipart.getCount(); i++) {
            ContentType contentType = new ContentType(multipart.getBodyPart(i).getContentType());
            contentTypes.add(contentType.getBaseType() + ";" + contentType.getParameter("charset"));
        }
        assertThat(contentTypes).containsExactly("text/plain;us-ascii", "text/plain;utf-8", "application/octet-stream;null");
    }

    @Nested
    class TdrivePublicLink {
        private static final String SHARE_LINK = "https://alice-drive.example.com/public?sharecode=Hf1RZvUBDDH8";
        private static final String STACK = "https://alice.example.com/";
        private static final String FILE_ID = "0196eac1-e776-7494-8431-22d79164c5f8";
        private static final String DIRECTORY_ID = "efc948fd6fbde66aa150fb1eee2d7148";

        @BeforeEach
        void setUp() throws MessagingException {
            testee.init(FakeMailetConfig.builder()
                .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
                .setProperty(EmbedCalendarAttachments.ALLOWED_API_URLS, "https://%.example.com")
                .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
                .setProperty(EmbedCalendarAttachments.EXTRACTOR_ENGINE, "tdrivePublicLink")
                .build());
        }

        @Test
        void shouldNotDownloadUrlsOfTheApiOriginsAsIs() throws Exception {
            downloader.serve("https://intranet.example.com/hr/salaries.csv", "secret");
            Mail mail = mail(invitation(calendar("ATTACH:https://intranet.example.com/hr/salaries.csv")));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).isEmpty();
            assertThat(mail.getMessage()).isSameAs(original);
        }

        @Test
        void initShouldRequireAllowedApiUrls() {
            EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

            assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
                .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
                .setProperty(EmbedCalendarAttachments.EXTRACTOR_ENGINE, "tdrivePublicLink")
                .build()))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining(EmbedCalendarAttachments.ALLOWED_API_URLS);
        }

        @Test
        void shouldNotCallDriveApisOutsideOfTheAllowedUrls() throws Exception {
            testee.init(FakeMailetConfig.builder()
                .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
                .setProperty(EmbedCalendarAttachments.ALLOWED_API_URLS, "https://alice.example.com")
                .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
                .setProperty(EmbedCalendarAttachments.EXTRACTOR_ENGINE, "tdrivePublicLink")
                .build());
            shareFile();
            Mail mail = mail(invitation(calendar("ATTACH:https://admin-drive.example.com/public?sharecode=Hf1RZvUBDDH8")));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).isEmpty();
            assertThat(mail.getMessage()).isSameAs(original);
        }

        private static String permission(String... ids) {
            return "{\"data\":{\"type\":\"io.cozy.permissions\",\"attributes\":{\"type\":\"share\",\"permissions\":"
                + "{\"files\":{\"type\":\"io.cozy.files\",\"verbs\":[\"GET\"],\"values\":[\""
                + String.join("\",\"", ids) + "\"]}}}}}";
        }

        private static String metadata(String type, String name, long size) {
            return "{\"data\":{\"type\":\"io.cozy.files\",\"attributes\":{\"type\":\"" + type + "\",\"name\":\"" + name
                + "\",\"size\":\"" + size + "\"}}}";
        }

        private void shareFile() {
            downloader.serve(STACK + "permissions/self", permission(FILE_ID));
            downloader.serve(STACK + "files/" + FILE_ID, metadata("file", "J1.pdf", PDF.length));
            downloader.serve(STACK + "files/download/" + FILE_ID, PDF, Optional.of("application/pdf"),
                Optional.of("inline; filename=\"J1.pdf\""));
        }

        @Test
        void shouldEmbedSharedFiles() throws Exception {
            shareFile();
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));

            testee.service(mail);

            assertThat(embeddedAttachments(reparse(mail.getMessage())))
                .usingRecursiveFieldByFieldElementComparator()
                .containsExactly(new Attachment("J1.pdf", "application/pdf", PDF));
        }

        @Test
        void shouldAuthenticateApiCallsWithTheSharecode() throws Exception {
            shareFile();
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));

            testee.service(mail);

            assertThat(downloader.requests)
                .extracting(request -> request.uri().toString(), Call::bearerToken)
                .containsExactly(
                    tuple(STACK + "permissions/self", Optional.of("Hf1RZvUBDDH8")),
                    tuple(STACK + "files/" + FILE_ID, Optional.of("Hf1RZvUBDDH8")),
                    tuple(STACK + "files/download/" + FILE_ID, Optional.of("Hf1RZvUBDDH8")));
        }

        @Test
        void shouldIgnoreFragments() throws Exception {
            shareFile();
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK + "#/", "ATTACH:" + SHARE_LINK)));

            testee.service(mail);

            assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("J1.pdf");
        }

        @Test
        void shouldEmbedSharedDirectoriesAsZipArchives() throws Exception {
            byte[] zip = "PK zip".getBytes(StandardCharsets.UTF_8);
            downloader.serve(STACK + "permissions/self", permission(DIRECTORY_ID));
            downloader.serve(STACK + "files/" + DIRECTORY_ID, "{\"data\":{\"attributes\":{\"type\":\"directory\",\"name\":\"ux-review\"}}}");
            downloader.serve(STACK + "files/archive", "{\"links\":{\"related\":\"/files/archive/7390821089fb3274/ux-review.zip\"}}");
            downloader.serve(STACK + "files/archive/7390821089fb3274/ux-review.zip", zip, Optional.of("application/zip"),
                Optional.of("attachment; filename=\"ux-review.zip\""));
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));

            testee.service(mail);

            assertThat(embeddedAttachments(reparse(mail.getMessage())))
                .usingRecursiveFieldByFieldElementComparator()
                .containsExactly(new Attachment("ux-review.zip", "application/zip", zip));
            assertThat(downloader.requests)
                .filteredOn(request -> request.uri().toString().equals(STACK + "files/archive"))
                .singleElement()
                .satisfies(request -> {
                    assertThat(request.bearerToken()).contains("Hf1RZvUBDDH8");
                    assertThatJson(request.jsonBody().orElseThrow())
                        .isEqualTo("{\"data\":{\"type\":\"io.cozy.archives\",\"attributes\":{\"name\":\"ux-review\",\"ids\":[\"" + DIRECTORY_ID + "\"]}}}");
                });
        }

        @Test
        void shouldRejectArchiveLinksOutsideOfTheStack() throws Exception {
            downloader.serve(STACK + "permissions/self", permission(DIRECTORY_ID));
            downloader.serve(STACK + "files/" + DIRECTORY_ID, "{\"data\":{\"attributes\":{\"type\":\"directory\",\"name\":\"ux-review\"}}}");
            downloader.serve(STACK + "files/archive", "{\"links\":{\"related\":\"https://evil.com/files/archive/a.zip\"}}");
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).extracting(request -> request.uri().getHost()).doesNotContain("evil.com");
            assertThat(mail.getMessage()).isSameAs(original);
        }

        @Test
        void shouldNotDownloadSharedFilesLargerThanTheLimit() throws Exception {
            downloader.serve(STACK + "permissions/self", permission(FILE_ID));
            downloader.serve(STACK + "files/" + FILE_ID, metadata("file", "big.iso", 100L * 1024 * 1024));
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).extracting(request -> request.uri().toString())
                .doesNotContain(STACK + "files/download/" + FILE_ID);
            assertThat(mail.getMessage()).isSameAs(original);
        }

        @Test
        void shouldSkipRevokedShares() throws Exception {
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).extracting(request -> request.uri().toString()).containsExactly(STACK + "permissions/self");
            assertThat(mail.getMessage()).isSameAs(original);
        }

        @Test
        void shouldSkipSharesOfSeveralFiles() throws Exception {
            downloader.serve(STACK + "permissions/self", permission(FILE_ID, DIRECTORY_ID));
            Mail mail = mail(invitation(calendar("ATTACH:" + SHARE_LINK)));
            MimeMessage original = mail.getMessage();

            testee.service(mail);

            assertThat(downloader.requests).hasSize(1);
            assertThat(mail.getMessage()).isSameAs(original);
        }

        @Test
        void shouldDownloadOtherUrlsAsIs() throws Exception {
            downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
            Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));

            testee.service(mail);

            assertThat(downloader.requests).extracting(Call::uri, Call::bearerToken)
                .containsExactly(tuple(URI.create(DRIVE_URL), Optional.empty()));
            assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("report.pdf");
        }

        @Test
        void initShouldRejectUnknownEngines() {
            EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

            assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
                .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
                .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
                .setProperty(EmbedCalendarAttachments.EXTRACTOR_ENGINE, "unknown")
                .build()))
                .isInstanceOf(MessagingException.class)
                .hasMessageContaining("tdrivePublicLink");
        }
    }

    @Test
    void shouldEmbedSeveralAttachmentsInOrder() throws Exception {
        downloader.deferred = true;
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        downloader.serve(OTHER_DRIVE_URL, "notes".getBytes(StandardCharsets.UTF_8), Optional.of("text/plain"), Optional.empty());
        downloader.serve("https://drive.example.org/c.txt", "third");
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL, "ATTACH:" + OTHER_DRIVE_URL, "ATTACH:https://drive.example.org/c.txt")));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage())))
            .extracting(Attachment::filename)
            .containsExactly("report.pdf", "notes.txt", "c.txt");
    }

    @Test
    void shouldDownloadAtMostTwoFilesAtATime() throws Exception {
        downloader.deferred = true;
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String url = "https://alice-drive.example.com/file" + i + ".txt";
            downloader.serve(url, "content " + i);
            lines.add("ATTACH:" + url);
        }
        Mail mail = mail(invitation(calendar(lines.toArray(String[]::new))));

        testee.service(mail);

        assertThat(downloader.maxInFlight.get()).isEqualTo(2);
        assertThat(embeddedAttachments(reparse(mail.getMessage()))).hasSize(6);
    }

    @Test
    void shouldDownloadAtMostTwoFilesAtATimeAllMailsTogether() throws Exception {
        downloader.deferred = true;
        List<Mail> mails = new ArrayList<>();
        for (int mailIndex = 0; mailIndex < 4; mailIndex++) {
            List<String> lines = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                String url = "https://alice-drive.example.com/mail" + mailIndex + "/file" + i + ".txt";
                downloader.serve(url, "content " + i);
                lines.add("ATTACH:" + url);
            }
            mails.add(mail(invitation(calendar(lines.toArray(String[]::new)))));
        }

        Flux.fromIterable(mails)
            .flatMap(mail -> Mono.fromRunnable(() -> testee.service(mail)).subscribeOn(Schedulers.boundedElastic()), mails.size())
            .blockLast();

        assertThat(downloader.maxInFlight.get()).isEqualTo(2);
        for (Mail mail : mails) {
            assertThat(embeddedAttachments(reparse(mail.getMessage()))).hasSize(3);
        }
    }

    @Test
    void shouldIgnoreUrlsOutsideOfTheDrive() throws Exception {
        Mail mail = mail(invitation(calendar(
            "ATTACH:https://evil.com/file.pdf",
            "ATTACH:http://alice-drive.example.com/file.pdf",
            "ATTACH:https://alice-drive.example.com.evil.com/file.pdf",
            "ATTACH:https://alice-drive.example.com:8080/file.pdf",
            "ATTACH:https://user@alice-drive.example.com/file.pdf",
            "ATTACH:https://169.254.169.254/latest/meta-data",
            "ATTACH:file:///etc/passwd",
            "ATTACH:not an url")));
        byte[] original = serialize(mail.getMessage());

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(serialize(mail.getMessage())).isEqualTo(original);
    }

    @Test
    void shouldLeaveMailsWithoutCalendarUntouched() throws Exception {
        Mail mail = mail("From: alice@example.com\r\nSubject: Hi\r\nContent-Type: text/plain\r\n\r\nATTACH:" + DRIVE_URL + "\r\n");
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldIgnoreInlineBinaryAttaches() throws Exception {
        Mail mail = mail(invitation(calendar("ATTACH;VALUE=BINARY;ENCODING=BASE64;FMTTYPE=text/plain:aGVsbG8=")));
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldWrapSinglePartCalendar() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        String calendar = calendar("ATTACH:" + DRIVE_URL);
        Mail mail = mail("From: alice@example.com\r\n"
            + "Subject: Meeting\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: text/calendar; charset=UTF-8; method=REQUEST\r\n"
            + "Content-Transfer-Encoding: quoted-printable\r\n"
            + "\r\n"
            + calendar);

        testee.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        assertThat(multipart.getCount()).isEqualTo(2);
        BodyPart calendarPart = multipart.getBodyPart(0);
        assertThat(calendarPart.getContentType()).isEqualTo("text/calendar; charset=UTF-8; method=REQUEST");
        assertThat(calendarPart.getHeader("Content-Transfer-Encoding")).containsExactly("quoted-printable");
        assertThat(new String(calendarPart.getInputStream().readAllBytes(), StandardCharsets.UTF_8)).isEqualTo(calendar);
        assertThat(embeddedAttachments(message))
            .usingRecursiveFieldByFieldElementComparator()
            .containsExactly(new Attachment("report.pdf", "application/pdf", PDF));
    }

    @Test
    void shouldWrapAlternativeRoot() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail("From: alice@example.com\r\n"
            + "Subject: Meeting\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/alternative; boundary=\"alt\"\r\n"
            + "\r\n"
            + "--alt\r\n"
            + "Content-Type: text/plain\r\n"
            + "\r\n"
            + "You are invited\r\n"
            + "--alt\r\n"
            + "Content-Type: text/calendar; method=REQUEST\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--alt--\r\n");

        testee.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        assertThat(multipart.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(((MimeMultipart) multipart.getBodyPart(0).getContent()).getCount()).isEqualTo(2);
        assertThat(embeddedAttachments(message)).extracting(Attachment::filename).containsExactly("report.pdf");
    }

    @Test
    void shouldDetectCalendarByFilename() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: text/plain\r\n"
            + "\r\n"
            + "Hi\r\n"
            + "--b\r\n"
            + "Content-Type: application/octet-stream\r\n"
            + "Content-Disposition: attachment; filename=\"meeting.ICS\"\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b--\r\n");

        testee.service(mail);

        assertThat(downloader.requests).extracting(Call::uri).containsExactly(URI.create(DRIVE_URL));
    }

    @Test
    void shouldNotReadCalendarsOfAttachedMessages() throws Exception {
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: message/rfc822\r\n"
            + "\r\n"
            + "Content-Type: text/calendar\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b--\r\n");

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
    }

    @Test
    void shouldNotReadAttachedMessagesNamedAsCalendars() throws Exception {
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/mixed; boundary=\"b\"\r\n"
            + "\r\n"
            + "--b\r\n"
            + "Content-Type: message/rfc822; name=\"meeting.ics\"\r\n"
            + "Content-Disposition: attachment; filename=\"meeting.ics\"\r\n"
            + "\r\n"
            + "Content-Type: text/calendar\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--b--\r\n");

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
    }

    @Test
    void shouldFallBackToTheResponseFilenameWhenTheCalendarOneIsUnusable() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.of("attachment; filename=\"Report.pdf\""));
        Mail mail = mail(invitation(calendar("ATTACH;FILENAME=\u202E:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("Report.pdf");
    }

    @Test
    void shouldLeaveSignedMailsUntouched() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail("From: alice@example.com\r\n"
            + "MIME-Version: 1.0\r\n"
            + "Content-Type: multipart/signed; protocol=\"application/pkcs7-signature\"; boundary=\"s\"\r\n"
            + "\r\n"
            + "--s\r\n"
            + "Content-Type: text/calendar\r\n"
            + "\r\n"
            + calendar("ATTACH:" + DRIVE_URL)
            + "--s\r\n"
            + "Content-Type: application/pkcs7-signature\r\n"
            + "\r\n"
            + "c2ln\r\n"
            + "--s--\r\n");
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldUseContentDispositionFilenameWhenNoFilenameParameter() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.of("attachment; filename=\"Budget.pdf\""));
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("Budget.pdf");
    }

    @Test
    void shouldSanitizeFilenames() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FILENAME=\"../../etc/evil‮fdp.exe^nBcc: x\":" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename)
            .containsExactly("evilfdp.exeBcc: x");
    }

    @Test
    void sanitizeFilenameShouldRemoveHeaderUnsafeCharacters() {
        assertThat(EmbedCalendarAttachments.sanitizeFilename("a\r\nBcc: x\u0000\t\u001B.pdf")).isEqualTo("aBcc: x.pdf");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("invoice\u202Efdp.exe")).isEqualTo("invoicefdp.exe");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("\u2066a\u2069\u200F\u200Bb\uFEFF.pdf")).isEqualTo("ab.pdf");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("a\u2028b\u2029c\u0085d\uD800.pdf")).isEqualTo("abcd.pdf");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("C:\\Users\\..\\x/../../report.pdf")).isEqualTo("report.pdf");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("  rapport réunion 📅.pdf  ")).isEqualTo("rapport réunion 📅.pdf");
        assertThat(EmbedCalendarAttachments.sanitizeFilename("a".repeat(300) + ".pdf")).hasSize(255);
    }

    @Test
    void shouldUseDefaultFilenameWhenNothingIsLeft() throws Exception {
        downloader.serve("https://alice-drive.example.com/files/..", "content");
        Mail mail = mail(invitation(calendar("ATTACH;FILENAME=\"\u202E^n\":https://alice-drive.example.com/files/..")));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("attachment");
    }

    @Test
    void shouldSanitizeContentDispositionFilenames() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("application/pdf"), Optional.of("attachment; filename*=UTF-8''..%2F%E2%80%AEevil%0D%0A.pdf"));
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("evil.pdf");
    }

    @Test
    void shouldDefaultToOctetStream() throws Exception {
        downloader.serve(DRIVE_URL, PDF, Optional.of("not a type"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FMTTYPE=message/rfc822:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::contentType)
            .containsExactly("application/octet-stream");
    }

    @Test
    void shouldRejectHtmlLandingPages() throws Exception {
        downloader.serve(DRIVE_URL, "<html>Login</html>".getBytes(StandardCharsets.UTF_8), Optional.of("text/html; charset=utf-8"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FMTTYPE=application/pdf:" + DRIVE_URL)));
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldAcceptDeclaredHtmlFiles() throws Exception {
        downloader.serve(DRIVE_URL, "<html>Agenda</html>".getBytes(StandardCharsets.UTF_8), Optional.of("text/html"), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH;FMTTYPE=text/html;FILENAME=agenda.html:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("agenda.html");
    }

    @Test
    void shouldSkipFailedDownloads() throws Exception {
        downloader.serve(OTHER_DRIVE_URL, "notes");
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL, "ATTACH:" + OTHER_DRIVE_URL)));

        testee.service(mail);

        assertThat(embeddedAttachments(reparse(mail.getMessage()))).extracting(Attachment::filename).containsExactly("notes.txt");
    }

    @Test
    void shouldLeaveMailUntouchedWhenAllDownloadsFail() throws Exception {
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).hasSize(1);
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldCapDownloadsAtMaxAttachmentSize() throws Exception {
        testee = new EmbedCalendarAttachments(downloader);
        testee.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "10M")
            .setProperty(EmbedCalendarAttachments.MAX_ATTACHMENT_SIZE, "1K")
            .build());
        downloader.serve(DRIVE_URL, new byte[2048], Optional.empty(), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));
        MimeMessage original = mail.getMessage();

        testee.service(mail);

        assertThat(downloader.requests).extracting(Call::maxSize).containsExactly(1024L);
        assertThat(mail.getMessage()).isSameAs(original);
    }

    @Test
    void shouldNeverExceedMaxMessageSize() throws Exception {
        testee.init(config("40K"));
        downloader.deferred = true;
        downloader.serve(DRIVE_URL, new byte[15_000], Optional.empty(), Optional.empty());
        downloader.serve(OTHER_DRIVE_URL, new byte[15_000], Optional.empty(), Optional.empty());
        downloader.serve("https://drive.example.org/c.bin", new byte[15_000], Optional.empty(), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL, "ATTACH:" + OTHER_DRIVE_URL, "ATTACH:https://drive.example.org/c.bin")));

        testee.service(mail);

        assertThat(serialize(mail.getMessage()).length).isLessThanOrEqualTo(40 * 1024);
        assertThat(embeddedAttachments(reparse(mail.getMessage()))).hasSizeBetween(1, 2);
    }

    @Test
    void shouldCapDownloadsAtRemainingMessageBudget() throws Exception {
        testee.init(config("20K"));
        downloader.serve(DRIVE_URL, new byte[10], Optional.empty(), Optional.empty());
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL)));

        testee.service(mail);

        assertThat(downloader.requests).singleElement()
            .satisfies(request -> assertThat(request.maxSize()).isLessThan(20 * 1024 * 3 / 4));
    }

    @Test
    void shouldNotDownloadWhenMailIsAlreadyTooLarge() throws Exception {
        testee.init(config("2K"));
        Mail mail = mail(invitation(calendar("ATTACH:" + DRIVE_URL, "DESCRIPTION:" + Strings.repeat("a", 2048))));

        testee.service(mail);

        assertThat(downloader.requests).isEmpty();
    }

    @Test
    void shouldLimitTheNumberOfAttachments() throws Exception {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            String url = "https://alice-drive.example.com/file" + i + ".txt";
            downloader.serve(url, "content " + i);
            lines.add("ATTACH:" + url);
        }
        Mail mail = mail(invitation(calendar(lines.toArray(String[]::new))));

        testee.service(mail);

        assertThat(downloader.requests).hasSize(10);
    }

    @Test
    void initShouldRequireAllowedUrls() {
        EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
            .build()))
            .isInstanceOf(MessagingException.class);
    }

    @Test
    void initShouldRejectInvalidAllowedUrls() {
        EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "http://%-drive.example.com")
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
            .build()))
            .isInstanceOf(MessagingException.class);
    }

    @Test
    void initShouldRequireMaxMessageSize() {
        EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
            .build()))
            .isInstanceOf(MessagingException.class);
    }

    @Test
    void initShouldRejectInvalidConcurrency() {
        EmbedCalendarAttachments mailet = new EmbedCalendarAttachments(downloader);

        assertThatThrownBy(() -> mailet.init(FakeMailetConfig.builder()
            .setProperty(EmbedCalendarAttachments.ALLOWED_URLS, "https://%-drive.example.com")
            .setProperty(EmbedCalendarAttachments.MAX_MESSAGE_SIZE, "1M")
            .setProperty(EmbedCalendarAttachments.MAX_CONCURRENT_DOWNLOADS, "0")
            .build()))
            .isInstanceOf(MessagingException.class);
    }

    @Test
    void sizeEstimatesShouldBeConsistent() {
        for (long size : new long[] {0, 1, 2, 3, 56, 57, 58, 1000, 1_000_000}) {
            assertThat(EmbedCalendarAttachments.maxDecodedSize(EmbedCalendarAttachments.encodedPartSize(size)))
                .isGreaterThanOrEqualTo(size - 57);
            assertThat(EmbedCalendarAttachments.encodedPartSize(EmbedCalendarAttachments.maxDecodedSize(size + 4096)))
                .isLessThanOrEqualTo(size + 4096);
        }
    }
}
