/** ******************************************************************
 * As a subpart of Twake Mail, this file is edited by Linagora.    *
 * *
 * https://twake-mail.com/                                         *
 * https://linagora.com                                            *
 * *
 * This file is subject to The Affero Gnu Public License           *
 * version 3.                                                      *
 * *
 * https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 * *
 * This program is distributed in the hope that it will be         *
 * useful, but WITHOUT ANY WARRANTY; without even the implied      *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 * PURPOSE. See the GNU Affero General Public License for          *
 * more details.                                                   *
 * ****************************************************************** */
package com.linagora.tmail.jmap.aibot.redationalHelper

import com.linagora.tmail.common.quota.{AiQuotaExceededException, QuotaRefusal}
import com.linagora.tmail.james.jmap.CheckedRefined.given
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import com.linagora.tmail.jmap.aibot.CapabilityIdentifier.LINAGORA_AIBOT
import com.linagora.tmail.jmap.aibot.json.AiBotSerializer
import com.linagora.tmail.redactionalhelper.AIRedactionalHelper
import eu.timepit.refined.auto._
import jakarta.inject.Inject
import org.apache.james.core.Username
import org.apache.james.jmap.core.CapabilityIdentifier.{CapabilityIdentifier, JMAP_CORE}
import org.apache.james.jmap.core.Invocation.{Arguments, MethodName}
import org.apache.james.jmap.core.{ErrorCode, Invocation, SessionTranslator}
import org.apache.james.jmap.method.{InvocationWithContext, MethodRequiringAccountId, standardErrorMessage}
import org.apache.james.jmap.routes.SessionSupplier
import org.apache.james.mailbox.model.{FetchGroup, MessageId, MessageResult}
import org.apache.james.mailbox.{MailboxSession, MessageIdManager}
import org.apache.james.metrics.api.MetricFactory
import org.apache.james.mime4j.dom.Message
import org.apache.james.mime4j.message.DefaultMessageBuilder
import org.apache.james.mime4j.stream.MimeConfig
import org.apache.james.util.mime.MessageContentExtractor
import org.reactivestreams.Publisher
import play.api.libs.json._
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.SMono

import java.util.Optional

case class MessageNotFoundException(id: MessageId) extends IllegalArgumentException(){
  override def getMessage: String = s"Message with id ${id.serialize()} not found"}

class AiSuggestionMethod @Inject()(val aiBotService: AIRedactionalHelper,
                                   val metricFactory: MetricFactory,
                                   val sessionSupplier: SessionSupplier,
                                   val sessionTranslator: SessionTranslator,
                                   val messageIdManager: MessageIdManager,
                                   val messageIdFactory: MessageId.Factory,
                                   val applyWhenFilter: ApplyWhenFilter)
  extends MethodRequiringAccountId[AiBotSuggestReplyRequest] {

  override val methodName: Invocation.MethodName = MethodName("AiBot/Suggest")

  override val requiredCapabilities: Set[CapabilityIdentifier] = Set(JMAP_CORE,LINAGORA_AIBOT)

  override def getRequest(mailboxSession: MailboxSession, invocation: Invocation): Either[Exception, AiBotSuggestReplyRequest] =
    AiBotSerializer.deserializeRequest(invocation.arguments.value).asEither.left.map(error =>
      new IllegalArgumentException(standardErrorMessage(error)))


  override def doProcess(capabilities: Set[CapabilityIdentifier], invocation: InvocationWithContext, mailboxSession: MailboxSession, request: AiBotSuggestReplyRequest): Publisher[InvocationWithContext] =
    SMono(applyWhenFilter.isEligible(mailboxSession.getUser))
      .map(_.booleanValue())
      .flatMap {
        case true => suggest(invocation, mailboxSession, request)
        case false => SMono.just(notEligible(invocation))
      }

  private def suggest(invocation: InvocationWithContext, mailboxSession: MailboxSession, request: AiBotSuggestReplyRequest): SMono[InvocationWithContext] =
    SMono(getEmail(mailboxSession, request)
      .flatMap(mailContent => aiBotService.suggestContent(actor(mailboxSession), request.userInput, mailContent))
      .map(res => AiBotSuggestReplyResponse.from(request.accountId, res))
      .map(response => Invocation(
          methodName,
          Arguments(AiBotSerializer.serializeResponse(response).as[JsObject]),
          invocation.invocation.methodCallId))
      .map(InvocationWithContext(_, invocation.processingContext)))
      .onErrorResume {
        case e: AiQuotaExceededException => SMono.just(quotaExceeded(invocation, e.refusal()))
        case e => SMono.error(e)
      }

  // The error names the window that blocks and when it resets, so that the client words it for the user.
  private def quotaExceeded(invocation: InvocationWithContext, refusal: QuotaRefusal): InvocationWithContext =
    InvocationWithContext(
      Invocation(Invocation.ERROR_METHOD_NAME,
        Arguments(Json.obj(
          "type" -> "ai_quota_exceeded",
          "description" -> refusal.gatewayMessage(),
          "window" -> refusal.window().jsonValue(),
          "resets_at" -> refusal.resetsAt().toString)),
        invocation.invocation.methodCallId),
      invocation.processingContext)

  // With a delegated account, the session is the one of the account (getUser) but the person who asks is the one
  // who logged in: the suggestion is counted for them.
  private def actor(mailboxSession: MailboxSession): Username =
    mailboxSession.getLoggedInUser.orElse(mailboxSession.getUser)

  private def notEligible(invocation: InvocationWithContext): InvocationWithContext =
    InvocationWithContext(
      Invocation.error(ErrorCode.Forbidden, "User is not eligible for AI features", invocation.invocation.methodCallId),
      invocation.processingContext)

  private def getEmail(mailboxSession: MailboxSession, request: AiBotSuggestReplyRequest): Mono[Optional[String]] =
    request.emailId match {
      case Some(id) =>
        val messageId: MessageId = messageIdFactory.fromString(id)
        val messageIds = java.util.Collections.singletonList(messageId)

        Mono.from(messageIdManager.getMessagesReactive(
            messageIds,
            FetchGroup.FULL_CONTENT,
            mailboxSession))
          .switchIfEmpty(Mono.error(MessageNotFoundException(messageId)))
          .flatMap(messageResult => extractEmailContent(messageResult))
      case None =>
        Mono.just(Optional.empty())
    }

  private def extractEmailContent(messageResult: MessageResult): Mono[Optional[String]] =
    Mono.fromCallable(() => {
      val messageBuilder = new DefaultMessageBuilder()
      messageBuilder.setMimeEntityConfig(MimeConfig.DEFAULT)
      val mimeMessage: Message = messageBuilder.parseMessage(messageResult.getFullContent.getInputStream)
      val extractor = new MessageContentExtractor().extract(mimeMessage)
      extractor.getTextBody
    })
}