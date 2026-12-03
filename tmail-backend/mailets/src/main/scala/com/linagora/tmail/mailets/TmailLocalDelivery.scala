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

package com.linagora.tmail.mailets

import java.util.Optional

import com.google.common.collect.{ImmutableList, ImmutableMap}
import com.linagora.tmail.mailets.TmailLocalDelivery.LOCAL_DELIVERED_MAILS_METRIC_NAME
import com.linagora.tmail.team.{TeamMailboxMailReception, TeamMailboxRepository}
import jakarta.inject.{Inject, Named}
import org.apache.commons.lang3.StringUtils
import org.apache.james.core.MailAddress
import org.apache.james.mailbox.MailboxManager
import org.apache.james.mailbox.model.MailboxConstants
import org.apache.james.metrics.api.MetricFactory
import org.apache.james.server.core.MailImpl
import org.apache.james.transport.mailets.delivery.{MailDispatcher, SimpleMailStore}
import org.apache.james.user.api.UsersRepository
import org.apache.james.util.AuditTrail
import org.apache.mailet.base.{GenericMailet, MailetUtil}
import org.apache.mailet.{Mail, ProcessingState}
import org.slf4j.{Logger, LoggerFactory}
import reactor.core.scala.publisher.SMono

import scala.jdk.CollectionConverters._

object TmailLocalDelivery {
  private val LOGGER: Logger = LoggerFactory.getLogger(classOf[TmailLocalDelivery])
  private val LOCAL_DELIVERED_MAILS_METRIC_NAME: String = "tmailLocalDeliveredMails"
  private val REFUSED_MAIL_PROCESSOR: ProcessingState = new ProcessingState("local-address-error")
}

class TmailLocalDelivery @Inject()(usersRepository: UsersRepository,
                                   @Named("mailboxmanager") mailboxManager: MailboxManager,
                                   teamMailboxRepository: TeamMailboxRepository,
                                   teamMailboxMailReception: TeamMailboxMailReception,
                                   metricFactory: MetricFactory) extends GenericMailet {
  private var mailDispatcher: MailDispatcher = _

  override def service(mail: Mail): Unit = {
    val (refused, accepted) = mail.getRecipients.asScala.partition(refusesMail)
    if (refused.nonEmpty) {
      sendToRefusedMailProcessor(mail, refused)
      mail.setRecipients(accepted.toSeq.asJava)
    }
    mailDispatcher.dispatch(mail)

    AuditTrail.entry
      .protocol("mailetcontainer")
      .action("TmailLocalDelivery")
      .parameters(() => ImmutableMap.of(
        "mailId", mail.getName,
        "mimeMessageId", Option(mail.getMessage).flatMap(message => Option(message.getMessageID)).getOrElse(""),
        "sender", mail.getMaybeSender.asString,
        "recipients", StringUtils.join(mail.getRecipients)))
      .log("Local delivery mail dispatched")
  }

  // Mail reception is checked against the ACL of the team mailbox INBOX whatever the target folder: it is about the
  // team mailbox, not about one of its folders. Refusing remote senders is up to the SMTP server, that knows them.
  // A failure to read the reception policy must not abort the delivery to the other recipients: the delivery of this
  // one goes on, and is retried by the MailDispatcher if the mailbox backend fails again.
  private def refusesMail(recipient: MailAddress): Boolean =
    TeamMailboxMailReception.teamMailboxOf(recipient.stripDetails(UsersRepository.LOCALPART_DETAIL_DELIMITER))
      .exists(teamMailbox => !SMono(teamMailboxMailReception.isMailReceptionEnabled(teamMailbox))
        .onErrorResume(e => {
          TmailLocalDelivery.LOGGER.warn("Could not read the mail reception policy of {}, delivering", teamMailbox.asMailAddress.asString, e)
          SMono.just(true)
        })
        .block())

  private def sendToRefusedMailProcessor(mail: Mail, refused: Iterable[MailAddress]): Unit = {
    TmailLocalDelivery.LOGGER.info("Mail {} refused by team mailboxes {}: their mail reception is disabled", mail.getName, refused.mkString(", "))
    val refusedMail = MailImpl.builder
      .name("reception-disabled-" + mail.getName)
      .sender(mail.getMaybeSender)
      .addRecipients(refused.toSeq.asJava)
      .mimeMessage(mail.getMessage)
      .state(TmailLocalDelivery.REFUSED_MAIL_PROCESSOR.getValue)
      .build
    try {
      getMailetContext.sendMail(refusedMail)
    } finally {
      refusedMail.dispose()
    }
  }

  override def getMailetInfo(): String = "TMail local delivery mailet"

  // Lets the mailet container refuse to start when the processor of refused mails is not configured
  override def requiredProcessingState(): java.util.Collection[ProcessingState] =
    ImmutableList.of(TmailLocalDelivery.REFUSED_MAIL_PROCESSOR)

  override def init(): Unit = {
    mailDispatcher = MailDispatcher.builder
      .mailStore(SimpleMailStore.builder
        .mailboxAppender(new TMailMailboxAppender(teamMailboxRepository, mailboxManager))
        .usersRepository(usersRepository)
        .folder(MailboxConstants.INBOX)
        .metric(metricFactory.generate(LOCAL_DELIVERED_MAILS_METRIC_NAME))
        .build)
      .consume(getInitParameter("consume", true))
      .onMailetException(getInitParameter("onMailetException", Mail.ERROR))
      .retries(MailetUtil.getInitParameterAsInteger(getInitParameter("retries"), Optional.of(MailDispatcher.RETRIES)))
      .mailetContext(getMailetContext)
      .usersRepository(usersRepository)
      .build
  }
}
