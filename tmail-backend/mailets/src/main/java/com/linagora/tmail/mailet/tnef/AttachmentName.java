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

import java.net.URLConnection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import com.google.common.collect.ImmutableMap;

/**
 * Filename of an attachment. Filenames are untrusted: they must be sanitized before being used in MIME headers.
 */
record AttachmentName(String value) {
    static final String DEFAULT = "attachment";
    static final String OCTET_STREAM = "application/octet-stream";
    // Control characters (CR, LF, NUL, NEL...), format characters (bidi overrides such as U+202E...) and Unicode
    // line/paragraph separators must never reach MIME headers
    static final Pattern HEADER_UNSAFE_CHARACTERS = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private static final Map<String, String> EXTRA_CONTENT_TYPES = ImmutableMap.<String, String>builder()
        .put("doc", "application/msword")
        .put("dot", "application/msword")
        .put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        .put("dotx", "application/vnd.openxmlformats-officedocument.wordprocessingml.template")
        .put("docm", "application/vnd.ms-word.document.macroEnabled.12")
        .put("xls", "application/vnd.ms-excel")
        .put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        .put("xlsm", "application/vnd.ms-excel.sheet.macroEnabled.12")
        .put("ppt", "application/vnd.ms-powerpoint")
        .put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
        .put("pptm", "application/vnd.ms-powerpoint.presentation.macroEnabled.12")
        .put("odt", "application/vnd.oasis.opendocument.text")
        .put("ods", "application/vnd.oasis.opendocument.spreadsheet")
        .put("odp", "application/vnd.oasis.opendocument.presentation")
        .put("pdf", "application/pdf")
        .put("rtf", "application/rtf")
        .put("txt", "text/plain")
        .put("csv", "text/csv")
        .put("htm", "text/html")
        .put("html", "text/html")
        .put("xml", "application/xml")
        .put("json", "application/json")
        .put("msg", "application/vnd.ms-outlook")
        .put("eml", "message/rfc822")
        .put("ics", "text/calendar")
        .put("vcf", "text/vcard")
        .put("zip", "application/zip")
        .put("7z", "application/x-7z-compressed")
        .put("gz", "application/gzip")
        .put("png", "image/png")
        .put("jpg", "image/jpeg")
        .put("jpeg", "image/jpeg")
        .put("gif", "image/gif")
        .put("bmp", "image/bmp")
        .put("tif", "image/tiff")
        .put("tiff", "image/tiff")
        .put("svg", "image/svg+xml")
        .put("webp", "image/webp")
        .put("mp3", "audio/mpeg")
        .put("wav", "audio/wav")
        .put("mp4", "video/mp4")
        .build();

    AttachmentName sanitized() {
        String safe = HEADER_UNSAFE_CHARACTERS.matcher(value).replaceAll("");
        int lastPathSeparator = Math.max(safe.lastIndexOf('/'), safe.lastIndexOf('\\'));
        return new AttachmentName(safe.substring(lastPathSeparator + 1).trim());
    }

    boolean isEmpty() {
        return value.isEmpty();
    }

    String guessContentType() {
        int dot = value.lastIndexOf('.');
        if (dot >= 0 && dot < value.length() - 1) {
            String extension = value.substring(dot + 1).toLowerCase(Locale.US);
            String knownType = EXTRA_CONTENT_TYPES.get(extension);
            if (knownType != null) {
                return knownType;
            }
        }
        return Optional.ofNullable(URLConnection.guessContentTypeFromName(value))
            .orElse(OCTET_STREAM);
    }
}
