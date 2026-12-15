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
 *******************************************************************/

package com.linagora.tmail.rspamd;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.apache.james.rspamd.client.RspamdClientConfiguration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.netty.handler.codec.http.QueryStringEncoder;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

/**
 * Reads the routes of the tmail controller plugin of Rspamd (docker/tmail.lua), shipped in the
 * linagora/rspamd image.
 */
public class RspamdPluginClient {
    /**
     * Rspamd holds no per user Bayes for James to change: its setup does not use it. The operation can be skipped.
     */
    public abstract static class UnsupportedByRspamdException extends RuntimeException {
        UnsupportedByRspamdException(String message) {
            super(message);
        }
    }

    public static class PluginNotInstalledException extends UnsupportedByRspamdException {
        public PluginNotInstalledException() {
            super("The tmail plugin of Rspamd is not installed: use the linagora/rspamd image");
        }
    }

    public static class PerUserBayesDisabledException extends UnsupportedByRspamdException {
        public PerUserBayesDisabledException() {
            super("Rspamd does not use per user Bayes: set per_user = true in its Bayes classifier");
        }
    }

    // The setup of Rspamd prevents the operation while the Bayes of the user may exist: it fails rather than being skipped
    public static class EnablePasswordRequiredException extends RuntimeException {
        public EnablePasswordRequiredException() {
            super("Rspamd refuses the password to change its Bayes: configure the enable_password of its controller");
        }
    }

    public static class ShardedRenameException extends RuntimeException {
        public ShardedRenameException() {
            super("Rspamd shards its Bayes over several Redis servers, and the two users are on different ones");
        }
    }

    /**
     * Rspamd stopped answering after it changed part of the Bayes of a user: the operation is not done, and must not
     * be skipped like an operation Rspamd refuses upfront.
     */
    public static class IncompleteBayesOperationException extends RuntimeException {
        public IncompleteBayesOperationException(Throwable cause) {
            super("Rspamd stopped in the middle of a change of the per user Bayes: " + cause.getMessage(), cause);
        }
    }

    public static final String BAYES_ENDPOINT = "/plugins/tmail/bayes";
    public static final String BAYES_DELETE_ENDPOINT = "/plugins/tmail/bayes_delete";
    public static final String BAYES_RENAME_ENDPOINT = "/plugins/tmail/bayes_rename";
    private static final String FIRST_CURSOR = "0";

    // Where a SCAN of the tokens of a user stands, and the Redis server it runs on: done once Rspamd answers the first
    // cursor again
    private record Slice(String cursor, String pending, String server) {
        static final Slice FIRST = new Slice(FIRST_CURSOR, "", "");

        boolean last() {
            return cursor.equals(FIRST_CURSOR);
        }
    }
    private static final int OK = 200;
    private static final int NOT_FOUND = 404;
    private static final int CONFLICT = 409;
    private static final int FORBIDDEN = 403;
    private static final int NOT_IMPLEMENTED = 501;
    private static final Map<Integer, Supplier<RuntimeException>> SLICE_FAILURES = Map.of(
        NOT_FOUND, PluginNotInstalledException::new,
        CONFLICT, PerUserBayesDisabledException::new,
        FORBIDDEN, EnablePasswordRequiredException::new,
        NOT_IMPLEMENTED, ShardedRenameException::new);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final boolean perUserBayes;

    @Inject
    public RspamdPluginClient(RspamdClientConfiguration configuration) {
        this.httpClient = HttpClient.create()
            .disableRetry(true)
            .responseTimeout(Duration.ofSeconds(configuration.getTimeout().orElse(RspamdClientConfiguration.DEFAULT_TIMEOUT_IN_SECONDS)))
            .baseUrl(configuration.getUrl().toString())
            .headers(headers -> headers.add("Password", configuration.getPassword()));
        this.objectMapper = new ObjectMapper();
        this.perUserBayes = configuration.usePerUserBayes();
    }

    /**
     * Whether James is configured to use the per user Bayes of Rspamd (perUserBayes in rspamd.properties).
     */
    public boolean usesPerUserBayes() {
        return perUserBayes;
    }

