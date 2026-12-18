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

import com.linagora.tmail.team.{TMailCanSendFrom, TeamMailbox, TeamMailboxMember, TeamMailboxRepositoryImpl}
import org.apache.james.core.{Domain, MailAddress, Username}
import org.apache.james.dnsservice.api.DNSService
import org.apache.james.domainlist.lib.DomainListConfiguration
import org.apache.james.domainlist.memory.MemoryDomainList
import org.apache.james.events.delivery.InVmEventDelivery
import org.apache.james.events.{InVMEventBus, MemoryEventDeadLetters, RetryBackoffConfiguration}
import org.apache.james.jmap.api.identity.{DefaultIdentitySupplier, IdentityCreationRequest, IdentityRepository, IdentityTextSignatureUpdate, IdentityUpdateRequest}
import org.apache.james.jmap.api.model.{Identity, IdentityId, IdentityName, MayDeleteIdentity, TextSignature}
import org.apache.james.jmap.memory.identity.MemoryCustomIdentityDAO
import org.apache.james.mailbox.inmemory.manager.InMemoryIntegrationResources
import org.apache.james.mailbox.store.StoreSubscriptionManager
import org.apache.james.metrics.tests.RecordingMetricFactory
import org.apache.james.rrt.api.RecipientRewriteTableConfiguration
import org.apache.james.rrt.lib.AliasReverseResolverImpl
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable
import org.apache.james.user.memory.MemoryUsersRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.{BeforeEach, Test}
import org.mockito.Mockito.mock
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

class TeamMailboxIdentityRenamerTest {
  private val DOMAIN: Domain = Domain.of("linagora.com")
  private val BOB: Username = Username.of("bob@linagora.com")
  private val MARKETING: TeamMailbox = TeamMailbox.fromJava(DOMAIN, "marketing").get
  private val COMMUNICATION: TeamMailbox = TeamMailbox.fromJava(DOMAIN, "communication").get

  private var teamMailboxRepository: TeamMailboxRepositoryImpl = _
  private var identityRepository: IdentityRepository = _
  private var testee: TeamMailboxIdentityRenamer = _

  @BeforeEach
  def setUp(): Unit = {
    val mailboxManager = InMemoryIntegrationResources.defaultResources().getMailboxManager
    val subscriptionManager = new StoreSubscriptionManager(mailboxManager.getMapperFactory, mailboxManager.getMapperFactory, mailboxManager.getEventBus)
    teamMailboxRepository = new TeamMailboxRepositoryImpl(mailboxManager, subscriptionManager, mailboxManager.getMapperFactory, java.util.Set.of())

    val domainList = new MemoryDomainList(mock(classOf[DNSService]))
    domainList.configure(DomainListConfiguration.DEFAULT)
    domainList.addDomain(DOMAIN)
    val usersRepository = MemoryUsersRepository.withVirtualHosting(domainList)
    usersRepository.addUser(BOB, "secret")
    val recipientRewriteTable = new MemoryRecipientRewriteTable()
    recipientRewriteTable.setUsersRepository(usersRepository)
    recipientRewriteTable.setDomainList(domainList)
    recipientRewriteTable.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED)
    val canSendFrom = new TMailCanSendFrom(new AliasReverseResolverImpl(recipientRewriteTable), teamMailboxRepository, mailboxManager)
    val eventBus = new InVMEventBus(new InVmEventDelivery(new RecordingMetricFactory()), RetryBackoffConfiguration.FAST, new MemoryEventDeadLetters())
    val customIdentityDAO = new MemoryCustomIdentityDAO(eventBus)
    identityRepository = new IdentityRepository(customIdentityDAO, new DefaultIdentitySupplier(canSendFrom, usersRepository))

    testee = new TeamMailboxIdentityRenamer(customIdentityDAO, mailboxManager)

    SMono(teamMailboxRepository.createTeamMailbox(MARKETING)).block()
    SMono(teamMailboxRepository.addMember(MARKETING, TeamMailboxMember.asMember(BOB))).block()
  }

  @Test
  def renameShouldMoveTheIdentitiesToTheNewAddress(): Unit = {
    saveIdentity(MARKETING.asMailAddress, "marketing")

    rename()

    assertThat(customIdentities().map(_.email).asJava)
      .containsOnly(COMMUNICATION.asMailAddress)
  }

  @Test
  def renameShouldRenameTheIdentitiesNamedAfterTheTeamMailbox(): Unit = {
    saveIdentity(MARKETING.asMailAddress, "marketing")

    rename()

    assertThat(customIdentities().map(_.name).asJava)
      .containsOnly(IdentityName("communication"))
  }

  @Test
  def renameShouldKeepTheCustomNamesAndSignatures(): Unit = {
    saveIdentity(MARKETING.asMailAddress, "Marketing team")

    rename()

    assertThat(customIdentities().map(identity => (identity.name, identity.textSignature)).asJava)
      .containsOnly((IdentityName("Marketing team"), TextSignature("signature")))
  }

  @Test
  def renameShouldNotTouchTheOtherIdentities(): Unit = {
    saveIdentity(BOB.asMailAddress(), "Bob")

    rename()

    assertThat(customIdentities().map(_.email).asJava)
      .containsOnly(BOB.asMailAddress())
  }

  @Test
  def renameShouldKeepTheIdentityIds(): Unit = {
    val identity = saveIdentity(MARKETING.asMailAddress, "Marketing team")

    rename()

    assertThat(customIdentities().map(_.id).asJava)
      .containsOnly(identity.id)
  }

  @Test
  def renameShouldMoveAnEditedServerSetIdentityToTheServerSetIdentityOfTheNewAddress(): Unit = {
    SMono(identityRepository.update(BOB, serverSetIdentityId(MARKETING.asMailAddress),
      IdentityUpdateRequest(textSignature = Some(IdentityTextSignatureUpdate(TextSignature("edited")))))).block()

    rename()

    assertThat(teamIdentities(COMMUNICATION).map(identity => (identity.id, identity.textSignature, identity.mayDelete)).asJava)
      .containsOnly((serverSetIdentityId(COMMUNICATION.asMailAddress), TextSignature("edited"), MayDeleteIdentity(false)))
  }

  private def rename(): Unit = {
    SMono(teamMailboxRepository.renameTeamMailbox(MARKETING, COMMUNICATION)).block()
    SMono(testee.rename(MARKETING, COMMUNICATION)).block()
  }

  private def saveIdentity(email: MailAddress, name: String): Identity =
    SMono(identityRepository.save(BOB, IdentityCreationRequest(
      name = Some(IdentityName(name)),
      email = email,
      replyTo = None,
      bcc = None,
      textSignature = Some(TextSignature("signature")),
      htmlSignature = None))).block()

  private def teamIdentities(teamMailbox: TeamMailbox): Seq[Identity] =
    SFlux(identityRepository.list(BOB))
      .filter(_.email.equals(teamMailbox.asMailAddress))
      .collectSeq()
      .block()

  private def serverSetIdentityId(address: MailAddress): IdentityId =
    IdentityId(UUID.nameUUIDFromBytes(address.asString().getBytes(StandardCharsets.UTF_8)))

  private def customIdentities(): Seq[Identity] =
    SFlux(identityRepository.list(BOB))
      .filter(_.mayDelete.value)
      .collectSeq()
      .block()
}
