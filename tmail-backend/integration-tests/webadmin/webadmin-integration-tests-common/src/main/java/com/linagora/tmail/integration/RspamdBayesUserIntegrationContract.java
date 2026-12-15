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

package com.linagora.tmail.integration;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

import jakarta.mail.Flags;

import org.apache.james.GuiceJamesServer;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.modules.MailboxProbeImpl;
import org.apache.james.utils.DataProbeImpl;
import org.apache.james.utils.WebAdminGuiceProbe;
import org.apache.james.webadmin.WebAdminUtils;
import org.apache.james.webadmin.routes.TasksRoutes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.restassured.RestAssured;

/**
 * The wiring of the per user Bayes of Rspamd into Twake Mail, against Rspamd with the tmail plugin
 * ({@link LinagoraRspamdExtension}): the statistics route, and the user deletion and rename steps.
 */
public abstract class RspamdBayesUserIntegrationContract {
    private static final int SPAMS = 3;

    private Domain domain;
    private Username bob;
    private Username alice;

    @BeforeEach
    void setUp(GuiceJamesServer server) throws Exception {
        domain = Domain.of("bayes-" + UUID.randomUUID() + ".linagora.com");
        bob = Username.fromLocalPartWithDomain("bob", domain);
        alice = Username.fromLocalPartWithDomain("alice", domain);

        DataProbeImpl dataProbe = server.getProbe(DataProbeImpl.class);
        dataProbe.addDomain(domain.asString());
        dataProbe.addUser(bob.asString(), "password");
        dataProbe.addUser(alice.asString(), "password");
        server.getProbe(MailboxProbeImpl.class).createMailbox(MailboxPath.inbox(bob));
        server.getProbe(MailboxProbeImpl.class).createMailbox(MailboxPath.forUser(bob, "Spam"));

        RestAssured.requestSpecification = WebAdminUtils.buildRequestSpecification(server.getProbe(WebAdminGuiceProbe.class).getWebAdminPort())
            .build();
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
    }

    @AfterEach
    void resetRestAssured() {
        RestAssured.reset();
    }

    // Rspamd learns a message once, and needs enough tokens in it
    private void learnSpamsOfBob(GuiceJamesServer server) throws Exception {
        for (int i = 0; i < SPAMS; i++) {
            String id = UUID.randomUUID().toString();
            String message = "From: sender-" + id + "@other.tld\r\n"
                + "To: " + bob.asString() + "\r\n"
                + "Subject: offer " + id + "\r\n"
                + "Message-ID: <" + id + "@other.tld>\r\n"
                + "\r\n"
                + "This message " + id + " holds enough words for the Bayes classifier to find tokens in it, "
                + "about cheap watches, invoices, offers, lotteries and various topics " + id + ".\r\n";
            server.getProbe(MailboxProbeImpl.class).appendMessage(bob.asString(), MailboxPath.forUser(bob, "Spam"),
                new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)), new Date(), false, new Flags());
        }

        String taskId = given()
            .basePath("/rspamd")
            .queryParam("action", "reportSpam")
            .post()
            .jsonPath()
            .get("taskId");
        awaitCompletion(taskId);
        assertLearnt(bob, SPAMS);
    }

    private void awaitCompletion(String taskId) {
        given()
            .basePath(TasksRoutes.BASE)
            .get(taskId + "/await")
        .then()
            .body("status", is("completed"));
    }

    private void assertLearnt(Username username, int spams) {
        given()
            .basePath("/rspamd/users")
            .get(username.asString())
        .then()
            .statusCode(200)
            .body("bayes.learnedSpam", is(spams))
            .body("bayes.learnedHam", is(0));
    }

    @Test
    void statisticsRouteShouldReturnWhatRspamdLearntForTheUser(GuiceJamesServer server) throws Exception {
        learnSpamsOfBob(server);

        assertLearnt(alice, 0);
    }

    @Test
    void deleteDataShouldDeleteThePerUserBayes(GuiceJamesServer server) throws Exception {
        learnSpamsOfBob(server);

        String taskId = given()
            .basePath("/users")
            .queryParam("action", "deleteData")
            .post(bob.asString())
            .jsonPath()
            .get("taskId");

        given()
            .basePath(TasksRoutes.BASE)
            .get(taskId + "/await")
        .then()
            .body("status", is("completed"))
            .body("additionalInformation.status.RspamdBayesDeletionTaskStep", is("DONE"));
        assertLearnt(bob, 0);
    }

    @Test
    void renameShouldMoveThePerUserBayes(GuiceJamesServer server) throws Exception {
        learnSpamsOfBob(server);

        String taskId = given()
            .basePath("/users")
            .queryParam("action", "rename")
            .post(bob.asString() + "/rename/" + alice.asString())
            .jsonPath()
            .get("taskId");

        given()
            .basePath(TasksRoutes.BASE)
            .get(taskId + "/await")
        .then()
            .body("status", is("completed"))
            .body("additionalInformation.status.RspamdBayesUsernameChangeTaskStep", is("DONE"));
        assertLearnt(alice, SPAMS);
        assertLearnt(bob, 0);
    }
}
