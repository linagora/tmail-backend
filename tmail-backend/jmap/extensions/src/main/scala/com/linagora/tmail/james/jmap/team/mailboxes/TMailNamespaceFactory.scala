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

package com.linagora.tmail.james.jmap.team.mailboxes

import com.linagora.tmail.organisation.OrganisationFolders
import com.linagora.tmail.team.TeamMailbox
import org.apache.james.core.Domain
import org.apache.james.jmap.mail.{DelegatedNamespace, MailboxNamespace, NamespaceFactory, PersonalNamespace}
import org.apache.james.mailbox.MailboxSession
import org.apache.james.mailbox.model.MailboxPath

import scala.jdk.OptionConverters._

case class TeamMailboxNamespace(teamMailbox: TeamMailbox) extends MailboxNamespace {
  override def serialize(): String = s"TeamMailbox[${teamMailbox.asMailAddress.asString()}]"
}

// Clients match the fixed prefix, as they do for TeamMailbox[
case class OrganisationFoldersNamespace(domain: Domain) extends MailboxNamespace {
  override def serialize(): String = s"OrganisationFolders[${domain.asString()}]"
}

class TMailNamespaceFactory extends NamespaceFactory {
  override def from(mailboxPath: MailboxPath, mailboxSession: MailboxSession): MailboxNamespace =
    if (mailboxPath.belongsTo(mailboxSession)) {
      PersonalNamespace()
    } else {
      organisationFoldersNamespace(mailboxPath)
        .orElse(TeamMailbox.from(mailboxPath).map(TeamMailboxNamespace))
        .getOrElse(DelegatedNamespace(mailboxPath.getUser))
    }

  private def organisationFoldersNamespace(mailboxPath: MailboxPath): Option[MailboxNamespace] =
    Some(mailboxPath)
      .filter(OrganisationFolders.isOrganisationFolder)
      .flatMap(path => path.getUser.getDomainPart.toScala)
      .map(OrganisationFoldersNamespace)
}
