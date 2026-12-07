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

package com.linagora.tmail.common;

import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.linagora.tmail.common.AiSuggestionMethodTest.getAccountId;
import static io.netty.handler.codec.http.HttpHeaderNames.ACCEPT;
import static io.restassured.RestAssured.given;
import static org.apache.http.HttpStatus.SC_OK;
import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.apache.james.jmap.rfc8621.contract.Fixture.ACCEPT_RFC8621_VERSION_HEADER;
import static org.apache.james.jmap.rfc8621.contract.Fixture.authScheme;
import static org.apache.james.jmap.rfc8621.contract.Fixture.baseRequestSpecBuilder;
import static org.hamcrest.CoreMatchers.equalTo;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Username;
import org.apache.james.jmap.http.UserCredential;
import org.apache.james.jmap.rfc8621.contract.probe.DelegationProbe;
import org.apache.james.jmap.rfc8621.contract.probe.DelegationProbeModule;
import org.apache.james.utils.DataProbeImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.module.LinagoraTestJMAPServerModule;

import io.restassured.specification.RequestSpecification;

class AiSuggestionGatewayTest {
    static final String DOMAIN = "james.org";
    static final String PASSWORD = "secret";

    private static final Username ALICE = Username.of("alice@" + DOMAIN);
    private static final Username BOB = Username.of("bob@" + DOMAIN);

    @RegisterExtension
    static WireMockAiServerExtension wireMock = new WireMockAiServerExtension();

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(configuration -> MemoryServer.createServer(configuration)
            .overrideWith(new LinagoraTestJMAPServerModule())
            .overrideWith(new DelegationProbeModule())
            .overrideWith(new AIBaseModule()))
        .extension(wireMock)
        .build();

    @BeforeEach
    void setUp(GuiceJamesServer jamesServer) throws Exception {
        jamesServer.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(ALICE.asString(), PASSWORD)
            .addUser(BOB.asString(), PASSWORD);
    }

    @Test
    void suggestionShouldNameTheUserAndTheSuggestionServiceOnTheModelCall(GuiceJamesServer jamesServer) {
        wireMock.setStreamingChatCompletionResponse("Boil it ", "for ten minutes.");

        given(buildJmapRequestSpecification(ALICE, PASSWORD, jamesServer))
            .body(suggestRequest(getAccountId(ALICE, PASSWORD, jamesServer)))
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .body("methodResponses[0][0]", equalTo("AiBot/Suggest"))
            .body("methodResponses[0][1].suggestion", equalTo("Boil it for ten minutes."));

        verifyTheModelWasAskedFor(ALICE);
    }

    @Test
    void suggestionShouldAnswerWithTheWindowAndTheResetTimeWhenTheUserHasUsedUpAQuota(GuiceJamesServer jamesServer) {
        wireMock.setQuotaRefusalResponse("week", "2026-12-13T23:00:00Z", 291600);

        given(buildJmapRequestSpecification(ALICE, PASSWORD, jamesServer))
            .body(suggestRequest(getAccountId(ALICE, PASSWORD, jamesServer)))
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .body("methodResponses[0][0]", equalTo("error"))
            .body("methodResponses[0][1].type", equalTo("ai_quota_exceeded"))
            .body("methodResponses[0][1].window", equalTo("week"))
            .body("methodResponses[0][1].resets_at", equalTo("2026-12-13T23:00:00Z"))
            .body("methodResponses[0][1].description", equalTo("AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z."))
            .body("methodResponses[0][2]", equalTo("0"));
    }

    @Test
    void suggestionShouldStayAServerFailureWhenTheModelFailsForAnotherReason(GuiceJamesServer jamesServer) {
        wireMock.setChatCompletionResponse(500, """
            {"error": {"message": "The model is down"}}""");

        given(buildJmapRequestSpecification(ALICE, PASSWORD, jamesServer))
            .body(suggestRequest(getAccountId(ALICE, PASSWORD, jamesServer)))
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .body("methodResponses[0][0]", equalTo("error"))
            .body("methodResponses[0][1].type", equalTo("serverFail"));
    }

    @Test
    void suggestionOnADelegatedAccountShouldNameTheUserWhoAsks(GuiceJamesServer jamesServer) {
        jamesServer.getProbe(DelegationProbe.class).addAuthorizedUser(ALICE, BOB);
        wireMock.setStreamingChatCompletionResponse("Boil it.");

        given(buildJmapRequestSpecification(BOB, PASSWORD, jamesServer))
            .body(suggestRequest(getAccountId(ALICE, PASSWORD, jamesServer)))
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .body("methodResponses[0][0]", equalTo("AiBot/Suggest"))
            .body("methodResponses[0][1].suggestion", equalTo("Boil it."));

        verifyTheModelWasAskedFor(BOB);
    }

    private static void verifyTheModelWasAskedFor(Username user) {
        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withHeader("x-litellm-customer-id", WireMock.equalTo("email:" + user.asString()))
            .withRequestBody(equalToJson("""
                {
                  "metadata": {
                    "service_detail": "mail.suggestion",
                    "initiator": "user"
                  }
                }""", true, true)));
    }

    private static RequestSpecification buildJmapRequestSpecification(Username username, String password, GuiceJamesServer jamesServer) {
        return baseRequestSpecBuilder(jamesServer)
            .setAuth(authScheme(new UserCredential(username, password)))
            .addHeader(ACCEPT.toString(), ACCEPT_RFC8621_VERSION_HEADER())
            .build();
    }

    private static String suggestRequest(String accountId) {
        return """
            {
              "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:aibot"],
              "methodCalls": [
                ["AiBot/Suggest", {
                  "accountId": "%s",
                  "userInput": "explain to him how to cook an egg"
                }, "0"]
              ]
            }""".formatted(accountId);
    }
}
