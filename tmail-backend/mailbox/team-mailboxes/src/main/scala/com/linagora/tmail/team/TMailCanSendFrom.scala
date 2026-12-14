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

import java.lang

import jakarta.inject.{Inject, Named}
import org.apache.james.core.{MailAddress, Username}
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.model.MailboxACL
import org.apache.james.mailbox.model.MailboxACL.Right
import org.apache.james.rrt.api.AliasReverseResolver
import org.apache.james.rrt.lib.CanSendFromImpl
import org.reactivestreams.Publisher
import reactor.core.publisher.{Flux, Mono}
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.OptionConverters._
import scala.util.Try

class TMailCanSendFrom @Inject()(aliasReverseResolver: AliasReverseResolver,
                                 teamMailboxRepository: TeamMailboxRepository,
                                 @Named("mailboxmanager") mailboxManager: MailboxManager) extends CanSendFromImpl(aliasReverseResolver) {
  private def hasPostRight(user: Username, teamMailbox: TeamMailbox): SMono[Boolean] = {
    val session = mailboxManager.createSystemSession(teamMailbox.admin)
    val userKey = MailboxACL.EntryKey.createUserEntryKey(user)
    SMono.fromPublisher(mailboxManager.listRightsReactive(teamMailbox.mailboxPath, session))
      .map(acl => Option(acl.getEntries.get(userKey)).exists(_.contains(Right.Post)))
      .onErrorResume(_ => SMono.just(false))
  }

  // The team mailboxes the user can send as, all with the Post right: those of which the user is a member allowed to
  // send (not a reader), and those of the same domain of which the user is an extra sender.
  private def teamMailboxesAllowedToSend(user: Username): SFlux[Username] = {
    val memberOf: SFlux[TeamMailbox] = SFlux.fromPublisher(teamMailboxRepository.listTeamMailboxes(user))
    val sameDomain: SFlux[TeamMailbox] = user.getDomainPart.toScala
      .map(domain => SFlux.fromPublisher(teamMailboxRepository.listTeamMailboxes(domain)))
      .getOrElse(SFlux.empty)
    memberOf.mergeWith(sameDomain)
      .distinct()
      .filterWhen(teamMailbox => hasPostRight(user, teamMailbox))
      .map(teamMailbox => Username.fromMailAddress(teamMailbox.asMailAddress))
  }

  override def allValidFromAddressesForUser(user: Username): Flux[MailAddress] =
    Flux.merge(Mono.just(user), teamMailboxesAllowedToSend(user))
      .distinct()
      .flatMap(super.allValidFromAddressesForUser(_))
      .distinct()

  // James only checks the addresses of the user itself: it does not go through allValidFromAddressesForUser.
  override def userCanSendFromReactive(connectedUser: Username, fromUser: Username): Publisher[lang.Boolean] =
    SMono.fromPublisher(super.userCanSendFromReactive(connectedUser, fromUser))
      .flatMap(canSend => if (canSend.booleanValue()) SMono.just(canSend) else canSendAsTeamMailbox(connectedUser, fromUser))

  // The address is a team mailbox the user can send as, or an address of one (an alias...): only that address is
  // resolved, the addresses of the team mailboxes are not listed.
  private def canSendAsTeamMailbox(user: Username, fromUser: Username): SMono[lang.Boolean] =
    if (!fromUser.hasDomainPart) {
      SMono.just(lang.Boolean.FALSE)
    } else {
      Try(fromUser.asMailAddress()).fold(_ => SMono.just(lang.Boolean.FALSE), fromAddress =>
        isTeamMailboxOfTheDomainAllowedToSend(user, fromAddress)
          .flatMap(allowed => if (allowed) SMono.just(lang.Boolean.TRUE) else isAddressOfTeamMailboxAllowedToSend(user, fromUser, fromAddress)))
    }

  // The common case, checked without listing the team mailboxes: a team mailbox of the domain of the user
  private def isTeamMailboxOfTheDomainAllowedToSend(user: Username, fromAddress: MailAddress): SMono[Boolean] =
    TeamMailbox.asTeamMailbox(fromAddress)
      .filter(teamMailbox => user.getDomainPart.toScala.contains(teamMailbox.domain))
      .map(teamMailbox => hasPostRight(user, teamMailbox))
      .getOrElse(SMono.just(false))

  private def isAddressOfTeamMailboxAllowedToSend(user: Username, fromUser: Username, fromAddress: MailAddress): SMono[lang.Boolean] =
    teamMailboxesAllowedToSend(user)
      .collectSeq()
      .flatMap(teamMailboxes =>
        if (teamMailboxes.contains(fromUser)) {
          SMono.just(lang.Boolean.TRUE)
        } else {
          SFlux.fromIterable(teamMailboxes)
            .concatMap(teamMailbox => SMono.fromPublisher(aliasReverseResolver.hasAddress(teamMailbox, fromAddress)))
            .filter(_.booleanValue())
            .hasElements
            .map(lang.Boolean.valueOf)
        })
}
