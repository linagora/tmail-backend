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

import com.linagora.tmail.team.TeamMailboxNameLiterals.given
import eu.timepit.refined.auto._
import org.apache.james.core.{Domain, MailAddress, Username}
import org.apache.james.dnsservice.api.DNSService
import org.apache.james.domainlist.lib.DomainListConfiguration
import org.apache.james.domainlist.memory.MemoryDomainList
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.model.MailboxACL
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.apache.james.rrt.api.{CanSendFrom, RecipientRewriteTableConfiguration}
import org.apache.james.rrt.lib.{AliasReverseResolverImpl, CanSendFromContract, Mapping, MappingSource}
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable
import org.apache.james.user.memory.MemoryUsersRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.{BeforeEach, Test}
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mock
import reactor.core.publisher.Flux
import reactor.core.scala.publisher.SMono

class TMailCanSendFromTest extends CanSendFromContract {
  var testee: CanSendFrom = _
  var rrt: MemoryRecipientRewriteTable = _
  var teamMailboxRepository: TeamMailboxRepository = _
  var mailboxManager: MailboxManager = _

  @BeforeEach
  def setUp(): Unit = {
    val integrationResources = InMemoryIntegrationResources.defaultResources
    mailboxManager = integrationResources.getMailboxManager
    val subscriptionManager = new StoreSubscriptionManager(integrationResources.getMailboxManager.getMapperFactory,
      integrationResources.getMailboxManager.getMapperFactory,
      integrationResources.getMailboxManager.getEventBus)

    teamMailboxRepository = new TeamMailboxRepositoryImpl(integrationResources.getMailboxManager, subscriptionManager, integrationResources.getMailboxManager.getMapperFactory, TeamMailboxCallbackNoop.asSet)

    val domainList = new MemoryDomainList(mock(classOf[DNSService]))
    domainList.configure(DomainListConfiguration.DEFAULT)
    domainList.addDomain(CanSendFromContract.DOMAIN)
    domainList.addDomain(CanSendFromContract.OTHER_DOMAIN)

    val usersRepository = MemoryUsersRepository.withVirtualHosting(domainList)

    rrt = new MemoryRecipientRewriteTable
    rrt.setUsersRepository(usersRepository)
    rrt.setDomainList(domainList)
    rrt.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED)

