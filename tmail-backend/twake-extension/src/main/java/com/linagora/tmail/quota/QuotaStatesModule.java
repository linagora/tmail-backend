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

package com.linagora.tmail.quota;

import static com.linagora.tmail.saas.rabbitmq.TWPConstants.TWP_INJECTION_KEY;

import java.io.FileNotFoundException;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.backends.rabbitmq.MonitoredDeadLetterQueue;
import org.apache.james.backends.rabbitmq.MonitoredRabbitMQConsumers;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.backends.rabbitmq.ReceiverProvider;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.apache.james.mailbox.ReadOnlyAnnotationPredicate;
import org.apache.james.mailbox.quota.QuotaManager;
import org.apache.james.mailbox.store.quota.StoreQuotaManager;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.utils.InitializationOperation;
import org.apache.james.utils.InitilizationOperationBuilder;
import org.apache.james.utils.PropertiesProvider;

import com.google.common.collect.ImmutableList;
import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Scopes;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;
import com.linagora.tmail.rabbitmq.ManagedRabbitMQConsumer;
import com.linagora.tmail.team.TeamMailboxRepository;

import reactor.core.publisher.Mono;
import reactor.rabbitmq.Sender;

/**
 * Refuses new messages in the mailboxes whose Twake Quota pool or member is exceeded. Declared in
 * {@code extensions.properties}:
 *
 * <pre>{@code
 * guice.extension.module=com.linagora.tmail.quota.QuotaStatesModule
 * }</pre>
 *
 * It needs TMail to run with RabbitMQ, and reads the optional {@code quota-states.properties}.
 */
public class QuotaStatesModule extends AbstractModule {
    private static final String QUOTA_STATES_CONSUMER = "quota-states-consumer";

    @Override
    protected void configure() {
        bind(QuotaStates.class).in(Scopes.SINGLETON);

        Multibinder.newSetBinder(binder(), ReadOnlyAnnotationPredicate.class)
            .addBinding()
            .toInstance(QuotaStates.READ_ONLY);
    }

    @Provides
    @Singleton
    QuotaStatesConfiguration provideConfiguration(PropertiesProvider propertiesProvider) throws ConfigurationException {
        try {
            return QuotaStatesConfiguration.from(propertiesProvider.getConfiguration("quota-states"));
        } catch (FileNotFoundException e) {
            return QuotaStatesConfiguration.DEFAULT;
        }
    }

    @Provides
    @Singleton
    QuotaManager provideQuotaManager(StoreQuotaManager quotaManager, QuotaStates states) {
        return new QuotaStatesQuotaManager(quotaManager, states);
    }

    @Provides
    @Singleton
    @Named(QUOTA_STATES_CONSUMER)
    ManagedRabbitMQConsumer provideConsumer(@Named(TWP_INJECTION_KEY) Sender sender, @Named(TWP_INJECTION_KEY) ReceiverProvider receiverProvider,
                                            @Named(TWP_INJECTION_KEY) RabbitMQConfiguration rabbitMQConfiguration,
                                            QuotaStatesConfiguration configuration, QuotaStates states, UsersRepository usersRepository,
                                            TeamMailboxRepository teamMailboxRepository) {
        return QuotaStatesConsumer.create(sender, receiverProvider, rabbitMQConfiguration, configuration,
            new QuotaStatesConsumer(states, usersRepository, teamMailboxRepository));
    }

    @ProvidesIntoSet
    MonitoredRabbitMQConsumers quotaStatesConsumers(@Named(TWP_INJECTION_KEY) SimpleConnectionPool connectionPool, QuotaStatesConfiguration configuration,
                                                    @Named(QUOTA_STATES_CONSUMER) ManagedRabbitMQConsumer consumer) {
        return MonitoredRabbitMQConsumers.of("Twake Quota states", connectionPool,
            () -> ImmutableList.of(configuration.queue()),
            connection -> Mono.fromRunnable(consumer::restart));
    }

    // Read where the consumer declared it: on the Twake Workplace server and vhost, which may not be TMail's
    @ProvidesIntoSet
    MonitoredDeadLetterQueue quotaStatesDeadLetterQueue(@Named(TWP_INJECTION_KEY) RabbitMQConfiguration rabbitMQConfiguration,
                                                        QuotaStatesConfiguration configuration) {
        return new MonitoredDeadLetterQueue(rabbitMQConfiguration, configuration.deadLetterQueue());
    }

    @ProvidesIntoSet
    InitializationOperation initializeConsumer(@Named(QUOTA_STATES_CONSUMER) ManagedRabbitMQConsumer consumer) {
        return InitilizationOperationBuilder
            .forClass(ManagedRabbitMQConsumer.class)
            .init(consumer::init);
    }
}
