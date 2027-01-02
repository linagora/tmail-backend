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

package com.linagora.tmail.james.jmap.method

import com.linagora.tmail.james.jmap.CheckedRefined.given
import com.linagora.tmail.james.jmap.json.LabelSerializer
import com.linagora.tmail.james.jmap.label.LabelChangesPopulate
import com.linagora.tmail.james.jmap.method.CapabilityIdentifier.LINAGORA_LABEL
import com.linagora.tmail.james.jmap.method.LabelSetCreatePerformer.LabelCreationResults
import com.linagora.tmail.james.jmap.model.{LabelSetRequest, LabelSetResponse, UnparsedLabelId}
import eu.timepit.refined.auto._
import jakarta.inject.Inject
import org.apache.james.jmap.api.model.{AccountId => JavaAccountId}
import org.apache.james.jmap.core.CapabilityIdentifier.{CapabilityIdentifier, JMAP_CORE}
import org.apache.james.jmap.core.Invocation.{Arguments, MethodName}
import org.apache.james.jmap.core.{ClientId, Invocation, JmapRfc8621Configuration, ServerId, SessionTranslator, UuidState}
import org.apache.james.jmap.method.{InvocationWithContext, MethodRequiringAccountId, PostCreateTargets, SetTargetResolver}
import org.apache.james.jmap.routes.{ProcessingContext, SessionSupplier}
import org.apache.james.mailbox.MailboxSession
import org.apache.james.metrics.api.MetricFactory
import org.reactivestreams.Publisher
import play.api.libs.json.JsObject
import reactor.core.scala.publisher.SMono

class LabelSetMethod @Inject() (val createPerformer: LabelSetCreatePerformer,
                                val updatePerformer: LabelSetUpdatePerformer,
                                val deletePerformer: LabelSetDeletePerformer,
                                val labelChangesPopulate: LabelChangesPopulate,
                                val metricFactory: MetricFactory,
                                val sessionTranslator: SessionTranslator,
                                val sessionSupplier: SessionSupplier,
                                val configuration: JmapRfc8621Configuration) extends MethodRequiringAccountId[LabelSetRequest] with PostCreateTargets {
  override val methodName: Invocation.MethodName = MethodName("Label/set")
  override val requiredCapabilities: Set[CapabilityIdentifier] = Set(JMAP_CORE, LINAGORA_LABEL)

  override def doProcess(capabilities: Set[CapabilityIdentifier], invocation: InvocationWithContext, mailboxSession: MailboxSession, request: LabelSetRequest): Publisher[InvocationWithContext] =
    (for {
      _ <- LabelTargets.conflictingUpdateTargets(request, invocation.processingContext)
        .fold(error => SMono.error[Unit](error), _ => SMono.just(()))
      oldState <- retrieveState(mailboxSession)
      created <- createPerformer.createLabels(mailboxSession, request)
      contextAfterCreate = recordCreatedIds(invocation.processingContext, created)
      updated <- updatePerformer.update(request, mailboxSession.getUser, contextAfterCreate)
      destroyed <- deletePerformer.deleteLabels(request, mailboxSession, contextAfterCreate)
    } yield {
      labelChangesPopulate.populate(mailboxSession.getUser, created, destroyed, updated)
        .switchIfEmpty(SMono.just(oldState))
        .map(newState => InvocationWithContext(
            invocation = Invocation(
              methodName = methodName,
              arguments = Arguments(LabelSerializer.serializeLabelSetResponse(LabelSetResponse(
                accountId = request.accountId,
                oldState = Some(oldState),
                newState = newState,
                created = Some(created.retrieveCreated).filter(_.nonEmpty),
                notCreated = Some(created.retrieveErrors).filter(_.nonEmpty),
                updated = Some(updated.updated).filter(_.nonEmpty),
                notUpdated = Some(updated.notUpdated).filter(_.nonEmpty),
                destroyed = Some(destroyed.destroyed).filter(_.nonEmpty),
                notDestroyed = Some(destroyed.retrieveErrors).filter(_.nonEmpty))).as[JsObject]),
              methodCallId = invocation.invocation.methodCallId),
            processingContext = contextAfterCreate))
    })
      .flatMap(publisher => publisher)

  override def getRequest(mailboxSession: MailboxSession, invocation: Invocation): Either[Exception, LabelSetRequest] =
    LabelSerializer.deserializeLabelSetRequest(invocation.arguments.value).asEitherRequest
      .flatMap(request => request.validate(configuration).map(_ => request))

  private def recordCreatedIds(processingContext: ProcessingContext, created: LabelCreationResults): ProcessingContext =
    created.retrieveCreated
      .foldLeft(processingContext)({
        case (processingContext, (clientId, response)) =>
          processingContext.recordCreatedId(ClientId(clientId.id), ServerId(response.id.id))
      })

  private def retrieveState(mailboxSession: MailboxSession): SMono[UuidState] =
    SMono(labelChangesPopulate.labelChangeRepository.getLatestState(JavaAccountId.fromUsername(mailboxSession.getUser)))
      .map(UuidState.fromJava)
}

private[method] object LabelTargets {
  val keys: SetTargetResolver.TargetKeys[UnparsedLabelId] =
    SetTargetResolver.TargetKeys("label", _.id.value, serverId => UnparsedLabelId(serverId.value))

  def conflictingUpdateTargets(request: LabelSetRequest, context: ProcessingContext): Either[IllegalArgumentException, Unit] =
    SetTargetResolver.conflictingUpdateTargets(
      targets = request.update.toSeq.flatMap(_.keys),
      localCreationIds = request.create.toSeq.flatMap(_.keys).map(id => ClientId(id.id)).toSet,
      keys = keys,
      context = context)
}
