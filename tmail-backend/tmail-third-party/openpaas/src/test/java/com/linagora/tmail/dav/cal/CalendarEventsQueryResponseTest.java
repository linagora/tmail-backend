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

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

class CalendarEventsQueryResponseTest {
    private static CalendarEventsQueryResponse responseWithHref(String href) {
        return CalendarEventsQueryResponse.deserialize("""
            {"_links": {"self": {"href": "/calendars/ALICE_ID/events"}},
             "_embedded": {"dav:item": [{"_links": {"self": {"href": "%s"}}}]}}"""
            .formatted(href)
            .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void deserializeShouldKeepAnOrdinaryHref() {
        assertThat(responseWithHref("/calendars/ALICE_ID/calendar/event.ics").calendarObjectHrefs())
            .containsExactly(URI.create("/calendars/ALICE_ID/calendar/event.ics"));
    }

    @Test
    void deserializeShouldEncodeARawHrefHoldingASpace() {
        assertThat(responseWithHref("/calendars/ALICE_ID/calendar/my event.ics").calendarObjectHrefs())
            .containsExactly(URI.create("/calendars/ALICE_ID/calendar/my%20event.ics"));
    }

    @Test
    void deserializeShouldEncodeAPercentEscapeOfADecodedObjectName() {
        assertThat(responseWithHref("/calendars/ALICE_ID/calendar/my%20event.ics").calendarObjectHrefs())
            .containsExactly(URI.create("/calendars/ALICE_ID/calendar/my%2520event.ics"));
    }

    @Test
    void deserializeShouldEncodeEveryIllegalCharacterOfARawHref() {
        assertThat(responseWithHref("/calendars/ALICE_ID/calendar/100% sure.ics").calendarObjectHrefs())
            .containsExactly(URI.create("/calendars/ALICE_ID/calendar/100%25%20sure.ics"));
    }
}
