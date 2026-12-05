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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.activation.DataHandler;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;

import org.apache.james.core.MailAddress;
import org.apache.mailet.base.test.FakeMail;

abstract class DmarcReportMatcherTestBase {
    protected static final MailAddress RECIPIENT = newAddress("recipient@example.com");
    protected static final String DMARC_SUBJECT =
        "Report Domain: example.com Submitter: google.com Report-ID: 12345";

    record Attachment(byte[] bytes, String contentType, String filename) {}

    protected FakeMail mailWithZipAttachment(String subject, String xmlContent) throws Exception {
        return mailWithMultiEntryZipAttachment(subject, List.of(xmlContent));
    }

    protected FakeMail mailWithMultiEntryZipAttachment(String subject, List<String> xmlContents) throws Exception {
        byte[] zipBytes = createZip(xmlContents);
        return mailWithAttachment(subject, new Attachment(zipBytes, "application/zip",
            "example.com!google.com!1749340800!1749427199.zip"));
    }

    protected FakeMail mailWithGzipAttachment(String subject, String xmlContent) throws Exception {
        byte[] gzipBytes = createGzip(xmlContent.getBytes(StandardCharsets.UTF_8));
        return mailWithAttachment(subject, new Attachment(gzipBytes, "application/gzip",
            "example.com!google.com!1749340800!1749427199.xml.gz"));
    }

    protected FakeMail mailWithXmlAttachment(String subject, String xmlContent) throws Exception {
        return mailWithAttachment(subject, new Attachment(
            xmlContent.getBytes(StandardCharsets.UTF_8), "application/xml",
            "example.com!google.com!1749340800!1749427199.xml"));
    }

    protected FakeMail mailWithNestedXmlAttachment(String subject, String xmlContent, int nestingLevels) throws Exception {
        String rawMessage = "Subject: " + subject + "\r\n"
            + "MIME-Version: 1.0\r\n"
            + nestedMultipart(xmlContent, nestingLevels);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()),
            new ByteArrayInputStream(rawMessage.getBytes(StandardCharsets.UTF_8)));
        return FakeMail.builder().name("test").recipient(RECIPIENT).mimeMessage(message).build();
    }

    private static String nestedMultipart(String xmlContent, int nestingLevels) {
        String openings = IntStream.rangeClosed(0, nestingLevels)
            .mapToObj(level -> "Content-Type: multipart/mixed; boundary=\"b" + level + "\"\r\n\r\n--b" + level + "\r\n")
            .collect(Collectors.joining());
        String closings = IntStream.iterate(nestingLevels, level -> level >= 0, level -> level - 1)
            .mapToObj(level -> "\r\n--b" + level + "--\r\n")
            .collect(Collectors.joining());
        return openings
            + "Content-Type: application/xml\r\n"
            + "Content-Disposition: attachment; filename=\"report.xml\"\r\n\r\n"
            + xmlContent
            + closings;
    }

    private FakeMail mailWithAttachment(String subject, Attachment attachment) throws Exception {
        MimeMessage message = buildMultipartMessage(subject, attachment);
        return FakeMail.builder().name("test").recipient(RECIPIENT).mimeMessage(message).build();
    }

    private static MimeMessage buildMultipartMessage(String subject, Attachment attachment) throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage message = new MimeMessage(session);
        message.setSubject(subject);

        MimeMultipart multipart = new MimeMultipart("mixed");

        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText("DMARC aggregate report");
        multipart.addBodyPart(textPart);

        MimeBodyPart attachPart = new MimeBodyPart();
        attachPart.setDataHandler(new DataHandler(
            new ByteArrayDataSource(attachment.bytes(), attachment.contentType())));
        attachPart.setFileName(attachment.filename());
        multipart.addBodyPart(attachPart);

        message.setContent(multipart);
        message.saveChanges();

        // Write and re-read so parts are backed by DataSource, enabling getInputStream().
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        message.writeTo(baos);
        return new MimeMessage(session, new ByteArrayInputStream(baos.toByteArray()));
    }

    private static byte[] createZip(List<String> xmlContents) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            for (int i = 0; i < xmlContents.size(); i++) {
                writeZipEntry(zos, "report-" + i + ".xml", xmlContents.get(i).getBytes(StandardCharsets.UTF_8));
            }
        }
        return baos.toByteArray();
    }

    private static void writeZipEntry(ZipOutputStream zos, String entryName, byte[] content) throws IOException {
        zos.putNextEntry(new ZipEntry(entryName));
        zos.write(content);
        zos.closeEntry();
    }

    private static byte[] createGzip(byte[] content) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GZIPOutputStream gzos = new GZIPOutputStream(baos)) {
            gzos.write(content);
        }
        return baos.toByteArray();
    }

    protected static MailAddress newAddress(String address) {
        try {
            return new MailAddress(address);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
