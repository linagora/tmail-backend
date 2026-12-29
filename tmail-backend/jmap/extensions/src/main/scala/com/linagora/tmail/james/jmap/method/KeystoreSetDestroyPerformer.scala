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

import com.linagora.tmail.encrypted.{KeyId, KeystoreManager}
import com.linagora.tmail.james.jmap.model.KeystoreSetRequest
import jakarta.inject.Inject
import org.apache.james.jmap.core.SetError
import org.apache.james.jmap.core.SetError.SetErrorDescription
import org.apache.james.jmap.method.SetTargetResolver
import org.apache.james.jmap.method.SetTargetResolver.TargetKeys
import org.apache.james.jmap.routes.ProcessingContext
import org.apache.james.mailbox.MailboxSession
import reactor.core.scala.publisher.{SFlux, SMono}

case class DestroyResults(values: Seq[DestroyResult]) {
  def retrieveDestroyed: List[KeyId] = values.collect {
    case DestroySuccess(id) => id
  }.toList

  def retrieveNotDestroyed: Map[KeyId, SetError] = values.collect {
    case failure: DestroyFailure => failure.id -> failure.asKeystoreSetError
  }.toMap
}

sealed trait DestroyResult
case class DestroySuccess(id: KeyId) extends DestroyResult
case class DestroyFailure(id: KeyId, throwable: Throwable) extends DestroyResult {
  def asKeystoreSetError: SetError = throwable match {
    case e: IllegalArgumentException => SetError.invalidArguments(SetErrorDescription(e.getMessage))
    case _ => SetError.serverFail(SetErrorDescription(throwable.getMessage))
  }
}

object KeystoreSetDestroyPerformer {
  private val TARGET_KEYS: TargetKeys[KeyId] = TargetKeys("key", _.value, serverId => KeyId(serverId.value.value))
}

class KeystoreSetDestroyPerformer @Inject()(keystore: KeystoreManager) {

  def destroy(mailboxSession: MailboxSession, request: KeystoreSetRequest, processingContext: ProcessingContext): SMono[DestroyResults] =
    SFlux.fromIterable(SetTargetResolver.destroys(request.destroy.getOrElse(List()), KeystoreSetDestroyPerformer.TARGET_KEYS, processingContext))
      .flatMapSequential(target => target.resolution
        .fold(e => SMono.just[DestroyResult](DestroyFailure(target.errorKey, e)),
          _ => destroy(mailboxSession, target.errorKey)))
      .collectSeq()
      .map(DestroyResults(_))

  private def destroy(mailboxSession: MailboxSession, id: KeyId): SMono[DestroyResult] =
    SMono.fromPublisher(keystore.delete(mailboxSession.getUser, KeyId(id.value)))
      .`then`(SMono.just(DestroySuccess(id)))
      .onErrorResume(e => SMono.just(DestroyFailure(id, e)))
}
