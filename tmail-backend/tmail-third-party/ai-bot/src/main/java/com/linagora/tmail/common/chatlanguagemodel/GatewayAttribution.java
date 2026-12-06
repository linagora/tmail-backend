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

package com.linagora.tmail.common.chatlanguagemodel;

import java.util.Map;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.base.Preconditions;
import com.google.common.base.Strings;

/**
 * Who a model call is for and which feature makes it, as the gateway in front of the models wants to be told
 * (a LiteLLM gateway, for instance, reads the user from the header {@code x-litellm-customer-id} or from the field
 * {@code user} of the body).
 *
 * <p>This is the only place that knows the names of the keys sent to the gateway.</p>
 */
public record GatewayAttribution(AiService service, String userAddress) {
    private static final String CUSTOMER_ID_HEADER = "x-litellm-customer-id";
    private static final String USER_FIELD = "user";
    private static final String METADATA_FIELD = "metadata";
    private static final String SERVICE_DETAIL_KEY = "service_detail";
    private static final String INITIATOR_KEY = "initiator";
    private static final String EMAIL_IDENTIFIER_PREFIX = "email:";

    public GatewayAttribution {
        Preconditions.checkNotNull(service);
        Preconditions.checkArgument(!Strings.isNullOrEmpty(userAddress), "The user of a model call must be known");
    }

    public static GatewayAttribution of(AiService service, Username user) {
        return new GatewayAttribution(service, user.asString());
    }

    public static GatewayAttribution of(AiService service, MailAddress address) {
        return new GatewayAttribution(service, address.asString());
    }

    /**
     * The headers to add to the request. Empty when the user cannot be named in a header, see {@link #applyTo(ObjectNode)}.
     */
    public Map<String, String> headers() {
        if (userGoesInTheHeader()) {
            return Map.of(CUSTOMER_ID_HEADER, typedUserIdentifier());
        }
        return Map.of();
    }

    /**
     * Names the user and the service in the body of a chat completion request, replacing what the body says about them:
     * the {@code user} the client sent is dropped, and the keys of the {@code metadata} that name the service and its
     * initiator are overwritten. The other keys of the {@code metadata} are kept.
     *
     * <p>The user goes in the header, see {@link #headers()}. When a header cannot carry the address (anything
     * but visible ASCII characters), it goes in the field {@code user} of the body instead.</p>
     */
    public ObjectNode applyTo(ObjectNode body) {
        body.remove(USER_FIELD);
        if (!userGoesInTheHeader()) {
            body.put(USER_FIELD, typedUserIdentifier());
        }

        JsonNode existingMetadata = body.get(METADATA_FIELD);
        ObjectNode metadata = existingMetadata instanceof ObjectNode existingObject
            ? existingObject
            : body.putObject(METADATA_FIELD);
        metadata.put(SERVICE_DETAIL_KEY, service.serviceDetail());
        metadata.put(INITIATOR_KEY, service.initiator().value());
        return body;
    }

    private String typedUserIdentifier() {
        return EMAIL_IDENTIFIER_PREFIX + userAddress;
    }

    private boolean userGoesInTheHeader() {
        return typedUserIdentifier().chars().allMatch(character -> character > ' ' && character < 0x7F);
    }
}
