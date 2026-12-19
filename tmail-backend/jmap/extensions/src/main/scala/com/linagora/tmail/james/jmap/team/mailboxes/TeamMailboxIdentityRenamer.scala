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

import java.nio.charset.StandardCharsets
import java.util.UUID

import com.linagora.tmail.team.TeamMailbox
import jakarta.inject.Inject
import org.apache.james.core.{MailAddress, Username}
import org.apache.james.jmap.api.identity.CustomIdentityDAO
import org.apache.james.jmap.api.model.{Identity, IdentityId, IdentityName}
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.model.MailboxACL.NameType
import org.apache.james.util.ReactorUtils
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

// The identities of the team mailbox users (provisioned by the IdentityProvisionListener, or created by the users) are
// stored with the team mailbox address: they are moved to the new address, signatures and settings included.
// Read from the DAO: once the folders renamed, the users can no longer send from the old address, and the
// IdentityRepository hides such identities.
class TeamMailboxIdentityRenamer @Inject()(customIdentityDAO: CustomIdentityDAO,
                                           mailboxManager: MailboxManager) {

  def rename(from: TeamMailbox, to: TeamMailbox): Publisher[Void] =
    usersOf(to)
      .flatMap(user => renameIdentities(user, from, to), ReactorUtils.DEFAULT_CONCURRENCY)
      .`then`()
      .`then`(SMono.empty)

  private def usersOf(teamMailbox: TeamMailbox): SFlux[Username] = {
    val systemUsers = Set(teamMailbox.owner, teamMailbox.admin, teamMailbox.self)
    SMono(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, mailboxManager.createSystemSession(teamMailbox.owner)))
      .flatMapIterable(_.getEntries.keySet().asScala)
      .filter(entryKey => !entryKey.isNegative && NameType.user.equals(entryKey.getNameType))
      .map(entryKey => Username.of(entryKey.getName))
      .filter(user => !systemUsers.contains(user))
  }

  private def renameIdentities(user: Username, from: TeamMailbox, to: TeamMailbox): SMono[Unit] =
    SFlux(customIdentityDAO.list(user))
      .filter(identity => identity.email.equals(from.asMailAddress))
      .concatMap(identity => renameIdentity(user, identity, from, to))
      .`then`()

  // The ids are kept, so that drafts and signature assets still reference the identity. The server-set ids are derived
  // from the address: an edited server-set identity is moved to the server-set id of the new address, not to show twice.
  private def renameIdentity(user: Username, identity: Identity, from: TeamMailbox, to: TeamMailbox): SMono[Unit] =
    if (identity.id.equals(serverSetIdentityId(from.asMailAddress))) {
      customIdentityDAO.upsert(user, renamed(identity, from, to).copy(id = serverSetIdentityId(to.asMailAddress)))
        .`then`(SMono(customIdentityDAO.delete(user, Set(identity.id))))
    } else {
      customIdentityDAO.upsert(user, renamed(identity, from, to))
    }

  private def renamed(identity: Identity, from: TeamMailbox, to: TeamMailbox): Identity =
    identity.copy(
      name = renamedName(identity.name, from, to),
      email = to.asMailAddress)

  // Same derivation as the DefaultIdentitySupplier
  private def serverSetIdentityId(address: MailAddress): IdentityId =
    IdentityId(UUID.nameUUIDFromBytes(address.asString().getBytes(StandardCharsets.UTF_8)))

  // The provisioned identities are named after the team mailbox
  private def renamedName(name: IdentityName, from: TeamMailbox, to: TeamMailbox): IdentityName =
    if (name.name.equals(from.mailboxName.asString())) {
      IdentityName(to.mailboxName.asString())
    } else {
      name
    }
}
