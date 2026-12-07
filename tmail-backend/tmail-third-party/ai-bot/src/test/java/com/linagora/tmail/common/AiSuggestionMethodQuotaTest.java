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

import static io.netty.handler.codec.http.HttpHeaderNames.ACCEPT;
import static io.restassured.RestAssured.given;
import static org.apache.http.HttpStatus.SC_OK;
import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.apache.james.jmap.rfc8621.contract.Fixture.ACCEPT_RFC8621_VERSION_HEADER;
import static org.apache.james.jmap.rfc8621.contract.Fixture.authScheme;
import static org.apache.james.jmap.rfc8621.contract.Fixture.baseRequestSpecBuilder;
import static org.hamcrest.CoreMatchers.equalTo;

import java.time.Instant;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.core.Username;
import org.apache.james.jmap.http.UserCredential;
import org.apache.james.utils.DataProbeImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.inject.util.Modules;
import com.linagora.tmail.common.quota.AiQuotaExceededException;
import com.linagora.tmail.common.quota.QuotaRefusal;
import com.linagora.tmail.common.quota.QuotaWindow;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.module.LinagoraTestJMAPServerModule;
import com.linagora.tmail.redactionalhelper.AIRedactionalHelper;

import reactor.core.publisher.Mono;

class AiSuggestionMethodQuotaTest {
    private static final String DOMAIN = "james.org";
    private static final String PASSWORD = "secret";
    private static final Username ALICE = Username.of("alice@" + DOMAIN);
    private static final QuotaRefusal WEEK_REFUSAL = new QuotaRefusal(QuotaWindow.WEEK, Instant.parse("2026-12-13T23:00:00Z"));
    private static final AIRedactionalHelper REFUSED_HELPER = (user, userInput, mailContent) ->
        Mono.error(new AiQuotaExceededException(WEEK_REFUSAL, "{}"));

    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(configuration -> MemoryServer.createServer(configuration)
            .overrideWith(new LinagoraTestJMAPServerModule())
            .overrideWith(Modules.override(new AIBaseModule()).with(binder -> binder.bind(AIRedactionalHelper.class).toInstance(REFUSED_HELPER))))
        .build();

    private String accountId;

    @BeforeEach
    void setUp(GuiceJamesServer jamesServer) throws Exception {
        jamesServer.getProbe(DataProbeImpl.class).fluent()
            .addDomain(DOMAIN)
            .addUser(ALICE.asString(), PASSWORD);
        accountId = AiSuggestionMethodTest.getAccountId(ALICE, PASSWORD, jamesServer);
    }

    @Test
    void suggestShouldAnswerTheQuotaRefusalSoThatTheClientWordsIt(GuiceJamesServer jamesServer) {
        String request = """
            {
              "using": ["urn:ietf:params:jmap:core", "com:linagora:params:jmap:aibot"],
              "methodCalls": [
                ["AiBot/Suggest", {
                  "accountId": "%s",
                  "userInput": "explain to him how to cook an egg"
                }, "c1"]
              ]
            }""".formatted(accountId);

        given(baseRequestSpecBuilder(jamesServer)
                .setAuth(authScheme(new UserCredential(ALICE, PASSWORD)))
                .addHeader(ACCEPT.toString(), ACCEPT_RFC8621_VERSION_HEADER())
                .build())
            .body(request)
        .when()
            .post()
        .then()
            .statusCode(SC_OK)
            .body("methodResponses[0][0]", equalTo("error"))
            .body("methodResponses[0][1].type", equalTo("ai_quota_exceeded"))
            .body("methodResponses[0][1].window", equalTo("week"))
            .body("methodResponses[0][1].resetsAt", equalTo("2026-12-13T23:00:00Z"))
            .body("methodResponses[0][1].description", equalTo("AI usage limit reached: week window. It resets at 2026-12-13T23:00:00Z."))
            .body("methodResponses[0][2]", equalTo("c1"));
    }
}
