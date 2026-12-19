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

import jakarta.mail.internet.MimeUtility;

import com.google.common.base.CharMatcher;

class HeaderFields {
    private static final CharMatcher LINE_BREAK = CharMatcher.anyOf("\r\n");

    /**
     * Same as {@link MimeUtility#unfold(String)}, which copies the rest of the field at each line break.
     */
    static String unfold(String field) {
        StringBuilder result = new StringBuilder(field.length());
        int position = 0;
        int breakStart = LINE_BREAK.indexIn(field);
        while (breakStart >= 0) {
            int breakEnd = field.startsWith("\r\n", breakStart) ? breakStart + 2 : breakStart + 1;
            if (breakStart > position && field.charAt(breakStart - 1) == '\\') {
                // an escaped line break is kept, without its backslash
                result.append(field, position, breakStart - 1).append(field, breakStart, breakEnd);
            } else if (breakEnd == field.length() || field.charAt(breakEnd) == ' ' || field.charAt(breakEnd) == '\t') {
                result.append(field, position, breakStart);
            } else {
                result.append(field, position, breakEnd);
            }
            position = breakEnd;
            breakStart = LINE_BREAK.indexIn(field, position);
        }
        return result.append(field, position, field.length()).toString();
    }
}
