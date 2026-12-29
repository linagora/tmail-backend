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

import com.linagora.tmail.james.jmap.label.LabelRepository
import com.linagora.tmail.james.jmap.model.{LabelId, LabelNotFoundException, LabelPatchUpdateValidationException, LabelReadOnlyException, LabelSetRequest, LabelUpdateResponse, UnparsedLabelId, ValidatedLabelPatchObject}
import jakarta.inject.Inject
import org.apache.james.core.Username
import org.apache.james.jmap.api.change.State
import org.apache.james.jmap.core.SetError
import org.apache.james.jmap.core.SetError.SetErrorDescription
import org.apache.james.jmap.method.SetTargetResolver
import org.apache.james.jmap.routes.ProcessingContext
import org.apache.james.util.ReactorUtils
import reactor.core.scala.publisher.{SFlux, SMono}

sealed trait LabelUpdateResult

case class LabelUpdateFailure(id: UnparsedLabelId, exception: Throwable) extends LabelUpdateResult {
  def asSetError: SetError = exception match {
    case e: LabelPatchUpdateValidationException => SetError.invalidArguments(SetErrorDescription(e.error), e.asProperty)
    case e: LabelNotFoundException => SetError.notFound(SetErrorDescription(e.getMessage))
    case _: LabelReadOnlyException => SetError.forbidden(SetErrorDescription(exception.getMessage))
    case e: IllegalArgumentException => SetError.invalidArguments(SetErrorDescription(e.getMessage), None)
    case _ => SetError.serverFail(SetErrorDescription(exception.getMessage))
  }
}

case class LabelUpdateSuccess(id: LabelId) extends LabelUpdateResult

case class LabelUpdateResults(results: Seq[LabelUpdateResult]) {
  def updated: Map[LabelId, LabelUpdateResponse] =
    results.flatMap(result => result match {
      case success: LabelUpdateSuccess => Some((success.id, LabelUpdateResponse()))
      case _ => None
    }).toMap

  def notUpdated: Map[UnparsedLabelId, SetError] =
    results.flatMap(result => result match {
      case failure: LabelUpdateFailure => Some(failure.id, failure.asSetError)
      case _ => None
    }).toMap
}

class LabelSetUpdatePerformer @Inject()(val labelRepository: LabelRepository,
                                        val stateFactory : State.Factory) {
  def update(request: LabelSetRequest, username: Username, processingContext: ProcessingContext): SMono[LabelUpdateResults] =
    SFlux.fromIterable(SetTargetResolver.updates(request.update.getOrElse(Map()).toSeq, LabelTargets.keys, processingContext))
      .flatMap(target => {
        val unparsedId: UnparsedLabelId = target.errorKey
        val either: Either[Throwable, SMono[LabelUpdateResult]] = for {
          patch <- target.resolution.map(_._2)
          labelId <- unparsedId.asLabelId
          validatedPatch <- patch.validate()
        } yield {
          updateLabel(username, labelId, validatedPatch)
        }
        either.fold(e => SMono.just[LabelUpdateResult](LabelUpdateFailure(unparsedId, e)),
          sMono => sMono
            .onErrorResume(e => SMono.just[LabelUpdateResult](LabelUpdateFailure(unparsedId, e))))
      }, maxConcurrency = ReactorUtils.DEFAULT_CONCURRENCY)
      .collectSeq()
      .map(LabelUpdateResults)

  private def updateLabel(username: Username, labelId: LabelId, validatedPatch: ValidatedLabelPatchObject): SMono[LabelUpdateResult] =
    SFlux.fromPublisher(labelRepository.getLabels(username, java.util.List.of(labelId)))
      .next()
      .switchIfEmpty(SMono.error(LabelNotFoundException(labelId)))
      .flatMap(label =>
        if (label.readOnly)
          SMono.just[LabelUpdateResult](LabelUpdateFailure(labelId.asUnparsedLabelId, LabelReadOnlyException(labelId)))
        else
          SMono.fromPublisher(labelRepository.updateLabel(username, labelId, validatedPatch.displayNameUpdate, validatedPatch.colorUpdate, validatedPatch.descriptionUpdate))
            .`then`(SMono.just[LabelUpdateResult](LabelUpdateSuccess(labelId))))
}