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
import java.util.Optional;

import org.apache.james.core.Username;

import com.google.common.base.CharMatcher;
import com.google.common.base.Preconditions;
import com.google.common.collect.ImmutableMap;

/**
 * Identifies a model call for the deployment's AI gateway (LiteLLM): whom the call is counted against,
 * which kind of call it is and whether a person asked for it.
 */
public record AiCall(Username user, Kind kind) {
    public static final String CUSTOMER_ID_HEADER = "x-litellm-customer-id";
    public static final String SERVICE_DETAIL_HEADER = "x-twake-service-detail";
    public static final String INITIATOR_HEADER = "x-twake-initiator";
    public static final String USER_FIELD = "user";
    public static final String METADATA_FIELD = "metadata";
    public static final String SERVICE_DETAIL_METADATA_KEY = "service_detail";
    public static final String INITIATOR_METADATA_KEY = "initiator";

    private static final String EMAIL_CUSTOMER_PREFIX = "email:";
    private static final CharMatcher HEADER_VALUE_CHARS = CharMatcher.inRange(' ', '~');

    public enum Initiator {
        SYSTEM("system"),
        USER("user");

        private final String value;

        Initiator(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }
    }

    /**
     * The value of a kind is the service detail the gateway counts the call under: {@code mail.<feature>}.
     */
    public enum Kind {
        MAIL_CLASSIFIER("mail.classifier", Initiator.SYSTEM),
        REPLY_SUGGESTION("mail.suggestion", Initiator.USER),
        SCRIBE("mail.scribe", Initiator.USER),
        BOT("mail.bot", Initiator.USER);

        private final String value;
        private final Initiator initiator;

        Kind(String value, Initiator initiator) {
            this.value = value;
            this.initiator = initiator;
        }

        public String value() {
            return value;
        }

        public Initiator initiator() {
            return initiator;
        }
    }

    public AiCall {
        Preconditions.checkNotNull(user, "'user' is mandatory");
        Preconditions.checkNotNull(kind, "'kind' is mandatory");
    }

    public static AiCall mailClassifier(Username user) {
        return new AiCall(user, Kind.MAIL_CLASSIFIER);
    }

    public static AiCall replySuggestion(Username user) {
        return new AiCall(user, Kind.REPLY_SUGGESTION);
    }

    public static AiCall scribe(Username user) {
        return new AiCall(user, Kind.SCRIBE);
    }

    public static AiCall bot(Username user) {
        return new AiCall(user, Kind.BOT);
    }

    public String customerId() {
        return EMAIL_CUSTOMER_PREFIX + user.asString();
    }

    public Map<String, String> metadata() {
        return ImmutableMap.of(
            SERVICE_DETAIL_METADATA_KEY, kind.value(),
            INITIATOR_METADATA_KEY, kind.initiator().value());
    }

    /**
     * langchain4j 0.36 can not set the request body's {@code metadata}: the kind and initiator of the call
     * are also carried by headers, so that the gateway gets them for every call.
     *
     * <p>HTTP clients reject non ASCII header values: the customer id of a user with an internationalized
     * address is then only carried by the request body's {@code user}.</p>
     */
    public Map<String, String> headers() {
        ImmutableMap.Builder<String, String> headers = ImmutableMap.builder();
        customerIdHeaderValue().ifPresent(customerId -> headers.put(CUSTOMER_ID_HEADER, customerId));
        return headers
            .put(SERVICE_DETAIL_HEADER, kind.value())
            .put(INITIATOR_HEADER, kind.initiator().value())
            .build();
    }

    private Optional<String> customerIdHeaderValue() {
        return Optional.of(customerId())
            .filter(HEADER_VALUE_CHARS::matchesAllOf);
    }
}
