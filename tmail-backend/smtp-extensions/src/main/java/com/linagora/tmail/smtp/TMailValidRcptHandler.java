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

package com.linagora.tmail.smtp;

import jakarta.inject.Inject;

import org.apache.james.core.MailAddress;
import org.apache.james.core.MaybeSender;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.protocols.smtp.SMTPRetCode;
import org.apache.james.protocols.smtp.SMTPSession;
import org.apache.james.protocols.smtp.dsn.DSNStatus;
import org.apache.james.protocols.smtp.hook.HookResult;
import org.apache.james.protocols.smtp.hook.HookReturnCode;
import org.apache.james.rrt.api.RecipientRewriteTable;
import org.apache.james.rrt.api.RecipientRewriteTableException;
import org.apache.james.smtpserver.fastfail.ValidRcptHandler;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.user.api.UsersRepositoryException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.team.TeamMailboxMailReception;
import com.linagora.tmail.team.TeamMailboxRepository;

import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

public class TMailValidRcptHandler extends ValidRcptHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(TMailValidRcptHandler.class);

    private final TeamMailboxMailReception teamMailboxMailReception;

    @Inject
    public TMailValidRcptHandler(UsersRepository users,
                                 RecipientRewriteTable recipientRewriteTable,
                                 DomainList domains,
                                 TeamMailboxRepository teamMailboxRepository,
                                 TeamMailboxMailReception teamMailboxMailReception) {
        this(new TMailRecipientValidator(users, recipientRewriteTable, domains, teamMailboxRepository), teamMailboxMailReception);
    }

    public TMailValidRcptHandler(TMailRecipientValidator recipientValidator, TeamMailboxMailReception teamMailboxMailReception) {
        super(recipientValidator);
        this.teamMailboxMailReception = teamMailboxMailReception;
    }

    @Override
    public HookResult doRcpt(SMTPSession session, MaybeSender sender, MailAddress rcpt) {
        HookResult result = super.doRcpt(session, sender, rcpt);
        if (!result.getResult().getAction().equals(HookReturnCode.Action.DECLINED)) {
            return result;
        }
        try {
            if (isLocalDomain(session, rcpt.getDomain()) && !acceptsMail(session, rcpt)) {
                LOGGER.info("Rejected {}: this team mailbox refuses the mails of {} senders", rcpt.asString(), senderOf(session));
                return HookResult.builder()
                    .hookReturnCode(HookReturnCode.deny())
                    .smtpReturnCode(SMTPRetCode.MAILBOX_PERM_UNAVAILABLE)
                    .smtpDescription(DSNStatus.getStatus(DSNStatus.PERMANENT, DSNStatus.SECURITY_AUTH) + " " + rcpt.asString() + " does not accept mails from this sender")
                    .build();
            }
            return result;
        } catch (Exception e) {
            LOGGER.error("Encounter an error upon team mailbox reception check ({}), deny-soft", rcpt.asString(), e);
            return HookResult.builder()
                .hookReturnCode(HookReturnCode.denySoft())
                .smtpReturnCode(SMTPRetCode.LOCAL_ERROR)
                .smtpDescription(DSNStatus.getStatus(DSNStatus.TRANSIENT, DSNStatus.UNDEFINED_STATUS) + " Unexpected error for " + rcpt.asString())
                .build();
        }
    }

    private boolean acceptsMail(SMTPSession session, MailAddress rcpt) {
        return OptionConverters.toJava(TeamMailboxMailReception.teamMailboxOf(rcpt.stripDetails(UsersRepository.LOCALPART_DETAIL_DELIMITER)))
            .map(teamMailbox -> Mono.from(teamMailboxMailReception.acceptsMail(teamMailbox, senderOf(session)))
                .map(Boolean.TRUE::equals)
                .block())
            .orElse(true);
    }

    private TeamMailboxMailReception.Sender senderOf(SMTPSession session) {
        if (session.getUsername() == null) {
            return TeamMailboxMailReception.RemoteSender$.MODULE$;
        }
        return TeamMailboxMailReception.AuthenticatedSender$.MODULE$;
    }

    // This is only needed to make James' behavior visible for tests here.
    @Override
    protected boolean isValidRecipient(SMTPSession session, MailAddress recipient) throws UsersRepositoryException, RecipientRewriteTableException {
        return super.isValidRecipient(session, recipient);
    }
}