    testee = new TMailCanSendFrom(new AliasReverseResolverImpl(rrt), teamMailboxRepository, mailboxManager)
  }

  override def canSendFrom: CanSendFrom = testee

  override def addAliasMapping(alias: Username, user: Username): Unit = rrt.addAliasMapping(MappingSource.fromUser(alias.getLocalPart, alias.getDomainPart.get), user.asString)

  override def addDomainMapping(alias: Domain, domain: Domain, mappingType: Mapping.Type): Unit = {
    mappingType match {
      case Mapping.Type.Domain =>
        rrt.addDomainMapping(MappingSource.fromDomain(alias), domain)

      case Mapping.Type.DomainAlias =>
        rrt.addDomainAliasMapping(MappingSource.fromDomain(alias), domain)

      case _ =>
    }
  }

  override def addGroupMapping(group: String, user: Username): Unit = rrt.addGroupMapping(MappingSource.fromUser(Username.of(group)), user.asString)

  @Test
  def teamMailboxMemberCanSend(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isTrue
  }

  @Test
  def teamMailboxReaderCannotSend(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asReader(CanSendFromContract.USER))).block()

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isFalse
  }

  @Test
  def allValidFromAddressesForUserShouldNotListTeamMailboxOfWhichUserIsReader(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asReader(CanSendFromContract.USER))).block()

    assertThat(Flux.from(testee.allValidFromAddressesForUser(CanSendFromContract.USER))
      .collectList().block())
      .containsOnly(new MailAddress(CanSendFromContract.USER.asString()))
  }

  @Test
  def nonMembersCannotSend(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isFalse
  }

  @Test
  def allValidFromAddressesForUserShouldListTeamMailbox(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))) .block()

    assertThat(Flux.from(testee.allValidFromAddressesForUser(CanSendFromContract.USER))
      .collectList().block())
      .containsOnly(MailAddress.of("marketing", CanSendFromContract.DOMAIN), new MailAddress(CanSendFromContract.USER.asString()))
  }

  @Test
  def allValidFromAddressesForUserShouldListTeamMailboxAlias(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))) .block()
    addAliasMapping(Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN), Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))

    assertThat(Flux.from(testee.allValidFromAddressesForUser(CanSendFromContract.USER))
      .collectList().block())
      .containsOnly(MailAddress.of("marketing", CanSendFromContract.DOMAIN), MailAddress.of("marketing-alias", CanSendFromContract.DOMAIN), new MailAddress(CanSendFromContract.USER.asString()))
  }

  @Test
  def userWithExtraAclOnSubfolderOnlyCannotSend(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()

    val session = mailboxManager.createSystemSession(teamMailbox.owner)
    mailboxManager.applyRightsCommand(
      teamMailbox.inboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Lookup, MailboxACL.Right.Read).asAddition(),
      session)

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isFalse
  }

  @Test
  def extraSenderCanSendAsTeamMailbox(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()

    val session = mailboxManager.createSystemSession(teamMailbox.admin)
    mailboxManager.applyRightsCommand(
      teamMailbox.mailboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Post).asAddition(),
      session)

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isTrue
  }

  @Test
  def extraSenderCanSendAsTeamMailboxAlias(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    addAliasMapping(Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN), Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))

    val session = mailboxManager.createSystemSession(teamMailbox.admin)
    mailboxManager.applyRightsCommand(
      teamMailbox.mailboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Post).asAddition(),
      session)

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN)))
      .isTrue
  }

  @ParameterizedTest
  @ValueSource(strings = Array("manager", "member", "extraSender"))
  def userWithANegativePostEntryCannotSend(role: String): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    val alias = Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN)
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    addAliasMapping(alias, Username.fromMailAddress(teamMailbox.asMailAddress))
    role match {
      case "extraSender" => addRootEntry(teamMailbox, MailboxACL.EntryKey.createUserEntryKey(CanSendFromContract.USER))
      case _ => SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember(CanSendFromContract.USER, TeamMemberRole.from(role).get))).block()
    }

    addRootEntry(teamMailbox, MailboxACL.EntryKey.createUserEntryKey(CanSendFromContract.USER, true))

    SoftAssertions.assertSoftly(softly => {
      softly.assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromMailAddress(teamMailbox.asMailAddress))).isFalse
      softly.assertThat(testee.userCanSendFrom(CanSendFromContract.USER, alias)).isFalse
      softly.assertThat(Flux.from(testee.allValidFromAddressesForUser(CanSendFromContract.USER)).collectList().block())
        .containsOnly(new MailAddress(CanSendFromContract.USER.asString()))
    })
  }

  @Test
  def teamMailboxMemberCanSendWithANegativePostEntryOfAnyone(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()

    addRootEntry(teamMailbox, MailboxACL.EntryKey.deserialize("-anyone"))

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromMailAddress(teamMailbox.asMailAddress)))
      .isTrue
  }

  private def addRootEntry(teamMailbox: TeamMailbox, key: MailboxACL.EntryKey): Unit =
    mailboxManager.applyRightsCommand(teamMailbox.mailboxPath,
      MailboxACL.command().key(key).rights(MailboxACL.Right.Post).asAddition(),
      mailboxManager.createSystemSession(teamMailbox.admin))

  @Test
  def extraSenderLosesRightAfterRemoval(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()

    val session = mailboxManager.createSystemSession(teamMailbox.admin)
    mailboxManager.applyRightsCommand(
      teamMailbox.mailboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Post).asAddition(),
      session)

    mailboxManager.applyRightsCommand(
      teamMailbox.mailboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Post).asRemoval(),
      session)

    assertThat(testee.userCanSendFrom(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN)))
      .isFalse
  }

  @Test
  def teamMailboxMemberCanSendReactive(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))).block())
      .isTrue
  }

  @Test
  def teamMailboxMemberCanSendAsTeamMailboxAlias(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()
    addAliasMapping(Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN), Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing-alias", CanSendFromContract.DOMAIN))).block())
      .isTrue
  }

  @Test
  def teamMailboxReaderCannotSendReactive(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asReader(CanSendFromContract.USER))).block()

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))).block())
      .isFalse
  }

  @Test
  def extraSenderCanSendAsTeamMailboxReactive(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()

    val session = mailboxManager.createSystemSession(teamMailbox.admin)
    mailboxManager.applyRightsCommand(
      teamMailbox.mailboxPath,
      MailboxACL.command().forUser(CanSendFromContract.USER).rights(MailboxACL.Right.Post).asAddition(),
      session)

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.DOMAIN))).block())
      .isTrue
  }

  @Test
  def teamMailboxMemberCannotSendAsAnotherTeamMailbox(): Unit = {
    val marketing = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    val sales = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("sales"))
    SMono(teamMailboxRepository.createTeamMailbox(marketing)).block()
    SMono(teamMailboxRepository.createTeamMailbox(sales)).block()
    SMono(teamMailboxRepository.addMember(marketing, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("sales", CanSendFromContract.DOMAIN))).block())
      .isFalse
  }

  @Test
  def teamMailboxMemberCannotSendAsTheAliasOfAnotherTeamMailbox(): Unit = {
    val marketing = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    val sales = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("sales"))
    SMono(teamMailboxRepository.createTeamMailbox(marketing)).block()
    SMono(teamMailboxRepository.createTeamMailbox(sales)).block()
    SMono(teamMailboxRepository.addMember(marketing, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()
    addAliasMapping(Username.fromLocalPartWithDomain("sales-alias", CanSendFromContract.DOMAIN), Username.fromLocalPartWithDomain("sales", CanSendFromContract.DOMAIN))

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("sales-alias", CanSendFromContract.DOMAIN))).block())
      .isFalse
  }


  @Test
  def teamMailboxMemberCanSendAsTeamMailboxInADomainAlias(): Unit = {
    val teamMailbox = TeamMailbox(CanSendFromContract.DOMAIN, TeamMailboxName("marketing"))
    SMono(teamMailboxRepository.createTeamMailbox(teamMailbox)).block()
    SMono(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.asMember(CanSendFromContract.USER))).block()
    addDomainMapping(CanSendFromContract.OTHER_DOMAIN, CanSendFromContract.DOMAIN, Mapping.Type.DomainAlias)

    assertThat(SMono(testee.userCanSendFromReactive(CanSendFromContract.USER, Username.fromLocalPartWithDomain("marketing", CanSendFromContract.OTHER_DOMAIN))).block())
      .isTrue
  }
}
