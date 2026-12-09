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

package com.linagora.tmail.activity;

import java.io.FileNotFoundException;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import org.apache.commons.configuration2.BaseConfiguration;
import org.apache.commons.configuration2.Configuration;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.backends.rabbitmq.RabbitMQConnectionFactory;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.apache.james.utils.PropertiesProvider;

import com.linagora.tmail.saas.rabbitmq.TWPCommonRabbitMQConfiguration;

import reactor.rabbitmq.RabbitFlux;
import reactor.rabbitmq.Sender;
import reactor.rabbitmq.SenderOptions;

/**
 * The connection {@link AccountActivityListener} publishes on: the RabbitMQ server shared with the other Twake Workplace
 * components, {@code twp.rabbitmq.uri} of {@code rabbitmq.properties}, or TMail's own one without it.
 */
@Singleton
public class AccountActivitySender {
    private static final String RABBITMQ_CONFIGURATION_NAME = "rabbitmq";

    private final SimpleConnectionPool connectionPool;
    private final Sender sender;

    @Inject
    public AccountActivitySender(RabbitMQConfiguration tmailRabbitMQConfiguration, PropertiesProvider propertiesProvider) throws ConfigurationException {
        this(TWPCommonRabbitMQConfiguration.from(rabbitMQProperties(propertiesProvider))
            .rabbitMQConfiguration(tmailRabbitMQConfiguration));
    }

    public AccountActivitySender(RabbitMQConfiguration rabbitMQConfiguration) {
        this.connectionPool = new SimpleConnectionPool(new RabbitMQConnectionFactory(rabbitMQConfiguration),
            SimpleConnectionPool.Configuration.DEFAULT);
        this.sender = RabbitFlux.createSender(new SenderOptions().connectionMono(connectionPool.getResilientConnection()));
    }

    private static Configuration rabbitMQProperties(PropertiesProvider propertiesProvider) throws ConfigurationException {
        try {
            return propertiesProvider.getConfiguration(RABBITMQ_CONFIGURATION_NAME);
        } catch (FileNotFoundException e) {
            return new BaseConfiguration();
        }
    }

    public Sender sender() {
        return sender;
    }

    @PreDestroy
    public void close() {
        sender.close();
        connectionPool.close();
    }
}
