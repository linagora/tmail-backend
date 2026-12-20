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

import java.io.StringReader;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.james.core.MailAddress;
import org.apache.james.mime4j.util.MimeUtil;
import org.apache.mailet.AttributeName;
import org.apache.mailet.AttributeUtils;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.MailetContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.james.jmap.calendar.InMemoryAttach;

import net.fortuna.ical4j.data.ContentHandlerContext;
import net.fortuna.ical4j.model.Calendar;

/**
 * Adds a warning when an external sender is not aligned with the invitation's organizer.
 * Local domains rely on upstream sender authentication; REPLY messages are not invitations.
 * Incoming headers of this warning code are removed first so only the server supplies the warning.
 */
public final class ITIPSenderMismatchWarning {
    public static final String TWP_MESSAGE_HEADER = "X-TWP-Message";
    public static final String WARNING_CODE = "calendar-sender-mismatch";

    private static final String ORGANIZER_MISMATCH_MESSAGE =
        "This invitation is organized by %s but was sent by %s.";
    private static final String UNKNOWN_ORGANIZER_MESSAGE =
        "This invitation was not sent by its organizer but by %s.";

    private static final Logger LOGGER = LoggerFactory.getLogger(ITIPSenderMismatchWarning.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    @SuppressWarnings("unchecked")
    private static final Class<Map<String, AttributeValue<byte[]>>> MAP_STRING_JSON_BYTES_CLASS = (Class<Map<String, AttributeValue<byte[]>>>) (Object) Map.class;

    record Mismatch(MailAddress sender, Optional<MailAddress> organizer) {
        String warning() {
            String message = organizer
                .map(address -> ORGANIZER_MISMATCH_MESSAGE.formatted(address.asString(), sender.asString()))
                .orElseGet(() -> UNKNOWN_ORGANIZER_MESSAGE.formatted(sender.asString()));

            return "level:warn code:" + WARNING_CODE + " " + message;
        }
    }

    private ITIPSenderMismatchWarning() {
    }

    public static void apply(Mail mail, AttributeName sourceAttributeName, AlignmentMode alignmentMode, MailetContext mailetContext) {
        try {
            MimeMessage message = mail.getMessage();
            if (message == null) {
                return;
            }
            boolean removedReceivedWarnings = removeReceivedWarnings(message);
            Optional<Mismatch> mismatch = firstMismatch(mail, sourceAttributeName, alignmentMode, mailetContext);
            if (mismatch.isPresent()) {
                message.addHeader(TWP_MESSAGE_HEADER, mismatch.get().warning());
            }
            if (removedReceivedWarnings || mismatch.isPresent()) {
                message.saveChanges();
            }
        } catch (MessagingException e) {
            LOGGER.warn("Can not set the sender mismatch warning of mail {}", mail.getName(), e);
        }
    }

    // The warnings of this kind a mail holds on arrival were written by its sender
    private static boolean removeReceivedWarnings(MimeMessage message) throws MessagingException {
        String[] twpMessages = ArrayUtils.nullToEmpty(message.getHeader(TWP_MESSAGE_HEADER));
        List<String> othersWarnings = Arrays.stream(twpMessages)
            .filter(value -> !isOwnWarning(value))
            .toList();
        if (othersWarnings.size() == twpMessages.length) {
            return false;
        }
        message.removeHeader(TWP_MESSAGE_HEADER);
        for (String warning : othersWarnings) {
            message.addHeader(TWP_MESSAGE_HEADER, warning);
        }
        return true;
    }

    // The fields of a X-TWP-Message are space separated: level:<level> code:<code> <fallback text>
    private static boolean isOwnWarning(String twpMessage) {
        return Arrays.stream(StringUtils.split(MimeUtil.unfold(twpMessage)))
            .limit(2)
            .anyMatch(("code:" + WARNING_CODE)::equalsIgnoreCase);
    }

    private static Optional<Mismatch> firstMismatch(Mail mail, AttributeName sourceAttributeName, AlignmentMode alignmentMode, MailetContext mailetContext) {
        try {
            return AttributeUtils.getValueAndCastFromMail(mail, sourceAttributeName, MAP_STRING_JSON_BYTES_CLASS)
                .stream()
                .flatMap(jsons -> jsons.values().stream())
                .map(AttributeValue::getValue)
                .flatMap(json -> mismatchOf(json, mail.getName(), alignmentMode, mailetContext).stream())
                .findFirst();
        } catch (ClassCastException e) {
            LOGGER.error("Attribute {} is not Map<String, AttributeValue<byte[]> in mail {}", sourceAttributeName, mail.getName(), e);
            return Optional.empty();
        }
    }

    private static Optional<Mismatch> mismatchOf(byte[] json, String mailName, AlignmentMode alignmentMode, MailetContext mailetContext) {
        try {
            JsonNode jsonNode = OBJECT_MAPPER.readTree(json);
            String icalContent = jsonNode.path("ical").asText();
            String sender = jsonNode.path("sender").asText();
            if (icalContent.isEmpty() || sender.isEmpty()) {
                return Optional.empty();
            }
            MailAddress senderAddress = new MailAddress(sender);
            if (mailetContext.isLocalServer(senderAddress.getDomain())) {
                return Optional.empty();
            }
            Calendar calendar = InMemoryAttach.calendarBuilder(new ContentHandlerContext()).build(new StringReader(icalContent));
            if (ITIPSenderAlignment.isReply(calendar) || ITIPSenderAlignment.isSatisfied(alignmentMode, senderAddress, calendar)) {
                return Optional.empty();
            }
            return Optional.of(new Mismatch(senderAddress, ITIPSenderAlignment.singleOrganizer(calendar)));
        } catch (Exception e) {
            LOGGER.warn("Can not check the sender alignment of a calendar in mail {}", mailName, e);
            return Optional.empty();
        }
    }
}
