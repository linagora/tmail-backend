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

package com.linagora.tmail.saas.rabbitmq;

import static com.linagora.tmail.saas.rabbitmq.TWPConstants.TWP_INJECTION_KEY;

import java.io.FileNotFoundException;

import jakarta.inject.Named;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.backends.rabbitmq.RabbitMQConnectionFactory;
import org.apache.james.backends.rabbitmq.ReactorRabbitMQChannelPool;
import org.apache.james.backends.rabbitmq.ReceiverProvider;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.apache.james.metrics.api.GaugeRegistry;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.utils.PropertiesProvider;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;

import reactor.rabbitmq.Sender;

/**
 * The connection to the RabbitMQ server shared with the other Twake Workplace components, {@code twp.rabbitmq.uri} of
 * {@code rabbitmq.properties}, or TMail's own one without it. Every TMail component talking to Twake Workplace over
 * RabbitMQ injects its {@code @Named(TWP_INJECTION_KEY)} bindings, so that they all share one connection.
 *
 * <p>Installing it opens nothing: its singletons are only built when injected. Without {@code twp.rabbitmq.uri}, its
 * pools are TMail's own ones, so that Twake Workplace costs no connection of its own.</p>
 */
public class TWPRabbitMQModule extends AbstractModule {
    @Provides
    @Singleton
    TWPCommonRabbitMQConfiguration provideTwpCommonRabbitMQConfiguration(PropertiesProvider propertiesProvider) throws ConfigurationException, FileNotFoundException {
        return TWPCommonRabbitMQConfiguration.from(propertiesProvider.getConfiguration("rabbitmq"));
    }

    @Provides
    @Named(TWP_INJECTION_KEY)
    @Singleton
    RabbitMQConfiguration provideTwpRabbitMQConfiguration(RabbitMQConfiguration tmailRabbitMQConfiguration,
                                                          TWPCommonRabbitMQConfiguration twpCommonRabbitMQConfiguration) {
        return twpCommonRabbitMQConfiguration.rabbitMQConfiguration(tmailRabbitMQConfiguration);
    }

    @Provides
    @Named(TWP_INJECTION_KEY)
    @Singleton
    SimpleConnectionPool provideTwpConnectionPool(TWPCommonRabbitMQConfiguration twpCommonRabbitMQConfiguration,
                                                  @Named(TWP_INJECTION_KEY) Provider<RabbitMQConfiguration> rabbitMQConfiguration,
                                                  Provider<SimpleConnectionPool> tmailConnectionPool) {
        if (twpCommonRabbitMQConfiguration.amqpUri().isEmpty()) {
            return tmailConnectionPool.get();
        }
        return new SimpleConnectionPool(new RabbitMQConnectionFactory(rabbitMQConfiguration.get()), SimpleConnectionPool.Configuration.DEFAULT);
    }

    @Provides
    @Named(TWP_INJECTION_KEY)
    @Singleton
    ReactorRabbitMQChannelPool provideTwpChannelPool(TWPCommonRabbitMQConfiguration twpCommonRabbitMQConfiguration,
                                                     Provider<ReactorRabbitMQChannelPool> tmailChannelPool,
                                                     @Named(TWP_INJECTION_KEY) SimpleConnectionPool connectionPool,
                                                     MetricFactory metricFactory, GaugeRegistry gaugeRegistry) {
        if (twpCommonRabbitMQConfiguration.amqpUri().isEmpty()) {
            return tmailChannelPool.get();
        }
        ReactorRabbitMQChannelPool channelPool = new ReactorRabbitMQChannelPool(connectionPool.getResilientConnection(),
            ReactorRabbitMQChannelPool.Configuration.DEFAULT, metricFactory, gaugeRegistry);
        channelPool.start();
        return channelPool;
    }

    @Provides
    @Named(TWP_INJECTION_KEY)
    Sender provideTwpSender(@Named(TWP_INJECTION_KEY) ReactorRabbitMQChannelPool channelPool) {
        return channelPool.getSender();
    }

    @Provides
    @Named(TWP_INJECTION_KEY)
    ReceiverProvider provideTwpReceiverProvider(@Named(TWP_INJECTION_KEY) ReactorRabbitMQChannelPool channelPool) {
        return channelPool::createReceiver;
    }
}
