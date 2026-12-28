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

package com.linagora.tmail.migration.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.Optional;

import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.core.Domain;
import org.apache.james.util.Host;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.migration.core.EncryptedPassword;
import com.linagora.tmail.migration.core.SmtpRelay;
import com.linagora.tmail.migration.core.SmtpRelay.Credentials;
import com.linagora.tmail.migration.core.SmtpRelay.Tls;

class PostgresSmtpRelayRepositoryTest {
    private static final Domain CUSTOMER = Domain.of("customer.tld");
    private static final Domain OTHER_CUSTOMER = Domain.of("other.tld");
    private static final SmtpRelay RELAY_WITHOUT_LOGIN = new SmtpRelay(Host.from("192.0.2.10", 25), Tls.NONE, Optional.empty());
    private static final SmtpRelay RELAY_WITH_LOGIN = new SmtpRelay(Host.from("smtp.old.example", 587), Tls.STARTTLS,
        Optional.of(new Credentials("relay", new EncryptedPassword("enc:v1:" + Base64.getEncoder().encodeToString(new byte[40])))));

    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.withoutRowLevelSecurity(SmtpRelaysDataDefinition.MODULE);

    private PostgresSmtpRelayRepository repository;

    @BeforeEach
    void setUp() {
        repository = new PostgresSmtpRelayRepository(postgresExtension.getExecutorFactory());
    }

    @Test
    void findShouldBeEmptyByDefault() {
        assertThat(repository.find(CUSTOMER).blockOptional()).isEmpty();
    }

    @Test
    void findShouldReturnTheRelayOfTheDomain() {
        repository.save(CUSTOMER, RELAY_WITH_LOGIN).block();
        repository.save(OTHER_CUSTOMER, RELAY_WITHOUT_LOGIN).block();

        assertThat(repository.find(CUSTOMER).block()).isEqualTo(RELAY_WITH_LOGIN);
        assertThat(repository.find(OTHER_CUSTOMER).block()).isEqualTo(RELAY_WITHOUT_LOGIN);
    }

    @Test
    void saveShouldReplaceEveryFieldOfTheStoredRelay() {
        repository.save(CUSTOMER, RELAY_WITH_LOGIN).block();
        repository.save(CUSTOMER, RELAY_WITHOUT_LOGIN).block();

        assertThat(repository.find(CUSTOMER).block()).isEqualTo(RELAY_WITHOUT_LOGIN);
    }

    @Test
    void deleteShouldOnlyRemoveTheRelayOfTheDomain() {
        repository.save(CUSTOMER, RELAY_WITH_LOGIN).block();
        repository.save(OTHER_CUSTOMER, RELAY_WITHOUT_LOGIN).block();

        repository.delete(CUSTOMER).block();

        assertThat(repository.find(CUSTOMER).blockOptional()).isEmpty();
        assertThat(repository.find(OTHER_CUSTOMER).block()).isEqualTo(RELAY_WITHOUT_LOGIN);
    }

    @Test
    void deleteShouldNotThrowWhenTheDomainHasNoRelay() {
        repository.delete(CUSTOMER).block();

        assertThat(repository.find(CUSTOMER).blockOptional()).isEmpty();
    }
}
