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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class UnwrapTnefTest {
    record ExtractedPart(String filename, String contentType, String disposition, byte[] content) {
    }

    private static final Session SESSION = Session.getDefaultInstance(new Properties());
    private static final String TNEF_RESOURCE = "tnef/quick-winmail.dat";

    private static byte[] tnefBytes;
    private static List<Attachment> expectedAttachments;
    private static List<String> expectedFilenames;

    private UnwrapTnef mailet;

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
        mailet = new UnwrapTnef();
        mailet.init(FakeMailetConfig.builder().build());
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
    void attachmentPartShouldEncodeNonAsciiFilenames() throws Exception {
        MimeBodyPart part = UnwrapTnef.attachmentPart("Résumé été.docx",
            UnwrapTnef.guessContentType("Résumé été.docx"), "content".getBytes(StandardCharsets.US_ASCII));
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
        byte[] tnef = new TnefBuilder()
            .attachment("good.txt", "good content".getBytes(StandardCharsets.US_ASCII))
            .attachmentWithoutData("embedded.msg")
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("winmail.dat", "good.txt");
        assertThat(attachments.get(0).content()).isEqualTo(tnef);
        assertThat(new String(attachments.get(1).content(), StandardCharsets.US_ASCII)).isEqualTo("good content");
    }

    @Test
    void tnefWithOnlyAttachmentsWithoutDataShouldBeLeftUntouched() throws Exception {
        byte[] tnef = new TnefBuilder()
            .attachmentWithoutData("embedded.msg")
            .build();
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
            .uncompressedRtfBody(bigRtf(1_500_000))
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
        byte[] rtf = bigRtf(1_500_000);
        byte[] tnef = new TnefBuilder()
            .uncompressedRtfBody(rtf)
            .attachment("small.txt", "small".getBytes(StandardCharsets.US_ASCII))
            .build();
        Mail mail = mailOf(MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(
                textPart("Hello"),
                tnefPart(tnef)));

        mailet.service(mail);

        List<ExtractedPart> attachments = attachments(reparse(mail.getMessage()));
        assertThat(attachments)
            .extracting(ExtractedPart::filename)
            .containsExactly("message.rtf", "small.txt");
        assertThat(attachments.getFirst().content()).isEqualTo(rtf);
    }

    @Test
    void rtfBodyBiggerThanOneMegabyteShouldNotPreventExtractionWhenRtfBodyIsDisabled() throws Exception {
        mailet.init(FakeMailetConfig.builder()
            .setProperty("includeRtfBody", "false")
            .build());
        byte[] tnef = new TnefBuilder()
            .uncompressedRtfBody(bigRtf(1_500_000))
            .attachment("small.txt", "small".getBytes(StandardCharsets.US_ASCII))
            .build();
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
        assertThat(MAPIRtfAttribute.getMaxRecordLength()).isGreaterThanOrEqualTo(expected);
        assertThat(CompressedRTF.getMaxRecordLength()).isGreaterThanOrEqualTo(expected);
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

    @Nested
    class ContentTypeGuessing {
        @Test
        void shouldGuessOfficeTypes() {
            assertThat(UnwrapTnef.guessContentType("report.DOCX"))
                .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        }

        @Test
        void shouldFallbackToOctetStreamForUnknownExtension() {
            assertThat(UnwrapTnef.guessContentType("file.unknownext")).isEqualTo("application/octet-stream");
        }

        @Test
        void shouldFallbackToOctetStreamWithoutExtension() {
            assertThat(UnwrapTnef.guessContentType("README")).isEqualTo("application/octet-stream");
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

    private static MimeMessageBuilder.BodyPartBuilder textPart(String text) {
        return MimeMessageBuilder.bodyPartBuilder()
            .data(text)
            .type("text/plain; charset=UTF-8");
    }

    /**
     * Writes TNEF streams following the [MS-OXTNEF] layout: signature, key, then attributes made of
     * level (1 byte), id (2 bytes), type (2 bytes), length (4 bytes), data and checksum (2 bytes).
     */
    private static class TnefBuilder {
        private static final int LEVEL_MESSAGE = 0x01;
        private static final int LEVEL_ATTACHMENT = 0x02;
        private static final int TYPE_STRING = 0x0001;
        private static final int TYPE_BYTE = 0x0006;
        private static final int ID_MAPI_PROPERTIES = 0x9003;
        private static final int ID_ATTACH_RENDER_DATA = 0x9002;
        private static final int ID_ATTACH_TITLE = 0x8010;
        private static final int ID_ATTACH_DATA = 0x800F;
        private static final int MAPI_TYPE_BINARY = 0x0102;
        private static final int MAPI_ID_RTF_COMPRESSED = 0x1009;
        private static final int UNCOMPRESSED_RTF_SIGNATURE = 0x414C454D; // "MELA"

        private final ByteArrayOutputStream messageAttributes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream attachmentAttributes = new ByteArrayOutputStream();

        TnefBuilder uncompressedRtfBody(byte[] rtf) {
            ByteArrayOutputStream compressedRtf = new ByteArrayOutputStream();
            writeInt(compressedRtf, rtf.length + 12); // size of what follows this field
            writeInt(compressedRtf, rtf.length);
            writeInt(compressedRtf, UNCOMPRESSED_RTF_SIGNATURE);
            writeInt(compressedRtf, 0); // CRC, unused for uncompressed content
            compressedRtf.writeBytes(rtf);
            byte[] value = compressedRtf.toByteArray();

            ByteArrayOutputStream mapiProperties = new ByteArrayOutputStream();
            writeInt(mapiProperties, 1); // property count
            writeShort(mapiProperties, MAPI_TYPE_BINARY);
            writeShort(mapiProperties, MAPI_ID_RTF_COMPRESSED);
            writeInt(mapiProperties, 1); // value count
            writeInt(mapiProperties, value.length);
            mapiProperties.writeBytes(value);
            mapiProperties.writeBytes(new byte[(4 - value.length % 4) % 4]);

            writeAttribute(messageAttributes, LEVEL_MESSAGE, ID_MAPI_PROPERTIES, TYPE_BYTE, mapiProperties.toByteArray());
            return this;
        }

        TnefBuilder attachment(String filename, byte[] content) {
            attachmentWithoutData(filename);
            writeAttribute(attachmentAttributes, LEVEL_ATTACHMENT, ID_ATTACH_DATA, TYPE_BYTE, content);
            return this;
        }

        TnefBuilder attachmentWithoutData(String filename) {
            writeAttribute(attachmentAttributes, LEVEL_ATTACHMENT, ID_ATTACH_RENDER_DATA, TYPE_BYTE, new byte[14]);
            writeAttribute(attachmentAttributes, LEVEL_ATTACHMENT, ID_ATTACH_TITLE, TYPE_STRING,
                (filename + "\0").getBytes(StandardCharsets.US_ASCII));
            return this;
        }

        byte[] build() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            writeInt(out, 0x223E9F78); // TNEF signature
            writeShort(out, 0x0001); // key
            out.writeBytes(messageAttributes.toByteArray());
            out.writeBytes(attachmentAttributes.toByteArray());
            return out.toByteArray();
        }

        private static void writeAttribute(ByteArrayOutputStream out, int level, int id, int type, byte[] data) {
            out.write(level);
            writeShort(out, id);
            writeShort(out, type);
            writeInt(out, data.length);
            out.writeBytes(data);
            int checksum = 0;
            for (byte b : data) {
                checksum += b & 0xFF;
            }
            writeShort(out, checksum & 0xFFFF);
        }

        private static void writeShort(ByteArrayOutputStream out, int value) {
            out.write(value & 0xFF);
            out.write((value >> 8) & 0xFF);
        }

        private static void writeInt(ByteArrayOutputStream out, int value) {
            writeShort(out, value & 0xFFFF);
            writeShort(out, (value >> 16) & 0xFFFF);
        }
    }

    private static byte[] bigRtf(int size) {
        StringBuilder rtf = new StringBuilder("{\\rtf1\\ansi ");
        while (rtf.length() < size) {
            rtf.append("The quick brown fox jumps over the lazy dog. ");
        }
        return rtf.append('}').toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static MimeMessageBuilder.BodyPartBuilder tnefPart() {
        return tnefPart(tnefBytes);
    }

    private static MimeMessageBuilder.BodyPartBuilder tnefPart(byte[] tnef) {
        return MimeMessageBuilder.bodyPartBuilder()
            .data(tnef)
            .type("application/ms-tnef")
            .filename("winmail.dat")
            .disposition("attachment");
    }

    private static Mail mailOf(MimeMessageBuilder builder) throws MessagingException, IOException {
        return mailOf(builder.build());
    }

    private static Mail mailOf(MimeMessage message) throws MessagingException, IOException {
        // Simulate a mail received from the wire
        return FakeMail.builder()
            .name("mail")
            .mimeMessage(reparse(message))
            .build();
    }

    private static byte[] asBytes(MimeMessage message) throws MessagingException, IOException {
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        message.writeTo(outputStream);
        return outputStream.toByteArray();
    }

    private static MimeMessage reparse(MimeMessage message) throws MessagingException, IOException {
        return new MimeMessage(SESSION, new ByteArrayInputStream(asBytes(message)));
    }

    private static List<ExtractedPart> attachments(Part part) throws MessagingException, IOException {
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
