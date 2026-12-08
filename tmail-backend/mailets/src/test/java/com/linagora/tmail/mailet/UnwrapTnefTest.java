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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.apache.poi.hmef.Attachment;
import org.apache.poi.hmef.CompressedRTF;
import org.apache.poi.hmef.HMEFMessage;
import org.apache.poi.hmef.attribute.MAPIAttribute;
import org.apache.poi.hmef.attribute.MAPIRtfAttribute;
import org.apache.poi.hmef.attribute.TNEFAttribute;
import org.apache.poi.util.RecordFormatException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class UnwrapTnefTest {
    record ExtractedPart(String filename, String contentType, String disposition, byte[] content) {
    }

    record TnefFile(String filename, byte[] content) {
    }

    private static final int BIG_RTF_SIZE = 1_500_000;
    private static final byte[] BIG_RTF = bigRtf();

    private static final Session SESSION = Session.getDefaultInstance(new Properties());
    private static final String TNEF_RESOURCE = "tnef/quick-winmail.dat";

    private static byte[] tnefBytes;
    private static List<Attachment> expectedAttachments;
    private static List<String> expectedFilenames;

    private UnwrapTnef mailet;
    private Logger logger;
    private Level originalLogLevel;
    private ListAppender<ILoggingEvent> logs;
    private int originalCompressedRtfLimit;
    private int originalMapiRtfLimit;
    private int originalMapiAttributeLimit;
    private int originalTnefAttributeLimit;

    @BeforeAll
    static void loadFixture() throws IOException {
        try (InputStream inputStream = UnwrapTnefTest.class.getClassLoader().getResourceAsStream(TNEF_RESOURCE)) {
            tnefBytes = inputStream.readAllBytes();
        }
        expectedAttachments = new HMEFMessage(new ByteArrayInputStream(tnefBytes)).getAttachments();
        expectedFilenames = expectedAttachments.stream()
            .map(Attachment::getLongFilename)
            .toList();
    }

    @BeforeEach
    void setUp() throws MessagingException {
        // UnwrapTnef adjusts these JVM-wide limits, never restoring them: restore them after each test
        originalCompressedRtfLimit = CompressedRTF.getMaxRecordLength();
        originalMapiRtfLimit = MAPIRtfAttribute.getMaxRecordLength();
        originalMapiAttributeLimit = MAPIAttribute.getMaxRecordLength();
        originalTnefAttributeLimit = TNEFAttribute.getMaxRecordLength();
        mailet = new UnwrapTnef();
        mailet.init(FakeMailetConfig.builder().build());

        logger = (Logger) LoggerFactory.getLogger(UnwrapTnef.class);
        originalLogLevel = logger.getLevel();
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        logger.setLevel(Level.DEBUG);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(logs);
        logger.setLevel(originalLogLevel);
        CompressedRTF.setMaxRecordLength(originalCompressedRtfLimit);
        MAPIRtfAttribute.setMaxRecordLength(originalMapiRtfLimit);
        MAPIAttribute.setMaxRecordLength(originalMapiAttributeLimit);
        TNEFAttribute.setMaxRecordLength(originalTnefAttributeLimit);
    }

    @Test
    void getMailetInfoShouldReturnExpectedValue() {
        assertThat(mailet.getMailetInfo()).isEqualTo("UnwrapTnef Mailet");
    }

    @Test
    void fixtureShouldContainTheExpectedAttachments() {
        assertThat(expectedFilenames)
            .containsExactly("quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void shouldReplaceTnefPartByExtractedAttachments() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setSubject("Rich text mail")
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        List<ExtractedPart> attachments = attachments(message);
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
        assertThat(attachments)
            .extracting(ExtractedPart::disposition)
            .containsOnly(Part.ATTACHMENT);
        assertThat(message.getSubject()).isEqualTo("Rich text mail");
        assertThat(textContents(message)).containsExactly("Hello");
    }

    @Test
    void extractedAttachmentsShouldHaveTheOriginalContent() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        for (Attachment expected : expectedAttachments) {
            assertThat(attachments)
                .filteredOn(part -> part.filename().equals(expected.getLongFilename()))
                .singleElement()
                .satisfies(part -> assertThat(part.content()).isEqualTo(expected.getContents()));
        }
        assertThat(attachments)
            .filteredOn(part -> part.filename().equals("quick.txt"))
            .singleElement()
            .satisfies(part -> assertThat(new String(part.content(), StandardCharsets.US_ASCII))
                .contains("The quick brown fox jumps over the lazy dog"));
    }

    @Test
    void extractedAttachmentsShouldHaveAContentTypeGuessedFromTheirExtension() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename, ExtractedPart::contentType)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("message.rtf", "application/rtf"),
                org.assertj.core.groups.Tuple.tuple("quick.doc", "application/msword"),
                org.assertj.core.groups.Tuple.tuple("quick.html", "text/html"),
                org.assertj.core.groups.Tuple.tuple("quick.pdf", "application/pdf"),
                org.assertj.core.groups.Tuple.tuple("quick.txt", "text/plain"),
                org.assertj.core.groups.Tuple.tuple("quick.xml", "application/xml"));
    }

    @Test
    void extractedAttachmentsShouldBeBase64Encoded() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        MimeMultipart multipart = (MimeMultipart) reparse(mail.getMessage()).getContent();
        for (int i = 1; i < multipart.getCount(); i++) {
            assertThat(((MimeBodyPart) multipart.getBodyPart(i)).getEncoding()).isEqualTo("base64");
        }
    }

    @Test
    void rtfBodyShouldBeExtractedAsMessageRtf() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .filteredOn(part -> part.filename().equals("message.rtf"))
            .singleElement()
            .satisfies(part -> assertThat(new String(part.content(), StandardCharsets.ISO_8859_1)).startsWith("{\\rtf1"));
    }

    @Test
    void rtfBodyShouldNotBeExtractedWhenDisabled() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("includeRtfBody", "false")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void originalTnefPartShouldBeKeptWhenConfigured() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
        assertThat(attachments.getFirst().content()).isEqualTo(tnefBytes);
    }

    @Test
    void shouldUnwrapTnefInNestedMultipart() throws Exception {
        MimeMultipart nested = MimeMessageBuilder.multipartBuilder()
            .subType("mixed")
            .addBody(textPart("Nested"))
            .addBody(tnefPart())
            .build();
        MimeMultipart alternative = MimeMessageBuilder.multipartBuilder()
            .subType("alternative")
            .addBody(textPart("Plain"))
            .addBody(MimeMessageBuilder.bodyPartBuilder().data("<p>Html</p>").type("text/html; charset=UTF-8"))
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                MimeMessageBuilder.bodyPartBuilder().data(alternative),
                MimeMessageBuilder.bodyPartBuilder().data(nested)));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(2);
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        MimeMultipart rewrittenNested = (MimeMultipart) root.getBodyPart(1).getContent();
        assertThat(rewrittenNested.getCount()).isEqualTo(7);
        assertThat(rewrittenNested.getBodyPart(0).getContent()).isEqualTo("Nested");
    }

    @Test
    void shouldDetectTnefByWinmailDatFilename() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data(tnefBytes)
                    .type("application/octet-stream")
                    .filename("WINMAIL.DAT")
                    .disposition("attachment")));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void shouldDetectVndMsTnefContentType() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data(tnefBytes)
                    .type("application/vnd.ms-tnef")
                    .filename("other.bin")
                    .disposition("attachment")));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .contains("quick.doc")
            .doesNotContain("other.bin");
    }

    @Test
    void shouldUnwrapSinglePartTnefMessage() throws Exception {
        MimeMessage original = new MimeMessage(SESSION);
        original.setSubject("Single part");
        original.setContent(tnefBytes, "application/ms-tnef");
        original.setHeader("Content-Transfer-Encoding", "base64");
        original.setFileName("winmail.dat");
        original.saveChanges();
        Mail mail = mailOf(original);

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        assertThat(message.getHeader("Content-Transfer-Encoding")).isNull();
        assertThat(message.getHeader("Content-Disposition")).isNull();
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void signedMessageShouldBeLeftUntouched() throws Exception {
        MimeMultipart signed = MimeMessageBuilder.multipartBuilder()
            .subType("signed")
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data(MimeMessageBuilder.multipartBuilder()
                    .subType("mixed")
                    .addBody(textPart("Hello"))
                    .addBody(tnefPart())
                    .build()))
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data("signature".getBytes(StandardCharsets.US_ASCII))
                .type("application/pkcs7-signature")
                .filename("smime.p7s"))
            .build();
        MimeMessage original = MimeMessageBuilder.mimeMessageBuilder()
            .setContent(signed)
            .build();
        Mail mail = mailOf(original);
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void encryptedMessageShouldBeLeftUntouched() throws Exception {
        MimeMessage original = new MimeMessage(SESSION);
        original.setContent(tnefBytes, "application/pkcs7-mime; smime-type=enveloped-data");
        original.setFileName("winmail.dat");
        original.saveChanges();
        Mail mail = mailOf(original);
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void corruptedTnefShouldBeLeftUntouched() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("this is not a TNEF stream".getBytes(StandardCharsets.US_ASCII))
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void truncatedTnefShouldBeLeftUntouched() throws Exception {
        byte[] truncated = java.util.Arrays.copyOf(tnefBytes, tnefBytes.length / 2);
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data(truncated)
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.WARN)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Failed to unwrap TNEF attachment(s) of mail mail, leaving it untouched");
    }

    @Test
    void tnefDeclaringAnAttributeOverPoiLimitsShouldBeLeftUntouchedWithAWarning() throws Exception {
        // Refused by the POI TNEF attribute limit: a corrupted TNEF part, unlike a too big compressed RTF property
        byte[] corrupted = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x223E9F78) // TNEF signature
            .putShort((short) 0x0001) // key
            .put((byte) 0x01) // message level
            .putShort((short) 0x9003) // attMsgProps
            .putShort((short) 0x0006) // byte type
            .putInt(Integer.MAX_VALUE) // length
            .array();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                winmailDatPart().data(corrupted)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.WARN)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Failed to unwrap TNEF attachment(s) of mail mail, leaving it untouched");
    }

    @Test
    void mailShouldBeLeftUntouchedWhenOneOfSeveralTnefPartsIsCorrupted() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("this is not a TNEF stream".getBytes(StandardCharsets.US_ASCII))
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void nonTnefMailShouldBeLeftUntouched() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("%PDF-1.4".getBytes(StandardCharsets.US_ASCII))
                    .type("application/pdf")
                    .filename("report.pdf")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void textMailShouldBeLeftUntouched() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setText("Hello"));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void tnefLargerThanMaxSizeShouldBeLeftUntouched() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxTnefSize", "1K")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void tnefWithMoreAttachmentsThanMaxShouldBeLeftUntouched() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxAttachments", "4")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void tnefWithExactlyMaxAttachmentsShouldBeUnwrapped() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxAttachments", "5")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .contains("quick.doc");
    }

    @Test
    void tnefWithMoreAttachmentsThanMaxShouldBeLeftUntouchedBeforeParsing() throws Exception {
        TnefBuilder tnef = new TnefBuilder();
        for (int i = 0; i < 101; i++) {
            tnef.attachmentWithoutData("f" + i + ".txt");
        }
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("TNEF part of mail mail contains 101 attachments (more than 100), leaving it untouched");
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void tnefWithMoreMapiValuesThanAllowedShouldBeLeftUntouched() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxAttachments", "1")
            .build());
        int count = 10_000;
        ByteBuffer mapiProperties = ByteBuffer.allocate(4 + 8 * count).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(count);
        for (int i = 0; i < count; i++) {
            mapiProperties.putShort(MAPI_TYPE_LONG).putShort((short) 0x6600).putInt(i);
        }
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .mapiProperties(mapiProperties.array())
                    .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII))))));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("TNEF part of mail mail contains 10004 attributes and MAPI values (more than 10000), leaving it untouched");
    }

    @Test
    void tnefWithAMapiValueCutShortShouldBeLeftUntouchedWithoutParsing() throws Exception {
        // POI would keep this 1 byte value as a zero filled 14 MiB array: a few of them exhaust the heap
        byte[] mapiProperties = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1) // property count
            .putShort(MAPI_TYPE_BINARY)
            .putShort((short) 0x6600)
            .putInt(1) // value count
            .putInt(14 * 1024 * 1024) // declared value length
            .put((byte) 'a') // the only byte left in the attribute
            .array();
        byte[] tnef = new TnefBuilder()
            .mapiProperties(mapiProperties)
            .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII)))
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                winmailDatPart().data(tnef)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.WARN)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Failed to unwrap TNEF attachment(s) of mail mail, leaving it untouched");
        assertThatThrownBy(() -> TnefStructure.walk(tnef))
            .hasMessage("Malformed TNEF part: MAPI value declares 14680064 bytes, only 1 left");
    }

    @Test
    void tnefWithAnAttributeCutShortShouldBeRefusedByTheStructureWalk() {
        byte[] tnef = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x223E9F78) // TNEF signature
            .putShort((short) 0x0001) // key
            .put((byte) 0x02) // attachment level
            .putShort((short) 0x800F) // attAttachData
            .putShort((short) 0x0006) // byte type
            .putInt(14 * 1024 * 1024) // length
            .put((byte) 'a')
            .array();

        assertThatThrownBy(() -> TnefStructure.walk(tnef))
            .hasMessage("Malformed TNEF part: TNEF attribute declares 14680064 bytes, only 1 left");
    }

    @Test
    void structureWalkShouldCountLikePoi() throws Exception {
        HMEFMessage fixture = new HMEFMessage(new ByteArrayInputStream(tnefBytes));

        TnefStructure structure = TnefStructure.walk(tnefBytes);

        assertThat(structure.attachments()).isEqualTo(fixture.getAttachments().size());
        assertThat(structure.elements()).isEqualTo(fixture.getMessageAttributes().size()
            + fixture.getMessageMAPIAttributes().size()
            + fixture.getAttachments().stream()
                .mapToLong(attachment -> attachment.getAttributes().size() + attachment.getMAPIAttributes().size())
                .sum());
    }

    @Test
    void structureWalkShouldFollowNamedMultiValuedAndPaddedPropertiesLikePoi() throws Exception {
        byte[] name = "Name\0".getBytes(StandardCharsets.UTF_16LE); // 10 bytes, padded to 12
        byte[] mapiProperties = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(3) // property count
            // named property, with a custom name, multi-valued short: 2 values padded to 4 bytes each
            .putShort((short) (MAPI_MULTIVALUED_FLAG | MAPI_TYPE_SHORT))
            .putShort((short) 0x8001)
            .put(new byte[16]) // guid
            .putInt(1) // custom name
            .putInt(name.length)
            .put(name)
            .put(new byte[2]) // padding
            .putInt(2) // value count
            .putShort((short) 1).put(new byte[2])
            .putShort((short) 2).put(new byte[2])
            // named property based on a standard one, single long
            .putShort(MAPI_TYPE_LONG)
            .putShort((short) 0x8002)
            .put(new byte[16]) // guid
            .putInt(0) // standard property
            .putInt(0x0E08)
            .putInt(42)
            // unicode string of 3 bytes, padded to 4
            .putShort(MAPI_TYPE_UNICODE_STRING)
            .putShort((short) 0x3001)
            .putInt(1) // value count
            .putInt(3)
            .put(new byte[] {'a', 0, 0}).put((byte) 0)
            .array();
        byte[] tnef = new TnefBuilder()
            .mapiProperties(Arrays.copyOf(mapiProperties, 104))
            .build();

        HMEFMessage parsed = new HMEFMessage(new ByteArrayInputStream(tnef));
        TnefStructure structure = TnefStructure.walk(tnef);

        assertThat(parsed.getMessageMAPIAttributes()).hasSize(4);
        assertThat(structure.elements()).isEqualTo(1 + 4);
        assertThat(structure.attachments()).isZero();
    }

    @Test
    void attachmentPartShouldEncodeNonAsciiFilenames() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("Résumé été.docx"),
            new AttachmentName("Résumé été.docx").guessContentType(), "content".getBytes(StandardCharsets.US_ASCII)).toBodyPart();
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(part)
            .build();

        byte[] raw = asBytes(message);
        MimeBodyPart reparsed = (MimeBodyPart) ((MimeMultipart) reparse(message).getContent()).getBodyPart(0);

        assertThat(new String(raw, StandardCharsets.ISO_8859_1)).doesNotContain("Résumé");
        assertThat(reparsed.getFileName()).isEqualTo("Résumé été.docx");
        assertThat(new ContentType(reparsed.getContentType()).getBaseType())
            .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    @Test
    void attachmentsWithoutDataShouldNotPreventExtractionOfTheOthersAndOriginalShouldBeKept() throws Exception {
        // Embedded Outlook messages are stored without attAttachData: POI throws upon getContents()
        TnefBuilder tnef = new TnefBuilder()
            .attachment(new TnefFile("good.txt", "good content".getBytes(StandardCharsets.US_ASCII)))
            .attachmentWithoutData("embedded.msg");
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "good.txt");
        assertThat(attachments.get(0).content()).isEqualTo(tnef.build());
        assertThat(new String(attachments.get(1).content(), StandardCharsets.US_ASCII)).isEqualTo("good content");
    }

    @Test
    void tnefWithOnlyAttachmentsWithoutDataShouldBeLeftUntouched() throws Exception {
        TnefBuilder tnef = new TnefBuilder()
            .attachmentWithoutData("embedded.msg");
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void bigRtfFixtureShouldNotBeParseableWithPoiDefaultLimits() {
        byte[] tnef = new TnefBuilder()
            .bigUncompressedRtfBody()
            .build();
        int original = MAPIAttribute.getMaxRecordLength();
        try {
            MAPIAttribute.setMaxRecordLength(1_000_000);

            assertThatThrownBy(() -> new HMEFMessage(new ByteArrayInputStream(tnef)))
                .isInstanceOf(RuntimeException.class);
        } finally {
            MAPIAttribute.setMaxRecordLength(original);
        }
    }

    @Test
    void rtfBodyBiggerThanOneMegabyteShouldBeExtracted() throws Exception {
        TnefBuilder tnef = new TnefBuilder()
            .bigUncompressedRtfBody()
            .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII)));
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "small.txt");
        assertThat(attachments.getFirst().content()).isEqualTo(BIG_RTF);
    }

    @Test
    void rtfBodyBiggerThanOneMegabyteShouldNotPreventExtractionWhenRtfBodyIsDisabled() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("includeRtfBody", "false")
            .build());
        TnefBuilder tnef = new TnefBuilder()
            .bigUncompressedRtfBody()
            .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII)));
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("small.txt");
    }

    @Test
    void initShouldRaisePoiRecordLimitsToMaxTnefSize() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxTnefSize", "30M")
            .build());

        int expected = 30 * 1024 * 1024;
        assertThat(MAPIAttribute.getMaxRecordLength()).isGreaterThanOrEqualTo(expected);
        assertThat(TNEFAttribute.getMaxRecordLength()).isGreaterThanOrEqualTo(expected);
    }

    @Test
    void initShouldLowerCompressedRtfLimitsToTheSmallestMaxRtfSize() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxRtfSize", "2M")
            .build());
        new UnwrapTnef().init(FakeMailetConfig.builder()
            .setProperty("maxRtfSize", "3M")
            .build());

        int expected = 2 * 1024 * 1024;
        assertThat(MAPIRtfAttribute.getMaxRecordLength()).isEqualTo(expected);
        assertThat(CompressedRTF.getMaxRecordLength()).isEqualTo(expected);
    }

    @Test
    void initShouldLowerCompressedRtfLimitsByDefault() {
        // setUp initialized the mailet with its default maxRtfSize
        int expected = 16 * 1024 * 1024;
        assertThat(MAPIRtfAttribute.getMaxRecordLength()).isEqualTo(expected);
        assertThat(CompressedRTF.getMaxRecordLength()).isEqualTo(expected);
    }

    @Test
    void compressedRtfLargerThanMaxRtfSizeShouldBeLeftUntouched() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxRtfSize", "1M")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .bigUncompressedRtfBody()
                    .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII))))));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        // POI refuses to decompress the RTF property: not a corrupted TNEF part, no warning
        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertCompressedRtfRefusalLoggedWithoutWarning();
    }

    @Test
    void rtfBodyOfSeveralMegabytesShouldBeExtractedByDefault() throws Exception {
        // RTF stores inline pictures hex encoded: a 3 MB picture yields a 6 MB rich text body
        byte[] rtf = new byte[6 * 1024 * 1024];
        java.util.Arrays.fill(rtf, (byte) 'a');
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .rtfBody(TnefBuilder.CompressedRtf.uncompressed(rtf)))));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .singleElement()
            .satisfies(part -> assertThat(part.filename()).isEqualTo("message.rtf"))
            .satisfies(part -> assertThat(part.content()).hasSize(rtf.length));
    }

    @Test
    void poiShouldBoundLzfuOutputToTheDeclaredSize() {
        // Pins Apache POI 6 behaviour: back-references expanding far beyond the declared size are refused
        TnefBuilder.CompressedRtf rtf = TnefBuilder.CompressedRtf.expandingLzfu(16);

        assertThatThrownBy(() -> new CompressedRTF().decompress(new ByteArrayInputStream(rtf.bytes())))
            .isInstanceOf(RecordFormatException.class);
    }

    @Test
    void lzfuExpandingBeyondItsDeclaredSizeShouldBeLeftUntouched() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .rtfBody(TnefBuilder.CompressedRtf.expandingLzfu(16))
                    .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII))))));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertCompressedRtfRefusalLoggedWithoutWarning();
    }

    @Test
    void hugeDeclaredLzfuSizeShouldBeLeftUntouched() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .rtfBody(TnefBuilder.CompressedRtf.lzfu(Integer.MAX_VALUE))
                    .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII))))));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertCompressedRtfRefusalLoggedWithoutWarning();
    }

    @Test
    void mailWhoseNonTnefContentExceedsMaxOutputSizeShouldBeLeftUntouchedWithoutCopyNorParsing() throws Exception {
        AtomicInteger copies = new AtomicInteger();
        UnwrapTnef countingMailet = new UnwrapTnef() {
            @Override
            MimeMessage copyOf(MimeMessage original) throws MessagingException {
                copies.incrementAndGet();
                return super.copyOf(original);
            }
        };
        countingMailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", "20K")
            .build());
        // Parsing this TNEF part would fail and log a warning
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("x".repeat(50_000)),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("this is not a TNEF stream".getBytes(StandardCharsets.US_ASCII))
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        countingMailet.service(mail);

        assertThat(copies).hasValue(0);
        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.startsWith("Unwrapping TNEF attachment(s) of mail mail would generate a message of at least"));
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void compressedRtfPropertiesDeclaringMoreThanMaxRtfSizeInTotalShouldBeLeftUntouchedWithoutParsing() throws Exception {
        // Each property is within the POI per property limit, not their total
        int nineMegabytes = 9 * 1024 * 1024;
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .rtfBody(TnefBuilder.CompressedRtf.lzfu(nineMegabytes))
                    .rtfBody(TnefBuilder.CompressedRtf.lzfu(nineMegabytes))
                    .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII))))));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("TNEF part of mail mail declares 18874368 bytes of compressed RTF (more than 16777216), leaving it untouched");
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void declaredRtfSizeShouldAccountForTheRtfBodyOfTheFixture() throws Exception {
        int rtfBodyLength = new HMEFMessage(new ByteArrayInputStream(tnefBytes)).getBody().length();

        assertThat(new CompressedRtfHeaders(tnefBytes).declaredSize()).isEqualTo(rtfBodyLength);
    }

    @Test
    void mailLargerThanMaxOutputSizeOnceUnwrappedShouldBeLeftUntouched() throws Exception {
        long unwrappedSize = unwrappedSizeWithDefaultConfiguration();
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize - 1024))
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.startsWith("Unwrapping TNEF attachment(s) of mail mail would generate a message of at least"));
    }

    @Test
    void mailSmallerThanMaxOutputSizeOnceUnwrappedShouldBeUnwrapped() throws Exception {
        long unwrappedSize = unwrappedSizeWithDefaultConfiguration();
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize + 10 * 1024))
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void keptOriginalTnefPartShouldCountInTheOutputSize() throws Exception {
        long unwrappedSize = unwrappedSizeWithDefaultConfiguration();
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize + 10 * 1024))
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void outputLargerThanItsEstimateAndThanMaxOutputSizeShouldBeLeftUntouched() throws Exception {
        // The kept quoted-printable TNEF message content gets re-encoded as base64, which the estimate does not count
        long unwrappedSize = unwrappedSize(keptQuotedPrintableSinglePartTnefMail(), "20M");
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize - 1024))
            .build());
        Mail mail = keptQuotedPrintableSinglePartTnefMail();
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.startsWith("Unwrapping TNEF attachment(s) of mail mail would generate a message of at least"));
    }

    @Test
    void outputJustSmallerThanMaxOutputSizeShouldBeUnwrapped() throws Exception {
        long unwrappedSize = unwrappedSize(keptQuotedPrintableSinglePartTnefMail(), "20M");
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize + 1024))
            .build());
        Mail mail = keptQuotedPrintableSinglePartTnefMail();

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void manySmallAttachmentsFittingMaxOutputSizeShouldBeExtracted() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", "30K")
            .build());
        TnefBuilder tnef = new TnefBuilder();
        for (int i = 1; i <= 100; i++) {
            tnef.attachment(new TnefFile("f" + i + ".txt", new byte[] {'a'}));
        }
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage()))).hasSize(100);
        assertThat(asBytes(mail.getMessage()).length).isLessThanOrEqualTo(30 * 1024);
    }

    @Test
    void preambleOfAnAlternativeDroppedByUnwrappingShouldNotCountInTheOutputSize() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", "20K")
            .build());
        byte[] smallTnef = new TnefBuilder()
            .attachment(new TnefFile("small.txt", "small".getBytes(StandardCharsets.US_ASCII)))
            .build();
        String raw = "MIME-Version: 1.0\r\n"
            + "Subject: preamble\r\n"
            + "Content-Type: multipart/alternative; boundary=\"alt\"\r\n\r\n"
            + ("x".repeat(78) + "\r\n").repeat(320) // 25 KiB preamble
            + "--alt\r\n"
            + "Content-Type: application/ms-tnef\r\n"
            + "Content-Disposition: attachment; filename=\"winmail.dat\"\r\n"
            + "Content-Transfer-Encoding: base64\r\n\r\n"
            + Base64.getMimeEncoder().encodeToString(smallTnef) + "\r\n"
            + "--alt--\r\n";
        Mail mail = mailOf(new MimeMessage(SESSION, new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII))));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("small.txt");
    }

    @Test
    void outputSizeBudgetShouldStopParsingFurtherTnefPartsOnceExceeded() throws Exception {
        long unwrappedSize = unwrappedSizeWithDefaultConfiguration();
        mailet.init(FakeMailetConfig.builder()
            .setProperty("maxOutputSize", String.valueOf(unwrappedSize * 3 / 2))
            .build());
        // Parsing the last TNEF part would fail and log a warning
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(),
                tnefPart(),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("this is not a TNEF stream".getBytes(StandardCharsets.US_ASCII))
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment")));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .anyMatch(message -> message.startsWith("Unwrapping TNEF attachment(s) of mail mail would generate a message of at least"));
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void failureWhileApplyingModificationsShouldLeaveTheMessageUntouched() throws Exception {
        UnwrapTnef failingMailet = new UnwrapTnef() {
            private int appliedActions = 0;

            @Override
            void apply(Action action) throws MessagingException {
                appliedActions++;
                if (appliedActions == 2) {
                    throw new MessagingException("Simulated failure");
                }
                super.apply(action);
            }
        };
        failingMailet.init(FakeMailetConfig.builder().build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(),
                tnefPart()));
        MimeMessage original = mail.getMessage();
        byte[] before = asBytes(original);

        failingMailet.service(mail);

        assertThat(mail.getMessage()).isSameAs(original);
        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        // A parsed message is written from its raw bytes until saved: check its in-memory MIME tree as well
        MimeMultipart root = (MimeMultipart) original.getContent();
        assertThat(root.getCount()).isEqualTo(3);
        assertThat(root.getBodyPart(1).isMimeType("application/ms-tnef")).isTrue();
        assertThat(root.getBodyPart(2).isMimeType("application/ms-tnef")).isTrue();
        // The failure happened while applying the second modification, not before
        assertThat(logs.list)
            .filteredOn(event -> event.getLevel() == Level.WARN)
            .singleElement()
            .satisfies(event -> assertThat(event.getThrowableProxy().getMessage()).isEqualTo("Simulated failure"));
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Failed to unwrap TNEF attachment(s) of mail mail, leaving it untouched");
    }

    @Test
    void unwrappingShouldKeepTheMessageId() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .addHeader("Message-ID", "<tnef-test@example.com>")
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.getMessageID()).isEqualTo("<tnef-test@example.com>");
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .contains("quick.doc");
    }

    @Test
    void initShouldNotLowerPoiRecordLimits() throws Exception {
        int original = MAPIAttribute.getMaxRecordLength();
        try {
            MAPIAttribute.setMaxRecordLength(100_000_000);

            mailet.init(FakeMailetConfig.builder()
                .setProperty("maxTnefSize", "1M")
                .build());

            assertThat(MAPIAttribute.getMaxRecordLength()).isEqualTo(100_000_000);
        } finally {
            MAPIAttribute.setMaxRecordLength(original);
        }
    }

    @Test
    void pgpEncryptedMessageShouldBeLeftUntouched() throws Exception {
        MimeMultipart encrypted = MimeMessageBuilder.multipartBuilder()
            .subType("encrypted")
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data("Version: 1")
                .type("application/pgp-encrypted"))
            .addBody(tnefPart())
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(encrypted));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(mail.getMessage().isMimeType("multipart/encrypted")).isTrue();
        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void messageMixingASignedPartAndATnefPartShouldBeLeftUntouched() throws Exception {
        MimeMultipart signed = MimeMessageBuilder.multipartBuilder()
            .subType("signed")
            .addBody(textPart("Signed content"))
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data("signature".getBytes(StandardCharsets.US_ASCII))
                .type("application/pkcs7-signature")
                .filename("smime.p7s"))
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                MimeMessageBuilder.bodyPartBuilder().data(signed),
                tnefPart()));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void singlePartTnefMessageShouldKeepOriginalWhenConfigured() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .build());
        MimeMessage original = new MimeMessage(SESSION);
        original.setContent(tnefBytes, "application/ms-tnef");
        original.setHeader("Content-Transfer-Encoding", "base64");
        original.setFileName("winmail.dat");
        original.saveChanges();
        Mail mail = mailOf(original);

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
        assertThat(attachments.getFirst().contentType()).isEqualTo("application/ms-tnef");
        assertThat(attachments.getFirst().content()).isEqualTo(tnefBytes);
    }

    @Test
    void headerInjectionInTnefFilenameShouldBeNeutralized() throws Exception {
        TnefBuilder tnef = new TnefBuilder()
            .attachment(new TnefFile("evil.txt\r\nBcc: x@y.com", "evil".getBytes(StandardCharsets.US_ASCII)));
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeBodyPart attachment = (MimeBodyPart) ((MimeMultipart) message.getContent()).getBodyPart(1);
        assertThat(attachment.getFileName()).isEqualTo("evil.txtBcc: x@y.com");
        assertThat(attachment.getHeader("Content-Disposition")).hasSize(1);
        assertThat(attachment.getHeader("Bcc")).isNull();
        assertThat(message.getHeader("Bcc")).isNull();
        assertThat(new String(asBytes(message), StandardCharsets.US_ASCII).lines())
            .noneMatch(line -> line.startsWith("Bcc:"));
    }

    @Test
    void attachmentPartShouldNotLetContentTypeCarryLineBreaks() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("file.txt"), "text/plain\r\nBcc: x@y.com",
            "content".getBytes(StandardCharsets.US_ASCII)).toBodyPart();
        MimeMessage message = reparse(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(part)
            .build());

        MimeBodyPart reparsed = (MimeBodyPart) ((MimeMultipart) message.getContent()).getBodyPart(0);
        assertThat(new ContentType(reparsed.getContentType()).getBaseType()).isEqualTo("application/octet-stream");
        assertThat(reparsed.getHeader("Bcc")).isNull();
    }

    @Test
    void attachmentPartShouldFallbackToAGeneratedNameWhenFilenameIsOnlyControlCharacters() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("\r\n\t"), "text/plain",
            "content".getBytes(StandardCharsets.US_ASCII)).toBodyPart();

        assertThat(part.getFileName()).isEqualTo("attachment");
    }

    @Test
    void tnefPartFollowedBySignedPartShouldBeLeftUntouched() throws Exception {
        MimeMultipart signed = MimeMessageBuilder.multipartBuilder()
            .subType("signed")
            .addBody(textPart("Signed content"))
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data("signature".getBytes(StandardCharsets.US_ASCII))
                .type("application/pkcs7-signature")
                .filename("smime.p7s"))
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(),
                MimeMessageBuilder.bodyPartBuilder().data(signed)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void tnefNestedAtMaximumMimeDepthShouldBeUnwrapped() throws Exception {
        Mail mail = nestedTnefMail(TnefScanner.MAX_MIME_DEPTH);

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void tnefNestedDeeperThanMaximumMimeDepthShouldBeLeftUntouched() throws Exception {
        Mail mail = nestedTnefMail(TnefScanner.MAX_MIME_DEPTH + 1);
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
    }

    @Test
    void veryDeeplyNestedMailShouldBeLeftUntouchedWithoutWalkingItEntirely() throws Exception {
        Mail mail = nestedTnefMail(10_000);
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        // Without depth limit, jakarta.mail ends up wrapping a StackOverflowError (after several seconds) into an
        // exception the mailet catches: the mail is untouched in both cases, hence the assertion on the logs.
        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Mail mail has a MIME structure deeper than 16 levels, leaving it untouched");
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void tnefPartShouldNotBeParsedWhenASignedPartFollows() throws Exception {
        MimeMultipart signed = MimeMessageBuilder.multipartBuilder()
            .subType("signed")
            .addBody(textPart("Signed content"))
            .addBody(MimeMessageBuilder.bodyPartBuilder()
                .data("signature".getBytes(StandardCharsets.US_ASCII))
                .type("application/pkcs7-signature")
                .filename("smime.p7s"))
            .build();
        // Parsing this TNEF part would fail and log a warning
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("this is not a TNEF stream".getBytes(StandardCharsets.US_ASCII))
                    .type("application/ms-tnef")
                    .filename("winmail.dat")
                    .disposition("attachment"),
                MimeMessageBuilder.bodyPartBuilder().data(signed)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Mail mail contains a signed or encrypted part, leaving it untouched");
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    @Test
    void tooDeepSiblingBranchShouldLeaveTheWholeMailUntouched() throws Exception {
        MimeMultipart deepBranch = MimeMessageBuilder.multipartBuilder()
            .addBody(textPart("Deep"))
            .build();
        for (int level = 1; level < TnefScanner.MAX_MIME_DEPTH + 1; level++) {
            deepBranch = MimeMessageBuilder.multipartBuilder()
                .addBody(MimeMessageBuilder.bodyPartBuilder().data(deepBranch))
                .build();
        }
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(),
                MimeMessageBuilder.bodyPartBuilder().data(deepBranch)));
        byte[] before = asBytes(mail.getMessage());

        mailet.service(mail);

        assertThat(asBytes(mail.getMessage())).isEqualTo(before);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getFormattedMessage)
            .contains("Mail mail has a MIME structure deeper than 16 levels, leaving it untouched");
    }

    @Test
    void injectionInTheDecodedFilenameOfAKeptSinglePartTnefMessageShouldBeNeutralized() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .build());
        String raw = "MIME-Version: 1.0\r\n"
            + "Subject: single part\r\n"
            + "Content-Type: application/ms-tnef\r\n"
            + "Content-Disposition: attachment; filename*=utf-8''evil.txt%0D%0ABcc%3A%20x%40y.com\r\n"
            + "Content-Transfer-Encoding: base64\r\n\r\n"
            + Base64.getMimeEncoder().encodeToString(tnefBytes) + "\r\n";
        Mail mail = mailOf(new MimeMessage(SESSION, new ByteArrayInputStream(raw.getBytes(StandardCharsets.US_ASCII))));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeBodyPart original = (MimeBodyPart) ((MimeMultipart) message.getContent()).getBodyPart(0);
        assertThat(original.getFileName()).isEqualTo("evil.txtBcc: x@y.com");
        assertThat(original.getHeader("Content-Disposition")).hasSize(1);
        assertThat(original.getHeader("Bcc")).isNull();
        assertThat(message.getHeader("Bcc")).isNull();
        assertThat(new String(asBytes(message), StandardCharsets.US_ASCII).lines())
            .noneMatch(line -> line.startsWith("Bcc:"));
    }

    @Test
    void nonAsciiFilenameWithLineBreaksAndBidiOverrideShouldBeSanitizedAndRfc2231Encoded() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("été\r\nBcc: x@y.com‮xcod.exe"), "text/plain",
            "content".getBytes(StandardCharsets.US_ASCII)).toBodyPart();
        MimeMessage message = reparse(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(part)
            .build());

        MimeBodyPart reparsed = (MimeBodyPart) ((MimeMultipart) message.getContent()).getBodyPart(0);
        assertThat(reparsed.getFileName()).isEqualTo("étéBcc: x@y.comxcod.exe");
        assertThat(reparsed.getHeader("Content-Disposition")).hasSize(1);
        assertThat(reparsed.getHeader("Bcc")).isNull();
        assertThat(new String(asBytes(message), StandardCharsets.ISO_8859_1).lines())
            .noneMatch(line -> line.startsWith("Bcc:"))
            .anyMatch(line -> line.contains("filename*=") && line.contains("UTF-8''"));
    }

    @Test
    void tnefInRootAlternativeShouldBeAttachedNextToTheAlternative() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(textAndHtmlAlternatives()
                .addBody(tnefPart())
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(7);
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(((MimeMultipart) root.getBodyPart(0).getContent()).getCount()).isEqualTo(2);
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void tnefInAlternativeNestedInMixedShouldBeAttachedInTheEnclosingMixed() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                MimeMessageBuilder.bodyPartBuilder().data(textAndHtmlAlternatives()
                    .addBody(tnefPart())
                    .build()),
                MimeMessageBuilder.bodyPartBuilder()
                    .data("%PDF-1.4".getBytes(StandardCharsets.US_ASCII))
                    .type("application/pdf")
                    .filename("report.pdf")
                    .disposition("attachment")));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(8);
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(((MimeMultipart) root.getBodyPart(0).getContent()).getCount()).isEqualTo(2);
        for (int i = 1; i < root.getCount(); i++) {
            assertThat(root.getBodyPart(i).isMimeType("multipart/*")).isFalse();
        }
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml", "report.pdf");
    }

    @Test
    void originalTnefPartKeptFromAnAlternativeShouldBeAttachedNextToTheAlternative() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(textAndHtmlAlternatives()
                .addBody(tnefPart())
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(((MimeMultipart) root.getBodyPart(0).getContent()).getCount()).isEqualTo(2);
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void rootAlternativeLeftEmptyShouldBeDropped() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(MimeMessageBuilder.multipartBuilder()
                .subType("alternative")
                .addBody(tnefPart())
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(6);
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void nestedAlternativeLeftEmptyShouldBeDropped() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                MimeMessageBuilder.bodyPartBuilder().data(MimeMessageBuilder.multipartBuilder()
                    .subType("alternative")
                    .addBody(tnefPart())
                    .build())));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(7);
        for (int i = 0; i < root.getCount(); i++) {
            assertThat(root.getBodyPart(i).isMimeType("multipart/*")).isFalse();
        }
        assertThat(textContents(message)).containsExactly("Hello");
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void tnefInAlternativeNestedInAlternativeShouldBeAttachedNextToTheOutermostAlternative() throws Exception {
        // Outlook layout: alternative{ text, alternative{ html, winmail.dat } }
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(MimeMessageBuilder.multipartBuilder()
                .subType("alternative")
                .addBody(textPart("Plain"))
                .addBody(MimeMessageBuilder.bodyPartBuilder().data(MimeMessageBuilder.multipartBuilder()
                    .subType("alternative")
                    .addBody(MimeMessageBuilder.bodyPartBuilder().data("<p>Html</p>").type("text/html; charset=UTF-8"))
                    .addBody(tnefPart())
                    .build()))
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(7);
        MimeMultipart outerAlternative = (MimeMultipart) root.getBodyPart(0).getContent();
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(outerAlternative.getCount()).isEqualTo(2);
        MimeMultipart innerAlternative = (MimeMultipart) outerAlternative.getBodyPart(1).getContent();
        assertThat(innerAlternative.getCount()).isEqualTo(1);
        assertThat(innerAlternative.getBodyPart(0).isMimeType("text/html")).isTrue();
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void tnefInMixedNestedInAlternativeShouldBeAttachedNextToTheAlternative() throws Exception {
        // alternative{ mixed{ text, winmail.dat }, html }: files in the mixed would be hidden when html is displayed
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(plainWithTnefOrHtmlAlternatives()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        assertTnefMovedOutOfPlainWithTnefOrHtmlAlternatives((MimeMultipart) message.getContent());
    }

    @Test
    void tnefInMixedNestedInAlternativeNestedInMixedShouldBeAttachedInTheOuterMixed() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(MimeMessageBuilder.bodyPartBuilder().data(plainWithTnefOrHtmlAlternatives())));

        mailet.service(mail);

        assertTnefMovedOutOfPlainWithTnefOrHtmlAlternatives((MimeMultipart) reparse(mail.getMessage()).getContent());
    }

    @Test
    void innerAlternativeLeftEmptyShouldBeDroppedFromTheOuterAlternative() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(MimeMessageBuilder.multipartBuilder()
                .subType("alternative")
                .addBody(textPart("Plain"))
                .addBody(MimeMessageBuilder.bodyPartBuilder().data(MimeMessageBuilder.multipartBuilder()
                    .subType("alternative")
                    .addBody(tnefPart())
                    .build()))
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(7);
        MimeMultipart alternative = (MimeMultipart) root.getBodyPart(0).getContent();
        assertThat(alternative.getCount()).isEqualTo(1);
        assertThat(alternative.getBodyPart(0).getContent()).isEqualTo("Plain");
    }

    @Test
    void tnefInRelatedNestedInAlternativeShouldBeAttachedNextToTheAlternative() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setContent(MimeMessageBuilder.multipartBuilder()
                .subType("alternative")
                .addBody(textPart("Plain"))
                .addBody(MimeMessageBuilder.bodyPartBuilder().data(MimeMessageBuilder.multipartBuilder()
                    .subType("related")
                    .addBody(MimeMessageBuilder.bodyPartBuilder().data("<p>Html</p>").type("text/html; charset=UTF-8"))
                    .addBody(tnefPart())
                    .build()))
                .build()));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(message.isMimeType("multipart/mixed")).isTrue();
        assertThat(root.getCount()).isEqualTo(7);
        MimeMultipart alternative = (MimeMultipart) root.getBodyPart(0).getContent();
        assertThat(alternative.getBodyPart(1).isMimeType("multipart/related")).isTrue();
        assertThat(((MimeMultipart) alternative.getBodyPart(1).getContent()).getCount()).isEqualTo(1);
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    @Test
    void tnefInAlternativeAndSiblingTnefInTheSameMixedShouldBothBeUnwrapped() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                MimeMessageBuilder.bodyPartBuilder().data(textAndHtmlAlternatives()
                    .addBody(tnefPart())
                    .build()),
                tnefPart(new TnefBuilder()
                    .attachment(new TnefFile("second.txt", "second".getBytes(StandardCharsets.US_ASCII))))));

        mailet.service(mail);

        MimeMessage message = reparse(mail.getMessage());
        MimeMultipart root = (MimeMultipart) message.getContent();
        assertThat(root.getCount()).isEqualTo(8);
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        assertThat(((MimeMultipart) root.getBodyPart(0).getContent()).getCount()).isEqualTo(2);
        assertThat(attachments(message))
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml", "second.txt");
    }

    @Test
    void contentTypeShouldBeGuessedFromTheSanitizedFilename() throws Exception {
        // POI strips a single trailing NUL from the attachment title
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .attachment(new TnefFile("report.pdf\0", "%PDF-1.4".getBytes(StandardCharsets.US_ASCII))))));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename, ExtractedPart::contentType)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("report.pdf", "application/pdf"));
    }

    @Test
    void controlCharactersOnlyFilenameShouldGetAGeneratedIndexedName() throws Exception {
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(new TnefBuilder()
                    .attachment(new TnefFile("first.txt", "first".getBytes(StandardCharsets.US_ASCII)))
                    .attachment(new TnefFile("\u007F\u007F", "second".getBytes(StandardCharsets.US_ASCII))))));

        mailet.service(mail);

        assertThat(attachments(reparse(mail.getMessage())))
            .extracting(ExtractedPart::filename)
            .containsExactly("first.txt", "attachment-2");
    }

    @Test
    void extractedEmlFileShouldNotBeABase64EncodedMessageRfc822() throws Exception {
        TnefBuilder tnef = new TnefBuilder()
            .attachment(new TnefFile("forwarded.eml", "Subject: hi\r\n\r\nbody\r\n".getBytes(StandardCharsets.US_ASCII)));
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        MimeBodyPart extracted = (MimeBodyPart) ((MimeMultipart) reparse(mail.getMessage()).getContent()).getBodyPart(1);
        assertThat(extracted.getFileName()).isEqualTo("forwarded.eml");
        assertThat(new ContentType(extracted.getContentType()).getBaseType()).isEqualTo("application/octet-stream");
        assertThat(extracted.getEncoding()).isEqualTo("base64");
        try (InputStream inputStream = extracted.getInputStream()) {
            assertThat(new String(inputStream.readAllBytes(), StandardCharsets.US_ASCII)).isEqualTo("Subject: hi\r\n\r\nbody\r\n");
        }
    }

    @Test
    void attachmentPartShouldNotUseMessageContentTypes() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("mail.eml"), new AttachmentName("mail.eml").guessContentType(),
            "Subject: hi\r\n\r\nbody\r\n".getBytes(StandardCharsets.US_ASCII)).toBodyPart();

        assertThat(new ContentType(part.getContentType()).getBaseType()).isEqualTo("application/octet-stream");
    }

    @Nested
    class ContentTypeGuessing {
        @Test
        void shouldGuessOfficeTypes() {
            assertThat(new AttachmentName("report.DOCX").guessContentType())
                .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        }

        @Test
        void shouldFallbackToOctetStreamForUnknownExtension() {
            assertThat(new AttachmentName("file.unknownext").guessContentType()).isEqualTo("application/octet-stream");
        }

        @Test
        void shouldFallbackToOctetStreamWithoutExtension() {
            assertThat(new AttachmentName("README").guessContentType()).isEqualTo("application/octet-stream");
        }
    }

    @Nested
    class Configuration {
        @Test
        void initShouldRejectInvalidMaxTnefSize() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxTnefSize", "invalid")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }

        @Test
        void initShouldRejectZeroMaxTnefSize() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxTnefSize", "0")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }

        @Test
        void initShouldRejectInvalidMaxRtfSize() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxRtfSize", "invalid")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }

        @Test
        void initShouldRejectZeroMaxOutputSize() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxOutputSize", "0")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }

        @Test
        void initShouldRejectInvalidMaxAttachments() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxAttachments", "many")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }

        @Test
        void initShouldRejectNegativeMaxAttachments() {
            assertThatThrownBy(() -> new UnwrapTnef().init(FakeMailetConfig.builder()
                    .setProperty("maxAttachments", "-1")
                    .build()))
                .isInstanceOf(MessagingException.class);
        }
    }

    /**
     * alternative{ mixed{ text, winmail.dat }, html }
     */
    private static MimeMultipart plainWithTnefOrHtmlAlternatives() throws MessagingException, IOException {
        return MimeMessageBuilder.multipartBuilder()
            .subType("alternative")
            .addBody(MimeMessageBuilder.bodyPartBuilder().data(MimeMessageBuilder.multipartBuilder()
                .subType("mixed")
                .addBody(textPart("Plain"))
                .addBody(tnefPart())
                .build()))
            .addBody(MimeMessageBuilder.bodyPartBuilder().data("<p>Html</p>").type("text/html; charset=UTF-8"))
            .build();
    }

    /**
     * mixed{ alternative{ mixed{ text }, html }, extracted files... }
     */
    private static void assertTnefMovedOutOfPlainWithTnefOrHtmlAlternatives(MimeMultipart root) throws Exception {
        assertThat(root.getCount()).isEqualTo(7);
        assertThat(root.getBodyPart(0).isMimeType("multipart/alternative")).isTrue();
        MimeMultipart alternative = (MimeMultipart) root.getBodyPart(0).getContent();
        assertThat(alternative.getCount()).isEqualTo(2);
        MimeMultipart plainBranch = (MimeMultipart) alternative.getBodyPart(0).getContent();
        assertThat(plainBranch.getCount()).isEqualTo(1);
        assertThat(plainBranch.getBodyPart(0).getContent()).isEqualTo("Plain");
        assertThat(alternative.getBodyPart(1).isMimeType("text/html")).isTrue();
        List<String> rootAttachments = new ArrayList<>();
        for (int i = 1; i < root.getCount(); i++) {
            assertThat(root.getBodyPart(i).getDisposition()).isEqualTo(Part.ATTACHMENT);
            rootAttachments.add(root.getBodyPart(i).getFileName());
        }
        assertThat(rootAttachments)
            .containsExactly("message.rtf", "quick.doc", "quick.html", "quick.pdf", "quick.txt", "quick.xml");
    }

    private static MimeMessageBuilder.MultipartBuilder textAndHtmlAlternatives() throws MessagingException, IOException {
        return MimeMessageBuilder.multipartBuilder()
            .subType("alternative")
            .addBody(textPart("Plain"))
            .addBody(MimeMessageBuilder.bodyPartBuilder().data("<p>Html</p>").type("text/html; charset=UTF-8"));
    }

    static MimeMessageBuilder.BodyPartBuilder textPart(String text) {
        return MimeMessageBuilder.bodyPartBuilder()
            .data(text)
            .type("text/plain; charset=UTF-8");
    }

    private static final short MAPI_TYPE_SHORT = 0x0002;
    private static final short MAPI_TYPE_LONG = 0x0003;
    private static final short MAPI_TYPE_UNICODE_STRING = 0x001F;
    private static final short MAPI_TYPE_BINARY = 0x0102;
    private static final int MAPI_MULTIVALUED_FLAG = 0x1000;

    /**
     * Writes TNEF streams following the [MS-OXTNEF] layout: signature, key, then attributes made of
     * level (1 byte), id (2 bytes), type (2 bytes), length (4 bytes), data and checksum (2 bytes).
     */
    static class TnefBuilder {
        private static final int LEVEL_MESSAGE = 0x01;
        private static final int LEVEL_ATTACHMENT = 0x02;
        private static final int TYPE_STRING = 0x0001;
        private static final int TYPE_BYTE = 0x0006;
        private static final TnefAttributeId MAPI_PROPERTIES = new TnefAttributeId(LEVEL_MESSAGE, 0x9003, TYPE_BYTE);
        private static final TnefAttributeId ATTACH_RENDER_DATA = new TnefAttributeId(LEVEL_ATTACHMENT, 0x9002, TYPE_BYTE);
        private static final TnefAttributeId ATTACH_TITLE = new TnefAttributeId(LEVEL_ATTACHMENT, 0x8010, TYPE_STRING);
        private static final TnefAttributeId ATTACH_DATA = new TnefAttributeId(LEVEL_ATTACHMENT, 0x800F, TYPE_BYTE);
        private static final TnefAttributeId ATTACHMENT = new TnefAttributeId(LEVEL_ATTACHMENT, 0x9005, TYPE_BYTE);
        private static final short MAPI_ID_RTF_COMPRESSED = 0x1009;
        private static final short MAPI_ID_ATTACH_LONG_FILENAME = 0x3707;
        private static final int UNCOMPRESSED_RTF_SIGNATURE = 0x414C454D; // "MELA"
        private static final int COMPRESSED_RTF_SIGNATURE = 0x75465A4C; // "LZFu"

        record TnefAttributeId(int level, int id, int type) {
        }

        /**
         * Compressed RTF property: the content is not decompressed by the builder, only the header matters.
         */
        record CompressedRtf(int signature, int declaredSize, byte[] content) {
            static CompressedRtf lzfu(int declaredSize) {
                return new CompressedRtf(COMPRESSED_RTF_SIGNATURE, declaredSize, new byte[16]);
            }

            static CompressedRtf uncompressed(byte[] rtf) {
                return new CompressedRtf(UNCOMPRESSED_RTF_SIGNATURE, rtf.length, rtf);
            }

            /**
             * LZFu content made of back-references (17 bytes each) to the preloaded dictionary: 360 KB expanding to
             * more than 5 MB.
             */
            static CompressedRtf expandingLzfu(int declaredSize) {
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                for (int group = 0; group < 40_000; group++) {
                    content.write(0xFF); // the 8 following tokens are references
                    for (int reference = 0; reference < 8; reference++) {
                        content.write(0x00); // offset 0 (12 bits), then length 15 + 2 (4 bits)
                        content.write(0x0F);
                    }
                }
                return new CompressedRtf(COMPRESSED_RTF_SIGNATURE, declaredSize, content.toByteArray());
            }

            /**
             * Compressed RTF header, then content.
             */
            byte[] bytes() {
                return ByteBuffer.allocate(16 + content.length).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(content.length + 12) // size of what follows this field
                    .putInt(declaredSize)
                    .putInt(signature)
                    .putInt(0) // CRC, not checked by POI
                    .put(content)
                    .array();
            }
        }

        private final ByteArrayOutputStream messageAttributes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream attachmentAttributes = new ByteArrayOutputStream();

        TnefBuilder bigUncompressedRtfBody() {
            return rtfBody(CompressedRtf.uncompressed(BIG_RTF));
        }

        TnefBuilder rtfBody(CompressedRtf rtf) {
            byte[] value = rtf.bytes();
            int padding = (4 - value.length % 4) % 4;
            byte[] mapiProperties = ByteBuffer.allocate(16 + value.length + padding).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1) // property count
                .putShort(MAPI_TYPE_BINARY)
                .putShort(MAPI_ID_RTF_COMPRESSED)
                .putInt(1) // value count
                .putInt(value.length)
                .put(value)
                .array(); // trailing padding bytes are already zeroed

            writeAttribute(messageAttributes, MAPI_PROPERTIES, mapiProperties);
            return this;
        }

        TnefBuilder mapiProperties(byte[] mapiProperties) {
            writeAttribute(messageAttributes, MAPI_PROPERTIES, mapiProperties);
            return this;
        }

        TnefBuilder attachment(TnefFile file) {
            attachmentWithoutData(file.filename());
            writeAttribute(attachmentAttributes, ATTACH_DATA, file.content());
            return this;
        }

        TnefBuilder attachmentWithLongFilename(String longFilename, TnefFile file) {
            attachment(file);
            byte[] value = (longFilename + "\0").getBytes(StandardCharsets.UTF_16LE);
            int padding = (4 - value.length % 4) % 4;
            writeAttribute(attachmentAttributes, ATTACHMENT, ByteBuffer.allocate(16 + value.length + padding).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(1) // property count
                .putShort(MAPI_TYPE_UNICODE_STRING)
                .putShort(MAPI_ID_ATTACH_LONG_FILENAME)
                .putInt(1) // value count
                .putInt(value.length)
                .put(value)
                .array());
            return this;
        }

        TnefBuilder attachmentWithoutFilename(byte[] content) {
            writeAttribute(attachmentAttributes, ATTACH_RENDER_DATA, new byte[14]);
            writeAttribute(attachmentAttributes, ATTACH_DATA, content);
            return this;
        }

        TnefBuilder attachmentWithoutData(String filename) {
            writeAttribute(attachmentAttributes, ATTACH_RENDER_DATA, new byte[14]);
            writeAttribute(attachmentAttributes, ATTACH_TITLE, (filename + "\0").getBytes(StandardCharsets.US_ASCII));
            return this;
        }

        byte[] build() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.writeBytes(ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x223E9F78) // TNEF signature
                .putShort((short) 0x0001) // key
                .array());
            out.writeBytes(messageAttributes.toByteArray());
            out.writeBytes(attachmentAttributes.toByteArray());
            return out.toByteArray();
        }

        private static void writeAttribute(ByteArrayOutputStream out, TnefAttributeId attributeId, byte[] data) {
            int checksum = 0;
            for (byte b : data) {
                checksum += b & 0xFF;
            }
            out.writeBytes(ByteBuffer.allocate(11 + data.length).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) attributeId.level())
                .putShort((short) attributeId.id())
                .putShort((short) attributeId.type())
                .putInt(data.length)
                .put(data)
                .putShort((short) checksum)
                .array());
        }
    }

    private static byte[] bigRtf() {
        StringBuilder rtf = new StringBuilder("{\\rtf1\\ansi ");
        while (rtf.length() < BIG_RTF_SIZE) {
            rtf.append("The quick brown fox jumps over the lazy dog. ");
        }
        return rtf.append('}').toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static MimeMessageBuilder.BodyPartBuilder tnefPart() {
        return winmailDatPart().data(tnefBytes);
    }

    private static MimeMessageBuilder.BodyPartBuilder tnefPart(TnefBuilder tnef) {
        return winmailDatPart().data(tnef.build());
    }

    static MimeMessageBuilder.BodyPartBuilder winmailDatPart() {
        return MimeMessageBuilder.bodyPartBuilder()
            .type("application/ms-tnef")
            .filename("winmail.dat")
            .disposition("attachment");
    }

    /**
     * Builds the raw mail directly, as serializing deeply nested messages with jakarta.mail would recurse as deep.
     * The TNEF part is nested in {@code depth} multiparts, the root one included.
     */
    private static Mail nestedTnefMail(int depth) throws MessagingException {
        StringBuilder raw = new StringBuilder("Subject: nested\r\nMIME-Version: 1.0\r\n");
        for (int level = 1; level <= depth; level++) {
            raw.append("Content-Type: multipart/mixed; boundary=\"b").append(level).append("z\"\r\n\r\n")
                .append("--b").append(level).append("z\r\n");
        }
        raw.append("Content-Type: application/ms-tnef\r\n")
            .append("Content-Disposition: attachment; filename=\"winmail.dat\"\r\n")
            .append("Content-Transfer-Encoding: base64\r\n\r\n")
            .append(Base64.getMimeEncoder().encodeToString(tnefBytes)).append("\r\n");
        for (int level = depth; level >= 1; level--) {
            raw.append("--b").append(level).append("z--\r\n");
        }
        return FakeMail.builder()
            .name("mail")
            .mimeMessage(new MimeMessage(SESSION, new ByteArrayInputStream(raw.toString().getBytes(StandardCharsets.US_ASCII))))
            .build();
    }

    private void assertCompressedRtfRefusalLoggedWithoutWarning() {
        assertThat(logs.list)
            .filteredOn(event -> event.getFormattedMessage().startsWith("TNEF part of mail mail has a compressed RTF property refused by the Apache POI limits"))
            .singleElement()
            .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.INFO))
            .satisfies(event -> assertThat(event.getThrowableProxy()).isNull());
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel)
            .doesNotContain(Level.WARN, Level.ERROR);
    }

    /**
     * Single part TNEF message, quoted-printable encoded (every byte but printable ones escaped, as binary content
     * requires: jakarta.mail would encode CR and LF bytes as line breaks).
     */
    private static Mail keptQuotedPrintableSinglePartTnefMail() throws Exception {
        StringBuilder raw = new StringBuilder("MIME-Version: 1.0\r\n"
            + "Subject: quoted printable\r\n"
            + "Content-Type: application/ms-tnef\r\n"
            + "Content-Disposition: attachment; filename=\"winmail.dat\"\r\n"
            + "Content-Transfer-Encoding: quoted-printable\r\n\r\n");
        int lineLength = 0;
        for (byte value : tnefBytes) {
            int unsigned = value & 0xFF;
            String token = unsigned > ' ' && unsigned < 127 && unsigned != '=' ? String.valueOf((char) unsigned) : String.format("=%02X", unsigned);
            if (lineLength + token.length() > 75) {
                raw.append("=\r\n");
                lineLength = 0;
            }
            raw.append(token);
            lineLength += token.length();
        }
        raw.append("\r\n");
        return mailOf(new MimeMessage(SESSION, new ByteArrayInputStream(raw.toString().getBytes(StandardCharsets.US_ASCII))));
    }

    /**
     * Size of the mail once unwrapped by a mailet keeping the original TNEF part, with the given maximum output size.
     */
    private static long unwrappedSize(Mail mail, String maxOutputSize) throws Exception {
        UnwrapTnef referenceMailet = new UnwrapTnef();
        referenceMailet.init(FakeMailetConfig.builder()
            .setProperty("keepOriginal", "true")
            .setProperty("maxOutputSize", maxOutputSize)
            .build());
        referenceMailet.service(mail);
        return asBytes(mail.getMessage()).length;
    }

    /**
     * Size of the [text, fixture TNEF] mail once unwrapped by a mailet with the default configuration.
     */
    private static long unwrappedSizeWithDefaultConfiguration() throws Exception {
        UnwrapTnef defaultMailet = new UnwrapTnef();
        defaultMailet.init(FakeMailetConfig.builder().build());
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart()));
        defaultMailet.service(mail);
        return asBytes(mail.getMessage()).length;
    }

    static Mail mailOf(MimeMessageBuilder builder) throws MessagingException, IOException {
        return mailOf(builder.build());
    }

    static Mail mailOf(MimeMessage message) throws MessagingException, IOException {
        // Simulate a mail received from the wire
        return FakeMail.builder()
            .name("mail")
            .mimeMessage(reparse(message))
            .build();
    }

    static byte[] asBytes(MimeMessage message) throws MessagingException, IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        message.writeTo(outputStream);
        return outputStream.toByteArray();
    }

    static MimeMessage reparse(MimeMessage message) throws MessagingException, IOException {
        return new MimeMessage(SESSION, new ByteArrayInputStream(asBytes(message)));
    }

    static List<ExtractedPart> attachments(Part part) throws MessagingException, IOException {
        List<ExtractedPart> result = new ArrayList<>();
        collectAttachments(part, result);
        return result;
    }

    private static void collectAttachments(Part part, List<ExtractedPart> result) throws MessagingException, IOException {
        if (part.isMimeType("multipart/*")) {
            MimeMultipart multipart = (MimeMultipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                collectAttachments(multipart.getBodyPart(i), result);
            }
        } else if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
            try (InputStream inputStream = part.getInputStream()) {
                result.add(new ExtractedPart(part.getFileName(), new ContentType(part.getContentType()).getBaseType(),
                    part.getDisposition(), inputStream.readAllBytes()));
            }
        }
    }

    private static List<String> textContents(Part part) throws MessagingException, IOException {
        List<String> result = new ArrayList<>();
        if (part.isMimeType("multipart/*")) {
            MimeMultipart multipart = (MimeMultipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                BodyPart child = multipart.getBodyPart(i);
                result.addAll(textContents(child));
            }
        } else if (part.isMimeType("text/plain") && part.getDisposition() == null) {
            result.add((String) part.getContent());
        }
        return result;
    }
}