    public Mono<BayesStatistics> bayes(Username username) {
        QueryStringEncoder uri = new QueryStringEncoder(BAYES_ENDPOINT);
        uri.addParam("user", username.asString());

        return httpClient.get()
            .uri(uri.toString())
            .responseSingle((response, body) -> body.asString()
                .defaultIfEmpty("")
                .map(content -> switch (response.status().code()) {
                    case OK -> parseBayes(content);
                    case NOT_FOUND -> throw new PluginNotInstalledException();
                    case CONFLICT -> throw new PerUserBayesDisabledException();
                    default -> throw new IllegalStateException("Rspamd answered " + response.status().code() + ": " + content);
                }));
    }

    /**
     * Deletes the per user Bayes of a user: its statistics and its tokens, a slice of the Redis keys per call.
     */
    public Mono<Void> deleteBayes(Username username) {
        return slices(slice -> {
            QueryStringEncoder uri = new QueryStringEncoder(BAYES_DELETE_ENDPOINT);
            uri.addParam("user", username.asString());
            return uri;
        });
    }

    /**
     * Merges the per user Bayes of a user into the one of another, a slice of the Redis keys per call.
     */
    public Mono<Void> renameBayes(Username oldUsername, Username newUsername) {
        return slices(slice -> {
            QueryStringEncoder uri = new QueryStringEncoder(BAYES_RENAME_ENDPOINT);
            uri.addParam("user", oldUsername.asString());
            uri.addParam("new_user", newUsername.asString());
            return uri;
        });
    }

    // Rspamd may refuse the first slice, before changing anything: the caller can then skip the operation. Once a
    // slice is done, a refusal leaves the operation half done.
    private Mono<Void> slices(Function<Slice, QueryStringEncoder> endpoint) {
        return slice(endpoint, Slice.FIRST)
            .expand(slice -> slice.last() ? Mono.empty() : continuation(endpoint, slice))
            .then();
    }

    private Mono<Slice> continuation(Function<Slice, QueryStringEncoder> endpoint, Slice slice) {
        return slice(endpoint, slice)
            .onErrorMap(UnsupportedByRspamdException.class, IncompleteBayesOperationException::new);
    }

    private Mono<Slice> slice(Function<Slice, QueryStringEncoder> endpoint, Slice slice) {
        QueryStringEncoder uri = endpoint.apply(slice);
        uri.addParam("cursor", slice.cursor());
        uri.addParam("pending", slice.pending());
        uri.addParam("server", slice.server());

        return httpClient.post()
            .uri(uri.toString())
            .responseSingle((response, body) -> body.asString()
                .defaultIfEmpty("")
                .map(content -> toSlice(response.status().code(), content)));
    }

    private Slice toSlice(int status, String content) {
        if (status == OK) {
            return parseSlice(content);
        }
        throw sliceFailure(status, content);
    }

    private RuntimeException sliceFailure(int status, String content) {
        return Optional.ofNullable(SLICE_FAILURES.get(status))
            .<RuntimeException>map(Supplier::get)
            .orElseGet(() -> new IllegalStateException("Rspamd answered " + status + ": " + content));
    }

    private Slice parseSlice(String content) {
        try {
            JsonNode json = objectMapper.readTree(content);
            String cursor = requiredText(json, "cursor");
            // The last slice may omit the pending key, as there is none
            String pending = cursor.equals(FIRST_CURSOR) ? json.path("pending").asText("") : requiredText(json, "pending");
            return new Slice(cursor, pending, json.path("server").asText(""));
        } catch (Exception e) {
            throw new IllegalStateException("Unexpected answer of Rspamd: " + content, e);
        }
    }

    private static String requiredText(JsonNode json, String field) {
        JsonNode value = json.path(field);
        if (!value.isTextual() || (field.equals("cursor") && value.asText().isEmpty())) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value.asText();
    }

    private static long requiredNumber(JsonNode json, String field) {
        JsonNode value = json.path(field);
        if (!value.isIntegralNumber()) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value.asLong();
    }

    private BayesStatistics parseBayes(String content) {
        try {
            JsonNode json = objectMapper.readTree(content);
            return new BayesStatistics(requiredNumber(json, "learns_spam"),
                requiredNumber(json, "learns_ham"),
                Optional.of(json.path("min_learns"))
                    .filter(JsonNode::isNumber)
                    .map(JsonNode::asInt));
        } catch (Exception e) {
            throw new IllegalStateException("Unexpected answer of Rspamd: " + content, e);
        }
    }
}
