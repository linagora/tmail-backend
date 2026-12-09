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

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.google.common.collect.ImmutableList;

/**
 * Content of the archive returned by Tika.
 */
record TikaArchive(List<Entry> entries) {
    record Entry(String name, byte[] contents) {
        boolean isRtfBody() {
            return TnefExtractor.RTF_BODY_FILENAME.equals(name);
        }
    }

    private static final Pattern UUID_PREFIXED = Pattern.compile("\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}-(.*)", Pattern.DOTALL);
    private static final Pattern POSITION = Pattern.compile("[0-9]{1,9}");

    int attachmentCount() {
        return entries.size() - rtfBodyCount();
    }

    private int rtfBodyCount() {
        return entries.stream().anyMatch(Entry::isRtfBody) ? 1 : 0;
    }

    Optional<ExtractedFile> rtfBody() {
        return entries.stream()
            .filter(Entry::isRtfBody)
            .map(entry -> new ExtractedFile(new AttachmentName(entry.name()), entry.contents()))
            .findFirst();
    }

    /**
     * Attachments, with the filenames Apache POI would give them.
     */
    List<ExtractedFile> attachments() {
        ImmutableList.Builder<ExtractedFile> attachments = ImmutableList.builder();
        int position = 0;
        for (ExtractedFile file : sortedAttachments()) {
            AttachmentName name = file.name().isEmpty() ? new AttachmentName(AttachmentName.DEFAULT + "-" + (position + 1)) : file.name();
            attachments.add(new ExtractedFile(name, file.contents()));
            position++;
        }
        return attachments.build();
    }

    private List<ExtractedFile> sortedAttachments() {
        Set<String> names = entries.stream().map(Entry::name).collect(Collectors.toSet());
        return entries.stream()
            .filter(entry -> !entry.isRtfBody())
            .map(entry -> withoutUuidPrefix(entry, names))
            .map(entry -> new ExtractedFile(attachmentName(entry), entry.contents()))
            .sorted(Comparator.comparing(file -> file.name().value()))
            .toList();
    }

    private static Entry withoutUuidPrefix(Entry entry, Set<String> names) {
        Matcher matcher = UUID_PREFIXED.matcher(entry.name());
        return matcher.matches() && names.contains(matcher.group(1)) ? new Entry(matcher.group(1), entry.contents()) : entry;
    }

    private AttachmentName attachmentName(Entry entry) {
        return positionOfUnnamedAttachment(entry)
            .map(position -> new AttachmentName(AttachmentName.DEFAULT + "-" + (position + 1)))
            .orElseGet(() -> new AttachmentName(entry.name()).sanitized());
    }

    /**
     * Numbers which can not be the position of a file of this archive are actual filenames: Tika does not count the
     * empty files that it omits.
     */
    private Optional<Integer> positionOfUnnamedAttachment(Entry entry) {
        return Optional.of(entry.name())
            .filter(value -> POSITION.matcher(value).matches())
            .map(value -> Integer.parseInt(value) - rtfBodyCount())
            .filter(position -> position >= 0 && position < attachmentCount());
    }
}
