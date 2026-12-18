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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.StringReader;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.james.core.MailAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.fge.lambdas.Throwing;

import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.Parameter;
import net.fortuna.ical4j.model.component.VEvent;

class ITIPSenderAlignmentTest {
    @ParameterizedTest
    @CsvSource({
        "sales@domain.tld, mailto:sales@domain.tld",
        "sales%team@domain.tld, mailto:sales%25team@domain.tld",
        "sales%20team@domain.tld, mailto:sales%2520team@domain.tld",
        "sales#team@domain.tld, mailto:sales%23team@domain.tld",
        "sales?team@domain.tld, mailto:sales%3Fteam@domain.tld",
        "sales+team@domain.tld, mailto:sales+team@domain.tld",
        "sales&team@domain.tld, mailto:sales%26team@domain.tld",
        "sales=team@domain.tld, mailto:sales%3Dteam@domain.tld",
        "sales/team@domain.tld, mailto:sales%2Fteam@domain.tld"
    })
    void organizerSentByShouldRoundTripTheSenderAddress(String address, String expectedSentBy) throws Exception {
        MailAddress sender = new MailAddress(address);
        var calendar = new CalendarBuilder().build(new StringReader("""
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Twake Mail//EN
            METHOD:REQUEST
            BEGIN:VEVENT
            UID:event
            DTSTAMP:20261130T000000Z
            DTSTART:20351201T100000Z
            ORGANIZER;SENT-BY="mailto:old@domain.tld":mailto:organizer@domain.tld
            END:VEVENT
            END:VCALENDAR
            """));

        ITIPSenderAlignment.withOrganizerSentBy(calendar, sender);
        var roundTripped = new CalendarBuilder().build(new StringReader(calendar.toString()));
        VEvent event = (VEvent) roundTripped.getComponent(Component.VEVENT).orElseThrow();
        String sentBy = event.getOrganizer().getParameter(Parameter.SENT_BY).orElseThrow().getValue();

        assertThat(sentBy).isEqualTo(expectedSentBy);
        assertThat(CalendarUserAddresses.toMailAddress(sentBy)).contains(sender);
        assertThat(ITIPSenderAlignment.isSatisfied(AlignmentMode.STRICT, sender, roundTripped)).isTrue();
    }

    @Test
    void singleOrganizerShouldReturnTheOrganizerSharedByEveryEvent() throws Exception {
        assertThat(ITIPSenderAlignment.singleOrganizer(calendarWith("""
            ORGANIZER:mailto:alice@domain.tld
            """, """
            ORGANIZER:mailto:Alice@Domain.tld
            """))).contains(new MailAddress("alice@domain.tld"));
    }

    @Test
    void singleOrganizerShouldBeEmptyWhenOrganizersDiffer() throws Exception {
        assertThat(ITIPSenderAlignment.singleOrganizer(calendarWith("""
            ORGANIZER:mailto:alice@domain.tld
            """, """
            ORGANIZER:mailto:bob@domain.tld
            """))).isEmpty();
    }

    @Test
    void singleOrganizerShouldBeEmptyWhenAnEventHasNoOrganizer() throws Exception {
        assertThat(ITIPSenderAlignment.singleOrganizer(calendarWith("""
            ORGANIZER:mailto:alice@domain.tld
            """, ""))).isEmpty();
    }

    @Test
    void singleOrganizerShouldBeEmptyWhenNoEvent() throws Exception {
        assertThat(ITIPSenderAlignment.singleOrganizer(calendarWith())).isEmpty();
    }

    @Test
    void singleOrganizerShouldNotCompareEachOrganizerWithAllTheOthers() throws Exception {
        // "a~" and "b_" have the same hash code, which lower casing keeps unlike the one of "Aa" and "BB"
        List<String> addresses = IntStream.range(0, 16_384)
            .mapToObj(i -> IntStream.range(0, 14)
                .mapToObj(bit -> (i >> bit & 1) == 0 ? "a~" : "b_")
                .collect(Collectors.joining("", "", "@domain.tld")))
            .toList();
        assertThat(addresses).doesNotHaveDuplicates();
        assertThat(addresses.stream().map(Throwing.function(MailAddress::new)).map(MailAddress::hashCode).distinct()).hasSize(1);
        Calendar calendar = calendarWith(addresses.stream()
            .map(address -> "ORGANIZER:mailto:" + address + "\n")
            .toArray(String[]::new));

        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(3), () -> ITIPSenderAlignment.singleOrganizer(calendar))).isEmpty();
    }

    private Calendar calendarWith(String... organizers) throws Exception {
        String events = Arrays.stream(organizers)
            .map(organizer -> """
                BEGIN:VEVENT
                UID:event
                DTSTAMP:20261130T000000Z
                DTSTART:20351201T100000Z
                """ + organizer + """
                END:VEVENT
                """)
            .collect(Collectors.joining());
        return new CalendarBuilder().build(new StringReader("""
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Twake Mail//EN
            METHOD:REQUEST
            """ + events + """
            END:VCALENDAR
            """));
    }
}
