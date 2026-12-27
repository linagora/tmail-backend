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

package com.linagora.tmail.james.jmap.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.core.Username;
import org.apache.james.jmap.core.UTCDate;
import org.apache.james.utils.UpdatableTickingClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import reactor.core.publisher.Mono;

class PostgresTicketStoreTest implements TicketStoreContract {
    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.withoutRowLevelSecurity(PostgresTicketStore.MODULE());

    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");

    private UpdatableTickingClock clock;
    private PostgresTicketStore testee;

    @BeforeEach
    void setup() {
        clock = new UpdatableTickingClock(NOW);
        testee = new PostgresTicketStore(postgresExtension.getDefaultPostgresExecutor(), clock);
    }

    @Test
    void persistShouldDeleteExpiredTickets() throws Exception {
        Ticket expired = ticket();
        Ticket recent = ticket();
        Mono.from(testee.persist(expired)).block();
        clock.setInstant(NOW.plus(Duration.ofMinutes(2)));
        Mono.from(testee.persist(recent)).block();

        clock.setInstant(NOW.plus(Duration.ofMinutes(3)));
        Mono.from(testee.persist(ticket())).block();

        assertThat(Mono.from(testee.retrieve(expired.value())).blockOptional()).isEmpty();
        assertThat(Mono.from(testee.retrieve(recent.value())).blockOptional()).isPresent();
    }

    private Ticket ticket() throws Exception {
        ZonedDateTime generatedOn = ZonedDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        return new Ticket(InetAddress.getByName("127.0.0.1"), TicketValue.generate(), new UTCDate(generatedOn),
            new UTCDate(generatedOn.plusMinutes(1)), Username.of("bob"));
    }

    @Override
    public TicketStore testee() {
        return testee;
    }
}
