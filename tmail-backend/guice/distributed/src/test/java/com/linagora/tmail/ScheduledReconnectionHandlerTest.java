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

package com.linagora.tmail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.james.backends.rabbitmq.RabbitMQExtension;
import org.apache.james.backends.rabbitmq.SimpleConnectionPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.rabbitmq.client.Channel;

import reactor.core.publisher.Mono;

class ScheduledReconnectionHandlerTest {
    private static final String QUEUE_WITHOUT_CONSUMERS = "queue-without-consumers";
    private static final Duration INTERVAL = Duration.ofSeconds(1);
    private static final Duration SLOW_RESTART = Duration.ofSeconds(3);

    @RegisterExtension
    static RabbitMQExtension rabbitMQExtension = RabbitMQExtension.singletonRabbitMQ()
        .isolationPolicy(RabbitMQExtension.IsolationPolicy.STRONG);

    private final AtomicInteger restarts = new AtomicInteger();
    private ScheduledReconnectionHandler scheduledReconnectionHandler;

    @BeforeEach
    void setUp() throws Exception {
        try (Channel channel = rabbitMQExtension.getConnectionPool().getResilientConnection().block().createChannel()) {
            channel.queueDeclare(QUEUE_WITHOUT_CONSUMERS, true, false, false, ImmutableMap.of());
        }
        SimpleConnectionPool.ReconnectionHandler slowRestart = connection -> Mono.fromRunnable(restarts::incrementAndGet)
            .then(Mono.delay(SLOW_RESTART))
            .then();

        scheduledReconnectionHandler = new ScheduledReconnectionHandler(ImmutableSet.of(slowRestart),
            rabbitMQExtension.getRabbitMQ().getConfiguration(),
            rabbitMQExtension.getConnectionPool(),
            new ScheduledReconnectionHandler.ScheduledReconnectionHandlerConfiguration(true, INTERVAL),
            ImmutableSet.of(QUEUE_WITHOUT_CONSUMERS));
    }

    @AfterEach
    void tearDown() {
        scheduledReconnectionHandler.stop();
    }

    @Test
    void checksShouldGoOnAfterARestartSlowerThanTheInterval() {
        scheduledReconnectionHandler.start();

        await().atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> assertThat(restarts.get()).isGreaterThanOrEqualTo(3));
    }
}
