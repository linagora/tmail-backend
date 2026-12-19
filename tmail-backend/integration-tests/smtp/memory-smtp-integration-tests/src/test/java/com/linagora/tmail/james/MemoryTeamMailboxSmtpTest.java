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

package com.linagora.tmail.james;

import static org.apache.james.data.UsersRepositoryModuleChooser.Implementation.DEFAULT;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.apache.james.GuiceJamesServer;
import org.apache.james.JamesServerBuilder;
import org.apache.james.JamesServerExtension;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.modules.ACLProbeImpl;
import org.apache.james.modules.protocols.SmtpGuiceProbe;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.SMTPMessageSender;
import org.apache.james.utils.SMTPSendingException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.james.app.MemoryConfiguration;
import com.linagora.tmail.james.app.MemoryServer;
import com.linagora.tmail.james.common.TeamMailboxSmtpContract;
import com.linagora.tmail.module.LinagoraTestJMAPServerModule;
import com.linagora.tmail.team.TeamMailboxProbe;

public class MemoryTeamMailboxSmtpTest extends TeamMailboxSmtpContract {
    @RegisterExtension
    static JamesServerExtension jamesServerExtension = new JamesServerBuilder<MemoryConfiguration>(tmpDir ->
        MemoryConfiguration.builder()
            .workingDirectory(tmpDir)
            .configurationFromClasspath()
            .usersRepository(DEFAULT)
            .build())
        .server(configuration -> MemoryServer.createServer(configuration)
             .overrideWith(new LinagoraTestJMAPServerModule())
             .overrideWith(binder -> Multibinder.newSetBinder(binder, GuiceProbe.class)
                .addBinding().to(TeamMailboxProbe.class)))
        .build();

    // Only the SMTP servers of this module verify the identity of the sender
    @Test
    void smtpShouldRejectSubmissionFromAMemberWithANegativePostEntry(GuiceJamesServer server) throws Exception {
        server.getProbe(ACLProbeImpl.class)
            .replaceRights(MARKETING_TEAM_MAILBOX.mailboxPath(), "-" + BOB.asString(), MailboxACL.Rfc4314Rights.of(List.of(MailboxACL.Right.Post)));
        SMTPMessageSender messageSender = new SMTPMessageSender(DOMAIN.asString())
            .connect("127.0.0.1", server.getProbe(SmtpGuiceProbe.class).getSmtpPort())
            .authenticate(BOB.asString(), BOB_PASSWORD);

        assertThatThrownBy(() -> messageSender.sendMessage(MARKETING_TEAM_MAILBOX.asMailAddress().asString(), BOB.asString()))
            .isInstanceOf(SMTPSendingException.class);
    }
}
