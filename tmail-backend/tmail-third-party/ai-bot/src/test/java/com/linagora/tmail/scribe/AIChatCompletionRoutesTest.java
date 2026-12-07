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

package com.linagora.tmail.scribe;

import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.requestSpecification;
import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.apache.http.HttpStatus.SC_BAD_REQUEST;
import static org.apache.http.HttpStatus.SC_INTERNAL_SERVER_ERROR;
import static org.apache.http.HttpStatus.SC_OK;
import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.apache.james.jmap.JMAPTestingConstants.ALICE;
import static org.apache.james.jmap.JMAPTestingConstants.ALICE_PASSWORD;
import static org.apache.james.jmap.rfc8621.contract.Fixture.authScheme;
import static org.apache.james.jmap.rfc8621.contract.Fixture.baseRequestSpecBuilder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Username;
import org.apache.james.jmap.http.UserCredential;
import org.apache.james.utils.DataProbeImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.google.inject.util.Modules;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.common.AIBaseModule;
import com.linagora.tmail.module.LinagoraTestJMAPServerModule;
import com.linagora.tmail.saas.api.SaaSAccountRepository;
import com.linagora.tmail.saas.api.memory.MemorySaaSAccountRepository;
import com.linagora.tmail.saas.filter.SaaSPayingUser;
import com.linagora.tmail.saas.model.SaaSAccount;

import io.restassured.specification.RequestSpecification;
import reactor.core.publisher.Mono;

class AIChatCompletionRoutesTest {
    private static final String JMAP_CHAT_COMPLETIONS_ENDPOINT = "/ai/v1/chat/completions";
    private static final int TOO_MANY_REQUESTS = 429;
    static final String DOMAIN = "domain.tld";
    static final String PASSWORD = "secret";
    private static final Username PAYING_USER = Username.fromLocalPartWithDomain("paying", DOMAIN);
    private static final Username NON_PAYING_USER = Username.fromLocalPartWithDomain("nonpaying", DOMAIN);
    private static final Username USER_WITH_NO_SAAS = Username.fromLocalPartWithDomain("no-saas", DOMAIN);

