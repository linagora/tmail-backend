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

package com.linagora.tmail.mailet.tnef;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.util.MimeMessageUtil;
import org.junit.jupiter.api.Test;

class AttachmentPartTest {
    @Test
    void attachmentPartShouldEncodeNonAsciiFilenames() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("Résumé été.docx"),
            new AttachmentName("Résumé été.docx").guessContentType(), "content".getBytes(StandardCharsets.US_ASCII)).toBodyPart();
        MimeMessage message = MimeMessageBuilder.mimeMessageBuilder()
            .setMultipartWithBodyParts(part)
            .build();

        byte[] raw = MimeMessageUtil.asBytes(message);
        MimeBodyPart reparsed = (MimeBodyPart) ((MimeMultipart) reparse(message).getContent()).getBodyPart(0);

        assertThat(new String(raw, StandardCharsets.ISO_8859_1)).doesNotContain("Résumé");
        assertThat(reparsed.getFileName()).isEqualTo("Résumé été.docx");
        assertThat(new ContentType(reparsed.getContentType()).getBaseType())
            .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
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
        assertThat(new String(MimeMessageUtil.asBytes(message), StandardCharsets.ISO_8859_1).lines())
            .noneMatch(line -> line.startsWith("Bcc:"))
            .anyMatch(line -> line.contains("filename*=") && line.contains("UTF-8''"));
    }

    @Test
    void attachmentPartShouldNotUseMessageContentTypes() throws Exception {
        MimeBodyPart part = new AttachmentPart(new AttachmentName("mail.eml"), new AttachmentName("mail.eml").guessContentType(),
            "Subject: hi\r\n\r\nbody\r\n".getBytes(StandardCharsets.US_ASCII)).toBodyPart();

        assertThat(new ContentType(part.getContentType()).getBaseType()).isEqualTo("application/octet-stream");
    }

    private static MimeMessage reparse(MimeMessage message) throws Exception {
        return MimeMessageUtil.mimeMessageFromBytes(MimeMessageUtil.asBytes(message));
    }
}
