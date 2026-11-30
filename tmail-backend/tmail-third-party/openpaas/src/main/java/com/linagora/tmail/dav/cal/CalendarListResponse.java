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

package com.linagora.tmail.dav.cal;

import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Preconditions;
import com.google.common.collect.Streams;
import com.linagora.tmail.dav.DavClientException;

/**
 * Calendar links as returned by Sabre's JSON listing, without interpreting their ownership or URI format.
 */
public record CalendarListResponse(List<String> hrefs) {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static CalendarListResponse parse(byte[] payload) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(payload);
            Preconditions.checkArgument(root != null && root.path("_embedded").path("dav:calendar").isArray(),
                "Expected a dav:calendar array");
            return new CalendarListResponse(Streams.stream(root.path("_embedded").path("dav:calendar").elements())
                .map(calendar -> {
                    JsonNode href = calendar.path("_links").path("self").path("href");
                    Preconditions.checkArgument(href.isTextual(), "Expected a calendar self link");
                    return href.asText();
                })
                .toList());
        } catch (Exception e) {
            throw new DavClientException("Unable to deserialize calendar list response", e);
        }
    }
}
