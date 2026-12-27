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

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.requestSpecification;
import static jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;
import static net.javacrumbs.jsonunit.assertj.JsonAssertions.assertThatJson;
import static org.apache.http.HttpStatus.SC_BAD_REQUEST;
import static org.apache.http.HttpStatus.SC_INTERNAL_SERVER_ERROR;
import static org.apache.http.HttpStatus.SC_OK;
import static org.apache.http.HttpStatus.SC_REQUEST_TOO_LONG;
import static org.apache.http.HttpStatus.SC_TOO_MANY_REQUESTS;
import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.apache.james.jmap.JMAPTestingConstants.ALICE;
import static org.apache.james.jmap.JMAPTestingConstants.ALICE_PASSWORD;
import static org.apache.james.jmap.rfc8621.contract.Fixture.authScheme;
import static org.apache.james.jmap.rfc8621.contract.Fixture.baseRequestSpecBuilder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

import java.io.ByteArrayInputStream;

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
import com.github.tomakehurst.wiremock.http.Fault;
import com.google.inject.util.Modules;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.jmap.aibot.BoundedRequestBody;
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
    void jmapAiChatCompletionsRouteShouldReturnExactErrorResponses() {
        String resultBody = """
            {
              "details": "Internal server error..."
            }
            """;

        String incomingPayload = "{\"messages\": []}";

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

    @Test
    void jmapAiChatCompletionsRouteShouldPassTheQuotaRefusalOfTheGatewayOnAsItIs() {
        String refusal = """
            {
              "error": {
                "message": "AI usage limit reached: session window. It resets at 2026-12-07T10:30:12Z.",
                "type": "ai_quota_exceeded",
                "param": null,
                "code": "429",
                "provider_specific_fields": {
                  "window": "session",
                  "resets_at": "2026-12-07T10:30:12Z"
                }
              }
            }
            """;
        WireMock.stubFor(WireMock.post(WireMock.urlPathMatching("/v1/chat/completions"))
            .willReturn(WireMock.aResponse()
                .withStatus(SC_TOO_MANY_REQUESTS)
                .withHeader("Content-Type", "application/json")
                .withHeader("Retry-After", "7212")
                .withBody(refusal)));

        String response = given()
            .body("{\"messages\": [], \"stream\": true}")
        .when()
            .post()
        .then()
            .statusCode(SC_TOO_MANY_REQUESTS)
            .header("Retry-After", "7212")
            .contentType("application/json")
            .extract()
            .body()
            .asString();

        assertThatJson(response).isEqualTo(refusal);
    }

    @Test
    void jmapAiChatCompletionsRouteShouldNotExposeTheHeadersOfTheGateway() {
        WireMock.stubFor(WireMock.post(WireMock.urlPathMatching("/v1/chat/completions"))
            .willReturn(WireMock.aResponse()
                .withStatus(SC_OK)
                .withHeader("Content-Type", "application/json")
                .withHeader("Cache-Control", "no-store")
                .withHeader("Set-Cookie", "gateway=secret")
                .withHeader("Server", "uvicorn")
                .withHeader("x-litellm-key-spend", "42.5")
                .withHeader("x-litellm-model-api-base", "https://internal.provider.tld")
                .withHeader("llm_provider-x-request-id", "abc")
                .withBody("{}")));

        given()
            .body("{\"messages\": []}")
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .contentType("application/json")
            .header("Cache-Control", "no-store")
            .header("Content-Length", "2")
            .header("Set-Cookie", nullValue())
            .header("Server", nullValue())
            .header("x-litellm-key-spend", nullValue())
            .header("x-litellm-model-api-base", nullValue())
            .header("llm_provider-x-request-id", nullValue());
    }

    @Test
    void jmapAiChatCompletionsRouteShouldNotExposeTheFailureOfTheCallToTheGateway() {
        WireMock.stubFor(WireMock.post(WireMock.urlPathMatching("/v1/chat/completions"))
            .willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        given()
            .body("{\"messages\": []}")
        .when()
            .post()
        .then()
            .statusCode(SC_INTERNAL_SERVER_ERROR)
            .body("detail", equalTo("Unexpected error upon calling the AI service"));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldCountTheCallAgainstTheAuthenticatedUser() {
        wireMockRagServerExtension.setChatCompletionResponse(200, "{}");

        given()
            .body("{\"messages\": [], \"user\": \"email:someone-else@domain.tld\", "
                + "\"metadata\": {\"service_detail\": \"mail.classifier\", \"initiator\": \"system\"}}")
        .when()
            .post()
        .then()
            .statusCode(SC_OK);

        WireMock.verify(WireMock.postRequestedFor(WireMock.urlPathMatching("/v1/chat/completions"))
            .withHeader("x-litellm-customer-id", WireMock.equalTo("email:" + PAYING_USER.asString()))
            .withHeader("x-twake-service-detail", WireMock.equalTo("mail.scribe"))
            .withHeader("x-twake-initiator", WireMock.equalTo("user"))
            .withRequestBody(WireMock.matchingJsonPath("$.user", WireMock.equalTo("email:" + PAYING_USER.asString())))
            .withRequestBody(WireMock.matchingJsonPath("$.metadata.service_detail", WireMock.equalTo("mail.scribe")))
            .withRequestBody(WireMock.matchingJsonPath("$.metadata.initiator", WireMock.equalTo("user"))));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectInvalidJson() {
        given()
            .body("{bad_payload}")
        .when()
            .post()
        .then()
            .statusCode(SC_BAD_REQUEST);

        WireMock.verify(0, WireMock.postRequestedFor(WireMock.urlPathMatching("/v1/chat/completions")));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectADeclaredOversizedBody() {
        given()
            .body(new byte[Math.toIntExact(BoundedRequestBody.MAX_SIZE() + 1)])
        .when()
            .post()
        .then()
            .statusCode(SC_REQUEST_TOO_LONG);

        WireMock.verify(0, WireMock.postRequestedFor(WireMock.urlPathMatching("/v1/chat/completions")));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectAnOversizedChunkedBody() {
        // No Content-Length: the size is only known by reading the body
        given()
            .body(new ByteArrayInputStream(new byte[Math.toIntExact(BoundedRequestBody.MAX_SIZE() + 1)]))
        .when()
            .post()
        .then()
            .statusCode(SC_REQUEST_TOO_LONG);

        WireMock.verify(0, WireMock.postRequestedFor(WireMock.urlPathMatching("/v1/chat/completions")));
    }

    @Test
    void jmapAiChatCompletionsRouteShouldRejectEmptyBody() {
        given()
        .when()
            .post()
        .then()
            .statusCode(SC_BAD_REQUEST);

        WireMock.verify(0, WireMock.postRequestedFor(WireMock.urlPathMatching("/v1/chat/completions")));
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
