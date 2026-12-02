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

package com.linagora.tmail.dav;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.apache.commons.lang3.StringUtils;
import org.apache.james.core.MailAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.fge.lambdas.Throwing;
import com.linagora.tmail.dav.request.CardDavCreationObjectRequest;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpHeaderNames;
import reactor.core.publisher.Mono;
import reactor.netty.ByteBufMono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.HttpClientResponse;

public class CardDavClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(CardDavClient.class);
    private static final String COLLECTED_ADDRESS_BOOK_PATH = "/addressbooks/%s/collected/%s.vcf";
    private static final String CONTENT_TYPE_VCARD = "application/vcard";
    private static final String CONTACTS_BY_EMAIL_PATH = "/contacts/%s.json?email=%s";
    private static final String MAILTO_PREFIX = "mailto:";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final HttpClient client;

    CardDavClient(HttpClient client) {
        this.client = client;
    }

    public Mono<Boolean> existsCollectedContact(OpenPaaSUserId userId, DavUid collectedId) {
        return client.get()
            .uri(String.format(COLLECTED_ADDRESS_BOOK_PATH, userId.value(), collectedId.value()))
            .responseSingle((response, byteBufMono) -> handleContactExistsResponse(response, byteBufMono, userId, collectedId));
    }

    /**
     * A contact is known when one of the user's address books, the collected one included, holds its address.
     * A failure to look it up counts as unknown: the contact is then collected.
     */
    public Mono<Boolean> isKnownContact(OpenPaaSUserId userId, CardDavCreationObjectRequest request) {
        MailAddress address = request.email().value();
        String email = URLEncoder.encode(address.asString(), StandardCharsets.UTF_8);
        return client.get()
            .uri(String.format(CONTACTS_BY_EMAIL_PATH, userId.value(), email))
            .responseSingle((response, content) -> switch (response.status().code()) {
                case 200 -> content.asString(StandardCharsets.UTF_8);
                default -> DavClientHelper.<String>unexpectedStatus(response, content,
                    "looking up the contacts of userId: %s by email".formatted(userId.value()));
            })
            .map(Throwing.function(json -> holdsAddress(json, address)))
            .onErrorResume(error -> {
                LOGGER.warn("Could not look up the contacts of user {} for {}, considering it unknown", userId.value(), address.asString(), error);
                return Mono.just(false);
            });
    }

    // An esn-sabre without the email lookup ignores the parameter and lists contacts: keep only the vCards with an EMAIL equal to the address
    private static boolean holdsAddress(String json, MailAddress address) throws JsonProcessingException {
        return elements(OBJECT_MAPPER.readTree(json).path("_embedded").path("dav:item"))
            .flatMap(item -> elements(item.path("data").path(1)))
            .filter(property -> property.path(0).asText().equalsIgnoreCase("email"))
            .flatMap(property -> elements(property).skip(3))
            .map(value -> StringUtils.removeStartIgnoreCase(value.asText().trim(), MAILTO_PREFIX))
            .anyMatch(value -> value.equalsIgnoreCase(address.asString()));
    }

    private static Stream<JsonNode> elements(JsonNode node) {
        return StreamSupport.stream(node.spliterator(), false);
    }

    private Mono<Boolean> handleContactExistsResponse(HttpClientResponse response, ByteBufMono responseContent, OpenPaaSUserId userId, DavUid collectedId) {
        return switch (response.status().code()) {
            case 200 -> Mono.just(true);
            case 404 -> Mono.just(false);
            default -> DavClientHelper.unexpectedStatus(response, responseContent,
                "checking contact exists for userId: %s and collectedId: %s".formatted(userId.value(), collectedId.value()));
        };
    }

    public Mono<Void> createCollectedContact(OpenPaaSUserId userId, CardDavCreationObjectRequest request) {
        return putCollectedContact(userId, request.uid(), request.toVCard().getBytes(StandardCharsets.UTF_8));
    }

    public Mono<Void> putCollectedContact(OpenPaaSUserId userId, DavUid vcardUid, byte[] vcardPayload) {
        return client.headers(headers -> headers.add(HttpHeaderNames.CONTENT_TYPE, CONTENT_TYPE_VCARD))
            .put()
            .uri(String.format(COLLECTED_ADDRESS_BOOK_PATH, userId.value(), vcardUid.value()))
            .send(Mono.just(Unpooled.wrappedBuffer(vcardPayload)))
            .responseSingle((response, byteBufMono) -> handleContactCreationResponse(response, byteBufMono, userId, vcardUid));
    }

    private Mono<Void> handleContactCreationResponse(HttpClientResponse response, ByteBufMono responseContent, OpenPaaSUserId userId, DavUid vcardUid) {
        return switch (response.status().code()) {
            case 201 -> Mono.empty();
            case 204 -> {
                LOGGER.info("Contact for user {} and collected id {} already exists", userId.value(), vcardUid.value());
                yield Mono.empty();
            }
            default -> DavClientHelper.unexpectedStatus(response, responseContent,
                "creating contact for user: %s and collected id: %s".formatted(userId.value(), vcardUid.value()));
        };
    }
}