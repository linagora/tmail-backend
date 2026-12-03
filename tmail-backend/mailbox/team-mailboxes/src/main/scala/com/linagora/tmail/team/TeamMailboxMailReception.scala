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

package com.linagora.tmail.team

import com.linagora.tmail.team.TeamMailboxMailReception.{ALL_SENDERS_REFUSED_KEY, remoteSendersRefusedKey}
import jakarta.inject.Inject
import org.apache.james.core.{MailAddress, Username}
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.exception.MailboxNotFoundException
import org.apache.james.mailbox.model.MailboxACL
import org.apache.james.mailbox.model.MailboxACL.{EntryKey, Right}
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.SMono

import scala.util.Try

/**
 * Mail reception of a team mailbox is enabled by default and disabled by negative `p` (Post) entries on its INBOX:
 *
 *  - `-anyone p` refuses every mail.
 *  - `-$remote@domain p` refuses the mails of unauthenticated (remote) senders.
 *
 * The delivery appends with the team mailbox owner session, which holds every right on its own mailboxes whatever the ACL
 * says: these entries are read here, as they are, not resolved.
 *
 * Side effects on the rights resolved for users: `-anyone p` removes `p` from the members on the INBOX (JMAP `maySubmit`),
 * `-$remote@domain p` changes nothing as James does not resolve group membership. The group name carries the team mailbox
 * domain so that the entry passes the cross domain ACL checks.
 */
object TeamMailboxMailReception {
  val REMOTE_SENDERS_GROUP: String = "remote"
  val ALL_SENDERS_REFUSED_KEY: EntryKey = MailboxACL.ANYONE_NEGATIVE_KEY

  def remoteSendersRefusedKey(teamMailbox: TeamMailbox): EntryKey =
    EntryKey.createGroupEntryKey(s"$REMOTE_SENDERS_GROUP@${teamMailbox.domain.asString}", true)

  def receptionKeys(teamMailbox: TeamMailbox): Set[EntryKey] =
    Set(ALL_SENDERS_REFUSED_KEY, remoteSendersRefusedKey(teamMailbox))

  // Team mailbox names are lower cased, as usernames: MARKETING@domain.tld is delivered to marketing@domain.tld
  def teamMailboxOf(address: MailAddress): Option[TeamMailbox] =
    Try(Username.fromMailAddress(address).asMailAddress()).toOption
      .flatMap(TeamMailbox.asTeamMailbox)

  sealed trait Sender
  case object AuthenticatedSender extends Sender
  case object RemoteSender extends Sender
}

class TeamMailboxMailReception @Inject()(mailboxManager: MailboxManager) {
  import TeamMailboxMailReception.{AuthenticatedSender, RemoteSender, Sender}

  def isMailReceptionEnabled(teamMailbox: TeamMailbox): Publisher[Boolean] =
    inboxAcl(teamMailbox).map(acl => !refuses(acl, ALL_SENDERS_REFUSED_KEY))

  def isRemoteMailReceptionEnabled(teamMailbox: TeamMailbox): Publisher[Boolean] =
    inboxAcl(teamMailbox).map(acl => !refuses(acl, remoteSendersRefusedKey(teamMailbox)))

  def acceptsMail(teamMailbox: TeamMailbox, sender: Sender): Publisher[Boolean] =
    inboxAcl(teamMailbox).map(acl => sender match {
      case AuthenticatedSender => !refuses(acl, ALL_SENDERS_REFUSED_KEY)
      case RemoteSender => !refuses(acl, ALL_SENDERS_REFUSED_KEY) && !refuses(acl, remoteSendersRefusedKey(teamMailbox))
    })

  def setMailReceptionEnabled(teamMailbox: TeamMailbox, enabled: Boolean): Publisher[Void] =
    setReceptionEnabled(teamMailbox, ALL_SENDERS_REFUSED_KEY, enabled)

  def setRemoteMailReceptionEnabled(teamMailbox: TeamMailbox, enabled: Boolean): Publisher[Void] =
    setReceptionEnabled(teamMailbox, remoteSendersRefusedKey(teamMailbox), enabled)

  // A team mailbox without INBOX (or an address that is not a team mailbox) has no reception policy: the delivery decides.
  private def inboxAcl(teamMailbox: TeamMailbox): SMono[MailboxACL] =
    SMono(mailboxManager.listRightsReactive(teamMailbox.inboxPath, mailboxManager.createSystemSession(teamMailbox.owner)))
      .onErrorResume {
        case _: MailboxNotFoundException => SMono.just(MailboxACL.EMPTY)
        case e => SMono.error(e)
      }

  private def refuses(acl: MailboxACL, key: EntryKey): Boolean =
    Option(acl.getEntries.get(key)).exists(rights => rights.contains(Right.Post))

  private def setReceptionEnabled(teamMailbox: TeamMailbox, key: EntryKey, enabled: Boolean): SMono[Void] = {
    val command = MailboxACL.command.key(key).rights(Right.Post)
    SMono(mailboxManager.applyRightsCommandReactive(teamMailbox.inboxPath,
      if (enabled) command.asRemoval() else command.asAddition(),
      mailboxManager.createSystemSession(teamMailbox.owner)))
  }
}