    private static final MemorySaaSAccountRepository SAAS_REPOSITORY = new MemorySaaSAccountRepository();
    @RegisterExtension
    static WireMockAiServerExtension wireMockRagServerExtension = new WireMockAiServerExtension();

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
            MemoryConfiguration.builder()
                .workingDirectory(tmpDir)
                .configurationFromClasspath()
                .usersRepository(DEFAULT)
                .build())
            .server(configuration -> MemoryServer.createServer(configuration)
                .overrideWith(new LinagoraTestJMAPServerModule())
                .overrideWith(Modules.override(new AIBaseModule())
                    .with(binder -> {
                        binder.bind(ApplyWhenFilter.class).toInstance(new SaaSPayingUser(SAAS_REPOSITORY));
                        binder.bind(SaaSAccountRepository.class).toInstance(SAAS_REPOSITORY);
                    })))
            .extension(wireMockRagServerExtension)
            .build();

    @BeforeEach
    void setUp(GuiceJamesServer jamesServer) throws Exception {
        jamesServer.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(PAYING_USER.asString(), PASSWORD)
            .addUser(NON_PAYING_USER.asString(), PASSWORD)
            .addUser(USER_WITH_NO_SAAS.asString(), PASSWORD);

        Mono.from(SAAS_REPOSITORY.upsertSaasAccount(PAYING_USER, new SaaSAccount(true, true))).block();
        Mono.from(SAAS_REPOSITORY.upsertSaasAccount(NON_PAYING_USER, new SaaSAccount(true, false))).block();

        requestSpecification = baseRequestSpecBuilder(jamesServer)
            .setBasePath(JMAP_CHAT_COMPLETIONS_ENDPOINT)
            .setAuth(authScheme(new UserCredential(PAYING_USER, PASSWORD)))
            .build();
    }

    @Test
    void jmapAiChatCompletionsRouteShouldForwardPayloadAndHeadersAndReturnExactResponse() {
        String resultBody = """
            {
              "id": "1234",
              "choices": [
                {
                  "finish_reason": "stop",
                  "index": 0,
                  "message": {
                    "content": "The glass green worm around Anvers"
                  }
                }
              ]
            }
            """;

        wireMockRagServerExtension.setChatCompletionResponse(200, resultBody);

        String incomingPayload = """
            {
               "messages" : [
                 {"role": "system", "content": "You are a translator."},
                 {"role": "user", "content": "Translate this text:"},
                 {"role": "user", "content": "Le ver vert en verre vers Anvers"}
               ],
                "metadata": {
                 "action": "translate"
               },
               "stream": false
            }""";

        String response = given()
            .body(incomingPayload)
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .header("Access-Control-Allow-Origin", "*")
            .contentType("application/json")
            .extract()
            .body()
            .jsonPath()
            .prettify();

        assertThatJson(response).isEqualTo(resultBody);
    }

    @Test
    void jmapAiChatCompletionsRouteShouldNameTheAuthenticatedUserAndTheScribeServiceInTheRelayedRequest() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        given()
            .body("""
                {
                  "messages": [{"role": "user", "content": "Translate this text:"}],
                  "user": "email:mallory@domain.tld",
                  "metadata": {
                    "action": "translate",
                    "service_detail": "mail.classifier",
                    "initiator": "system"
                  }
                }""")
        .when()
            .post()
        .then()
            .statusCode(SC_OK);

        wireMockRagServerExtension.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withHeader("x-litellm-customer-id", WireMock.equalTo("email:paying@domain.tld"))
            .withRequestBody(equalToJson("""
                {
                  "messages": [{"role": "user", "content": "Translate this text:"}],
                  "metadata": {
                    "action": "translate",
                    "service_detail": "mail.scribe",
                    "initiator": "user"
                  }
                }""")));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldNotRelayTheUserHeaderTheClientSent() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        given()
            .header("x-litellm-customer-id", "email:mallory@" + DOMAIN)
            .body("""
                {"messages": [{"role": "user", "content": "Translate this text:"}]}""")
        .when()
            .post()
        .then()
            .statusCode(SC_OK);

        List<LoggedRequest> relayedRequests = wireMockRagServerExtension.findAll(postRequestedFor(urlEqualTo("/v1/chat/completions")));
        assertThat(relayedRequests).hasSize(1);
        assertThat(relayedRequests.get(0).getHeaders().getHeader("x-litellm-customer-id").values())
            .containsExactly("email:" + PAYING_USER.asString());
    }

    private void assertThatTheBodyIsRejectedAndNotRelayed(byte[] body) {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        given()
            .body(body)
        .when()
            .post()
        .then()
            .statusCode(SC_BAD_REQUEST)
            .contentType("application/json");

        wireMockRagServerExtension.verify(0, postRequestedFor(urlEqualTo("/v1/chat/completions")));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectABodyThatIsNotAJsonObject() {
        assertThatTheBodyIsRejectedAndNotRelayed("{bad_payload}".getBytes(StandardCharsets.UTF_8));
        assertThatTheBodyIsRejectedAndNotRelayed("[1, 2]".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectAnEmptyBody() {
        assertThatTheBodyIsRejectedAndNotRelayed(new byte[0]);
    }

    @Test
    void jmapAiChatCompletionsRouteShouldReturnExactErrorResponses() {
        String resultBody = """
            {
              "details": "Internal server error..."
            }
            """;

        String incomingPayload = """
            {"messages": [{"role": "user", "content": "Translate this text:"}]}""";

        wireMockRagServerExtension.setChatCompletionResponse(500, resultBody);

        String response = given()
            .body(incomingPayload)
        .when()
            .post()
        .then()
            .statusCode(SC_INTERNAL_SERVER_ERROR)
            .contentType("application/json")
            .extract()
            .body()
            .jsonPath()
            .prettify();

        assertThatJson(response).isEqualTo(resultBody);
    }

    /**
     * A streamed chat completion that the gateway refuses for the week: the Scribe client reads the window, when it resets
     * and how long to wait from the answer of the gateway, which the route does not touch.
     */
    @Test
    void jmapAiChatCompletionsRouteShouldRelayTheQuotaRefusalOfTheGatewayAsItIs() {
        wireMockRagServerExtension.setQuotaRefusalResponse("week", "2026-12-13T23:00:00Z", 291600);

        String response = given()
            .body("""
                {"messages": [{"role": "user", "content": "Translate this text:"}], "stream": true}""")
        .when()
            .post()
        .then()
            .statusCode(TOO_MANY_REQUESTS)
            .header("Retry-After", "291600")
            .contentType("application/json")
            .extract()
            .body()
            .asString();

        assertThatJson(response).isEqualTo("""
            {
              "error": {
                "message": "AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z.",
                "type": "ai_quota_exceeded",
                "param": null,
                "code": "429",
                "provider_specific_fields": {
                  "window": "week",
                  "resets_at": "2026-12-13T23:00:00Z"
                }
              }
            }""");
    }

    @Test
    void jmapAiChatCompletionsRouteShouldReturnErrorWhenWrongAuth(GuiceJamesServer jamesServer) {
        String incomingPayload = "{test_wrong_auth}";

        RequestSpecification requestSpecification = baseRequestSpecBuilder(jamesServer)
            .setBasePath(JMAP_CHAT_COMPLETIONS_ENDPOINT)
            .setAuth(authScheme(new UserCredential(ALICE, ALICE_PASSWORD)))
            .build();

        given(requestSpecification)
            .body(incomingPayload)
        .when()
            .post()
        .then()
            .statusCode(SC_UNAUTHORIZED)
            .contentType("application/json");
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectUserWhithNoSaasAccount(GuiceJamesServer jamesServer) {
        String incomingPayload = "{test_wrong_auth}";

        RequestSpecification requestSpecification = baseRequestSpecBuilder(jamesServer)
            .setBasePath(JMAP_CHAT_COMPLETIONS_ENDPOINT)
            .setAuth(authScheme(new UserCredential(USER_WITH_NO_SAAS, PASSWORD)))
            .build();

        given(requestSpecification)
            .body(incomingPayload)
            .when()
            .post()
            .then()
            .statusCode(SC_UNAUTHORIZED)
            .contentType("application/json");
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectNonPayingUser(GuiceJamesServer jamesServer) {
        String incomingPayload = "{test_wrong_auth}";

        RequestSpecification requestSpecification = baseRequestSpecBuilder(jamesServer)
            .setBasePath(JMAP_CHAT_COMPLETIONS_ENDPOINT)
            .setAuth(authScheme(new UserCredential(NON_PAYING_USER, PASSWORD)))
            .build();

        given(requestSpecification)
            .body(incomingPayload)
            .when()
            .post()
            .then()
            .statusCode(SC_UNAUTHORIZED)
            .contentType("application/json")
            .body("detail", equalTo("User is not eligible for AI chat completion"));
    }
}
