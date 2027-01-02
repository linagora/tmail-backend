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
import com.linagora.tmail.james.jmap.json.FirebaseSubscriptionSerializer
import com.linagora.tmail.james.jmap.method.CapabilityIdentifier.LINAGORA_FIREBASE
import com.linagora.tmail.james.jmap.method.FirebaseSubscriptionSetCreatePerformer.CreationResults
import com.linagora.tmail.james.jmap.model.{FirebaseSubscriptionSetRequest, FirebaseSubscriptionSetResponse, UnparsedFirebaseSubscriptionId}
import eu.timepit.refined.auto._
import jakarta.inject.Inject
import org.apache.james.jmap.core.CapabilityIdentifier.{CapabilityIdentifier, JMAP_CORE}
import org.apache.james.jmap.core.Invocation.{Arguments, MethodName}
import org.apache.james.jmap.core.{ClientId, Id, Invocation, JmapRfc8621Configuration, ServerId}
import org.apache.james.jmap.method.{InvocationWithContext, MethodWithoutAccountId, PostCreateTargets, SetTargetResolver}
import org.apache.james.jmap.routes.{ProcessingContext, SessionSupplier}
import org.apache.james.lifecycle.api.Startable
import org.apache.james.mailbox.MailboxSession
import org.apache.james.metrics.api.MetricFactory
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.SMono

class FirebaseSubscriptionSetMethod @Inject()(val serializer: FirebaseSubscriptionSerializer,
                                              val createPerformer: FirebaseSubscriptionSetCreatePerformer,
                                              val updatePerformer: FirebaseSubscriptionSetUpdatePerformer,
                                              val deletePerformer: FirebaseSubscriptionSetDeletePerformer,
                                              val metricFactory: MetricFactory,
                                              val sessionSupplier: SessionSupplier,
                                              val configuration: JmapRfc8621Configuration) extends MethodWithoutAccountId[FirebaseSubscriptionSetRequest] with PostCreateTargets with Startable {

  override val requiredCapabilities: Set[CapabilityIdentifier] = Set(JMAP_CORE, LINAGORA_FIREBASE)
  override val methodName: MethodName = MethodName("FirebaseRegistration/set")

  override def getRequest(invocation: Invocation): Either[Exception, FirebaseSubscriptionSetRequest] =
    serializer.deserializeFirebaseSubscriptionSetRequest(invocation.arguments.value).asEitherRequest
      .flatMap(request => request.validate(configuration).map(_ => request))

  override def doProcess(capabilities: Set[CapabilityIdentifier], invocation: InvocationWithContext, mailboxSession: MailboxSession, request: FirebaseSubscriptionSetRequest): Publisher[InvocationWithContext] =
    for {
      _ <- FirebaseSubscriptionTargets.conflictingUpdateTargets(request, invocation.processingContext)
        .fold(error => SMono.error[Unit](error), _ => SMono.just(()))
      created <- createPerformer.create(request, mailboxSession.getUser)
      contextAfterCreate = recordCreationIdInProcessingContext(created, invocation.processingContext)
      updated <- updatePerformer.update(request, mailboxSession.getUser, contextAfterCreate)
      destroyed <- deletePerformer.deleteFirebaseSubscriptions(request, mailboxSession, contextAfterCreate)
    } yield InvocationWithContext(
      invocation = Invocation(
        methodName = methodName,
        arguments = Arguments(serializer.serialize(FirebaseSubscriptionSetResponse(
          created = created.created.filter(_.nonEmpty),
          notCreated = created.notCreated.filter(_.nonEmpty),
          updated = Some(updated.updated).filter(_.nonEmpty),
          notUpdated = Some(updated.notUpdated).filter(_.nonEmpty),
          destroyed = Some(destroyed.destroyed).filter(_.nonEmpty),
          notDestroyed = Some(destroyed.retrieveErrors).filter(_.nonEmpty)))),
        methodCallId = invocation.invocation.methodCallId),
      processingContext = contextAfterCreate)

  private def recordCreationIdInProcessingContext(results: CreationResults, processingContext: ProcessingContext):ProcessingContext =
    results.created.getOrElse(Map())
      .foldLeft(processingContext)({
        case (processingContext, (creationId, result)) =>
          processingContext.recordCreatedId(ClientId(creationId.id), ServerId(Id.validate(result.id.serialize).toOption.get))
      })

}

private[method] object FirebaseSubscriptionTargets {
  val keys: SetTargetResolver.TargetKeys[UnparsedFirebaseSubscriptionId] =
    SetTargetResolver.TargetKeys("Firebase registration", _.id.value, serverId => UnparsedFirebaseSubscriptionId(serverId.value))

  def conflictingUpdateTargets(request: FirebaseSubscriptionSetRequest, context: ProcessingContext): Either[IllegalArgumentException, Unit] =
    SetTargetResolver.conflictingUpdateTargets(
      targets = request.update.toSeq.flatMap(_.keys),
      localCreationIds = request.create.toSeq.flatMap(_.keys).map(id => ClientId(id.id)).toSet,
      keys = keys,
      context = context)
}
