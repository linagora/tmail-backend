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

import java.net.URI;
import java.util.List;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.commons.lang3.StringUtils;
import org.apache.james.backends.rabbitmq.RabbitMQConfiguration;
import org.apache.james.util.Host;

import com.github.fge.lambdas.Throwing;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.linagora.tmail.AmqpUri;

public record TWPCommonRabbitMQConfiguration(Optional<List<AmqpUri>> amqpUri,
                                             Optional<URI> managementUri,
                                             boolean quorumQueuesBypass) {
    private static final String TWP_RABBITMQ_URI_PROPERTY = "twp.rabbitmq.uri";
    private static final String TWP_MANAGEMENT_URI_PROPERTY = "twp.rabbitmq.management.uri";
    private static final String TWP_QUEUES_QUORUM_BYPASS_PROPERTY = "twp.queues.quorum.bypass";
    public static final boolean TWP_QUEUES_QUORUM_BYPASS_DISABLED = false;

    public static TWPCommonRabbitMQConfiguration from(Configuration rabbitMQConfiguration) {
        Optional<URI> managementUri = Optional.ofNullable(rabbitMQConfiguration.getString(TWP_MANAGEMENT_URI_PROPERTY, null))
            .filter(StringUtils::isNotBlank)
            .map(Throwing.function(TWPCommonRabbitMQConfiguration::parseURI));
        boolean quorumQueuesBypass = rabbitMQConfiguration.getBoolean(TWP_QUEUES_QUORUM_BYPASS_PROPERTY, TWP_QUEUES_QUORUM_BYPASS_DISABLED);

        return new TWPCommonRabbitMQConfiguration(readTWPRabbitMqUris(rabbitMQConfiguration), managementUri, quorumQueuesBypass);
    }

    /**
     * The RabbitMQ server shared with the other Twake Workplace components: the one of {@code twp.rabbitmq.uri}, its
     * vhost included, with the other settings of {@code rabbitmq.properties}. Without {@code twp.rabbitmq.uri}, TMail's own.
     */
    public RabbitMQConfiguration rabbitMQConfiguration(RabbitMQConfiguration tmailRabbitMQConfiguration) {
        return amqpUri
            .map(uris -> withTwpAmqpUris(tmailRabbitMQConfiguration, uris))
            .orElse(tmailRabbitMQConfiguration);
    }

    private RabbitMQConfiguration withTwpAmqpUris(RabbitMQConfiguration tmailRabbitMQConfiguration, List<AmqpUri> uris) {
        return uris.getFirst()
            .toRabbitMqConfiguration(tmailRabbitMQConfiguration, managementUri)
            .hosts(uris.stream()
                .map(uri -> Host.from(uri.getUri().getHost(), uri.getPort()))
                .collect(ImmutableList.toImmutableList()))
            .build();
    }

    private static Optional<List<AmqpUri>> readTWPRabbitMqUris(Configuration rabbitConfiguration) {
        String rabbitMqUri = rabbitConfiguration.getString(TWP_RABBITMQ_URI_PROPERTY);
        if (StringUtils.isBlank(rabbitMqUri)) {
            return Optional.empty();
        }

        try {
            return Optional.of(Splitter.on(',').trimResults()
                .splitToStream(rabbitMqUri)
                .map(AmqpUri::from)
                .collect(ImmutableList.toImmutableList()));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid Twake RabbitMQ URI in rabbitmq.properties");
        }
    }

    private static URI parseURI(String uri) {
        try {
            return URI.create(uri);
        } catch (Exception e) {
            throw new IllegalArgumentException("You need to specify a valid URI", e);
        }
    }
}
