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

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import com.google.common.collect.ImmutableList;
import com.linagora.tmail.mailet.UnwrapTnef;

/**
 * Computes the modifications replacing TNEF parts by the files they contain in the MIME tree of a message, without
 * touching it.
 */
public class MimeRewriter {
    private final List<UnwrapTnef.Action> replacements = new ArrayList<>();
    private final Set<MimeMultipart> modifiedMultiparts = new HashSet<>();
    // Parts taken out of hiding containers, to be attached next to the outermost one rather than in there
    private final Map<MimeMultipart, List<BodyPart>> movedParts = new HashMap<>();

    public void replace(TnefCandidate candidate, Extraction extraction) {
        replacements.add(replacement(candidate, extraction));
        markModified(candidate.container());
    }

    /**
     * @return the modifications, to be applied in order
     */
    public List<UnwrapTnef.Action> actions(TnefScan scan) {
        // Re-attach the modified multiparts once all their children were processed, innermost first
        List<UnwrapTnef.Action> reattachments = scan.containers().stream()
            .filter(container -> modifiedMultiparts.contains(container.multipart()))
            .map(container -> reattachment(container, movedParts.getOrDefault(container.multipart(), ImmutableList.of())))
            .toList();
        return ImmutableList.<UnwrapTnef.Action>builder()
            .addAll(replacements)
            .addAll(reattachments)
            .build();
    }

    private UnwrapTnef.Action replacement(TnefCandidate candidate, Extraction extraction) {
        MimeContainer container = candidate.container();
        if (container == null) {
            return () -> replaceMessageContent((MimeMessage) candidate.part(), extraction);
        }
        BodyPart tnefPart = (BodyPart) candidate.part();
        Optional<MimeContainer> hidingContainer = container.outermostHidingContainer();
        if (hidingContainer.isEmpty()) {
            return () -> replacePart(container.multipart(), tnefPart, extraction);
        }
        // Extracted files are neither alternatives nor related resources: move them next to the hiding containers
        movedParts.computeIfAbsent(hidingContainer.get().multipart(), key -> new ArrayList<>())
            .addAll(movedParts(tnefPart, extraction));
        return () -> container.multipart().removeBodyPart(tnefPart);
    }

    private static List<BodyPart> movedParts(BodyPart tnefPart, Extraction extraction) {
        ImmutableList.Builder<BodyPart> parts = ImmutableList.builder();
        if (extraction.keepOriginal()) {
            parts.add(tnefPart);
        }
        return parts.addAll(extraction.parts()).build();
    }

    private static UnwrapTnef.Action reattachment(MimeContainer container, List<BodyPart> movedParts) {
        if (movedParts.isEmpty()) {
            return () -> reattachOrDrop(container);
        }
        if (container.hasMixedParent()) {
            return () -> attachNextTo(container, movedParts);
        }
        return () -> wrapInMixed(container, movedParts);
    }

    /**
     * A container nested in a hiding container is dropped from its parent when the TNEF part it held was moved out of
     * it, leaving it empty.
     */
    private static void reattachOrDrop(MimeContainer container) throws MessagingException {
        if (container.multipart().getCount() == 0 && container.parent() != null) {
            container.parent().multipart().removeBodyPart((BodyPart) container.owner());
        } else {
            container.owner().setContent(container.multipart());
        }
    }

    /**
     * The outermost hiding container lives in a multipart/mixed: add the moved parts right after it in there,
     * dropping it if nothing is left in it.
     */
    private static void attachNextTo(MimeContainer hidingContainer, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = hidingContainer.parent().multipart();
        BodyPart hidingPart = (BodyPart) hidingContainer.owner();
        int insertAt = indexOf(mixed, hidingPart);
        if (hidingContainer.multipart().getCount() == 0) {
            mixed.removeBodyPart(insertAt);
        } else {
            hidingPart.setContent(hidingContainer.multipart());
            insertAt++;
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part, insertAt++);
        }
    }

    /**
     * Replaces the outermost hiding container, in its owner, by a new multipart/mixed holding it (unless nothing is
     * left in it) followed by the moved parts.
     */
    private static void wrapInMixed(MimeContainer hidingContainer, List<BodyPart> movedParts) throws MessagingException {
        MimeMultipart mixed = new MimeMultipart("mixed");
        if (hidingContainer.multipart().getCount() > 0) {
            MimeBodyPart hidingPart = new MimeBodyPart();
            hidingPart.setContent(hidingContainer.multipart());
            mixed.addBodyPart(hidingPart);
        }
        for (BodyPart part : movedParts) {
            mixed.addBodyPart(part);
        }
        hidingContainer.owner().setContent(mixed);
    }

    private void markModified(MimeContainer container) {
        for (MimeContainer current = container; current != null; current = current.parent()) {
            modifiedMultiparts.add(current.multipart());
        }
    }

    private static void replacePart(MimeMultipart multipart, BodyPart tnefPart, Extraction extraction) throws MessagingException {
        int index = indexOf(multipart, tnefPart);
        int insertAt = index;
        if (extraction.keepOriginal()) {
            insertAt++;
        } else {
            multipart.removeBodyPart(index);
        }
        for (MimeBodyPart part : extraction.parts()) {
            multipart.addBodyPart(part, insertAt++);
        }
    }

    private static int indexOf(MimeMultipart multipart, BodyPart part) throws MessagingException {
        for (int i = 0; i < multipart.getCount(); i++) {
            if (multipart.getBodyPart(i) == part) {
                return i;
            }
        }
        throw new MessagingException("Part no longer found in its multipart");
    }

    private static void replaceMessageContent(MimeMessage message, Extraction extraction) throws MessagingException {
        MimeMultipart multipart = new MimeMultipart("mixed");
        if (extraction.keepOriginal()) {
            multipart.addBodyPart(copyOfTnefMessageContent(message));
        }
        for (MimeBodyPart part : extraction.parts()) {
            multipart.addBodyPart(part);
        }
        message.setContent(multipart);
        message.removeHeader("Content-Transfer-Encoding");
        message.removeHeader("Content-Disposition");
    }

    private static MimeBodyPart copyOfTnefMessageContent(MimeMessage message) throws MessagingException {
        try (InputStream inputStream = message.getInputStream()) {
            String filename = Optional.ofNullable(TnefScanner.safeFilename(message)).orElse(TnefScanner.WINMAIL_DAT);
            return new AttachmentPart(new AttachmentName(filename), TnefScanner.TNEF_CONTENT_TYPE, inputStream.readAllBytes()).toBodyPart();
        } catch (IOException e) {
            throw new MessagingException("Failed to read TNEF content", e);
        }
    }
}
