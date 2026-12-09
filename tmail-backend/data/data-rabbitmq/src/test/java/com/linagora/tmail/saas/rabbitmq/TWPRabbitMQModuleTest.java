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
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.configuration2.PropertiesConfiguration;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.backends.rabbitmq.ReactorRabbitMQChannelPool;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.apache.james.metrics.api.GaugeRegistry;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.metrics.api.NoopGaugeRegistry;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.utils.PropertiesProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.Key;
import com.google.inject.Provides;
import com.google.inject.name.Names;
import com.linagora.tmail.AmqpUserInfo;

class TWPRabbitMQModuleTest {
    private PropertiesProvider propertiesProvider;
    private AtomicInteger tmailRabbitMQConfigurationReads;
    private SimpleConnectionPool tmailConnectionPool;
    private ReactorRabbitMQChannelPool tmailChannelPool;

    @BeforeEach
    void setUp() throws Exception {
        propertiesProvider = mock(PropertiesProvider.class);
        when(propertiesProvider.getConfiguration("rabbitmq")).thenReturn(new PropertiesConfiguration());
        tmailRabbitMQConfigurationReads = new AtomicInteger();
        tmailConnectionPool = mock(SimpleConnectionPool.class);
        tmailChannelPool = mock(ReactorRabbitMQChannelPool.class);
    }

    @Test
    void installingTheModuleShouldNotCreateTheTWPConnection() {
        injector();

        verifyNoInteractions(propertiesProvider);
        assertThat(tmailRabbitMQConfigurationReads).hasValue(0);
    }

    @Test
    void injectingTheTWPConfigurationShouldResolveIt() throws Exception {
        injector().getInstance(Key.get(RabbitMQConfiguration.class, Names.named(TWP_INJECTION_KEY)));

        verify(propertiesProvider).getConfiguration("rabbitmq");
        assertThat(tmailRabbitMQConfigurationReads).hasValue(1);
    }

    @Test
    void twpPoolsShouldBeTheTMailOnesWithoutTWPRabbitMQUri() {
        Injector injector = injector();

        assertThat(injector.getInstance(Key.get(SimpleConnectionPool.class, Names.named(TWP_INJECTION_KEY))))
            .isSameAs(tmailConnectionPool);
        assertThat(injector.getInstance(Key.get(ReactorRabbitMQChannelPool.class, Names.named(TWP_INJECTION_KEY))))
            .isSameAs(tmailChannelPool);
    }

    @Test
    void twpPoolsShouldBeTheirOwnWithTWPRabbitMQUri() throws Exception {
        PropertiesConfiguration rabbitMQProperties = new PropertiesConfiguration();
        rabbitMQProperties.addProperty("twp.rabbitmq.uri", "amqp://twp:secret@twp-rabbitmq:5672/twp");
        when(propertiesProvider.getConfiguration("rabbitmq")).thenReturn(rabbitMQProperties);
        Injector injector = injector();

        assertThat(injector.getInstance(Key.get(SimpleConnectionPool.class, Names.named(TWP_INJECTION_KEY))))
            .isNotSameAs(tmailConnectionPool);
        assertThat(injector.getInstance(Key.get(ReactorRabbitMQChannelPool.class, Names.named(TWP_INJECTION_KEY))))
            .isNotSameAs(tmailChannelPool);
    }

    // As GuiceJamesServer does: Guice.createInjector, default stage
    private Injector injector() {
        return Guice.createInjector(new TWPRabbitMQModule(), new AbstractModule() {
            @Override
            protected void configure() {
                bind(PropertiesProvider.class).toInstance(propertiesProvider);
                bind(MetricFactory.class).toInstance(new RecordingMetricFactory());
                bind(GaugeRegistry.class).toInstance(new NoopGaugeRegistry());
                bind(SimpleConnectionPool.class).toInstance(tmailConnectionPool);
                bind(ReactorRabbitMQChannelPool.class).toInstance(tmailChannelPool);
            }

            @Provides
            RabbitMQConfiguration tmailRabbitMQConfiguration() {
                tmailRabbitMQConfigurationReads.incrementAndGet();
                return RabbitMQConfiguration.builder()
                    .amqpUri(URI.create("amqp://localhost:1"))
                    .managementUri(URI.create("http://localhost:2"))
                    .managementCredentials(new AmqpUserInfo("guest", "guest").asManagementCredentials())
                    .build();
            }
        });
    }
}
