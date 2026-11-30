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

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Streams;
import com.linagora.tmail.dav.DavClientException;

/**
 * Response of the esn-sabre calendar home event query ({@code POST /calendars/{userId}/events}):
 * the matching events are listed under {@code _embedded["dav:item"]}, each one with the href of its source calendar object.
 *
 * <p>esn-sabre builds these hrefs by concatenating the stored (decoded) object path, so an href may hold characters
 * that are not legal in a URI, like a space: such an href is percent-encoded rather than dropped.</p>
 */
public record CalendarEventsQueryResponse(List<URI> calendarObjectHrefs) {
    private static final Logger LOGGER = LoggerFactory.getLogger(CalendarEventsQueryResponse.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static CalendarEventsQueryResponse deserialize(byte[] json) {
        try {
            return from(OBJECT_MAPPER.readTree(json));
        } catch (IOException e) {
            throw new DavClientException("Unable to parse the calendar events query response", e);
        }
    }

    private static CalendarEventsQueryResponse from(JsonNode response) {
        JsonNode davItems = response.path("_embedded").path("dav:item");
        if (!davItems.isArray()) {
            throw new DavClientException("Missing '_embedded.dav:item' array in calendar events query response: " + response);
        }
        return new CalendarEventsQueryResponse(Streams.stream(davItems)
            .flatMap(davItem -> href(davItem).stream())
            .toList());
    }

    private static Optional<URI> href(JsonNode davItem) {
        return Optional.of(davItem.path("_links").path("self").path("href"))
            .filter(JsonNode::isTextual)
            .map(JsonNode::asText)
            .flatMap(CalendarEventsQueryResponse::parseHref);
    }

    private static Optional<URI> parseHref(String href) {
        try {
            return Optional.of(URI.create(href));
        } catch (IllegalArgumentException e) {
            return encodeRawPath(href);
        }
    }

    private static Optional<URI> encodeRawPath(String rawPath) {
        try {
            return Optional.of(new URI(null, null, rawPath, null));
        } catch (URISyntaxException e) {
            LOGGER.warn("Ignoring calendar object with invalid href '{}' in calendar events query response", rawPath, e);
            return Optional.empty();
        }
    }
}
