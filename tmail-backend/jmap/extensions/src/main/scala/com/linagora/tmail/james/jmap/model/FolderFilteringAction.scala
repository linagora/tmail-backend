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

package com.linagora.tmail.james.jmap.model

import com.linagora.tmail.james.jmap.CheckedRefined.given
import com.linagora.tmail.james.jmap.json.FolderFilteringActionSerializer
import com.linagora.tmail.james.jmap.method.AsEitherRequest
import eu.timepit.refined.auto._
import org.apache.james.jmap.core.Id.Id
import org.apache.james.jmap.core.SetError.SetErrorDescription
import org.apache.james.jmap.core.UnsignedInt.UnsignedInt
import org.apache.james.jmap.core.{Id, IdOrCreationReference, Properties, SetError, TargetIdCompanion}
import org.apache.james.jmap.mail.UnparsedMailboxId
import org.apache.james.jmap.method.{GetRequest, SetRequest, WithoutAccountId}
import org.apache.james.task.TaskId
import org.apache.james.task.TaskManager.Status
import play.api.libs.json.{JsObject, Json}

import scala.collection.immutable.TreeSet
import scala.util.Try

case class UnparsedFolderFilteringActionId(id: IdOrCreationReference) {
  def asTaskId: Either[IllegalArgumentException, TaskId] = FolderFilteringTaskIdUtil.liftOrThrow(this)
}

object UnparsedFolderFilteringActionId extends TargetIdCompanion[UnparsedFolderFilteringActionId]("UnparsedFolderFilteringActionId", new UnparsedFolderFilteringActionId(_), _.id) {
  def apply(id: Id): UnparsedFolderFilteringActionId = fromId(id)

  def from(taskId: TaskId): UnparsedFolderFilteringActionId = FolderFilteringTaskIdUtil.asUnparsedFolderFilteringActionId(taskId)
}

case class FolderFilteringActionIds(list: List[UnparsedFolderFilteringActionId])

object FolderFilteringTaskIdUtil {
  def asUnparsedFolderFilteringActionId(taskId: TaskId): UnparsedFolderFilteringActionId =
    UnparsedFolderFilteringActionId(Id.validate(taskId.asString()).toOption.get)

  def liftOrThrow(unparsedId: UnparsedFolderFilteringActionId): Either[IllegalArgumentException, TaskId] =
    liftOrThrow(unparsedId.id.value)

  private def liftOrThrow(value: String): Either[IllegalArgumentException, TaskId] =
    Try(TaskId.fromString(value))
      .toEither
      .left.map(e => new IllegalArgumentException("TaskId is invalid", e))
}

case class ProcessedMessageCount(value: UnsignedInt)
case class SuccessfulActions(value: UnsignedInt)
case class FailedActions(value: UnsignedInt)

object FolderFilteringActionGetRequest {
  val allSupportedProperties: Properties = Properties(
    "id", "status", "processedMessageCount", "successfulActions", "failedActions", "maximumAppliedActionReached")
  val idProperty: Properties = Properties("id")
}

case class FolderFilteringActionGetRequest(ids: FolderFilteringActionIds,
                                           properties: Option[Properties]) extends WithoutAccountId with GetRequest {
  override def idCount: Option[Int] = Some(ids.list.size)

  def validateProperties: Either[IllegalArgumentException, Properties] =
    properties match {
      case None => Right(FolderFilteringActionGetRequest.allSupportedProperties)
      case Some(value) =>
        value -- FolderFilteringActionGetRequest.allSupportedProperties match {
          case invalidProperties if invalidProperties.isEmpty() => Right(value ++ FolderFilteringActionGetRequest.idProperty)
          case invalidProperties: Properties => Left(new IllegalArgumentException(s"The following properties [${invalidProperties.format()}] are not supported."))
        }
    }
}

object FolderFilteringActionGetResponse {
  def from(list: Seq[FolderFilteringAction], requestIds: FolderFilteringActionIds): FolderFilteringActionGetResponse = {
    val requested: Set[UnparsedFolderFilteringActionId] = TreeSet.from(requestIds.list)(Ordering.by(_.id.value))
    FolderFilteringActionGetResponse(
      list = list.filter(action => requested.contains(FolderFilteringTaskIdUtil.asUnparsedFolderFilteringActionId(action.id))),
      notFound = TreeSet.from(requestIds.list.diff(list.map(action => FolderFilteringTaskIdUtil.asUnparsedFolderFilteringActionId(action.id))))(Ordering.by(_.id.value)))
  }
}

case class FolderFilteringActionGetResponse(list: Seq[FolderFilteringAction],
                                            notFound: Set[UnparsedFolderFilteringActionId])

object FolderFilteringActionCreation {
  private val knownProperties: Set[String] = Set("mailboxId")

  def validateProperties(jsObject: JsObject): Either[FolderFilteringActionCreationParseException, JsObject] = {
    if (!jsObject.keys.toSet.contains("mailboxId")) {
      return Left(FolderFilteringActionCreationParseException(SetError.invalidArguments(
        SetErrorDescription(s"Missing 'mailboxId' property"))))
    }

    (jsObject.keys.toSet -- knownProperties) match {
      case unknown if unknown.nonEmpty =>
        Left(FolderFilteringActionCreationParseException(SetError.invalidArguments(
          SetErrorDescription(s"Unsupported properties: ${unknown.mkString(", ")}"))))
      case _ => Right(jsObject)
    }
  }
}

case class FolderFilteringActionCreationId(id: Id) {
  def serialize: String = id.value
}

object FolderFilteringActionUpdateStatus {
  val CANCELED: String = "canceled"
}

case class FolderFilteringActionUpdateStatus(value: String) extends AnyVal {
  import FolderFilteringActionUpdateStatus._

  def validate: Either[IllegalArgumentException, FolderFilteringActionUpdateStatus] =
    value match {
      case CANCELED => Right(this)
      case _ => Left(new IllegalArgumentException(s"Unsupported status '$value'"))
    }
}

case class FolderFilteringActionUpdateRequest(status: FolderFilteringActionUpdateStatus) {
  def validate: Either[IllegalArgumentException, FolderFilteringActionUpdateRequest] = status.validate
    .map(_ => this)
}

object FolderFilteringActionUpdatePatchObject {
  private val knownProperties: Set[String] = Set("status")
}

case class FolderFilteringActionUpdatePatchObject(jsObject: JsObject) {
  import FolderFilteringActionUpdatePatchObject._

  def validateProperties: Either[IllegalArgumentException, JsObject] =
    jsObject.keys.toSet -- knownProperties match {
      case unknownProperties if unknownProperties.nonEmpty =>
        Left(new IllegalArgumentException(s"Unsupported properties: ${unknownProperties.mkString(", ")}"))
      case _ => Right(jsObject)
    }

  def asUpdateRequest: Either[IllegalArgumentException, FolderFilteringActionUpdateRequest] = {
    for {
      validatedJsObject <- validateProperties
      deserializedUpdateRequest <- FolderFilteringActionSerializer.deserializeSetUpdateRequest(validatedJsObject)
        .asEitherRequest
      updateRequest <- deserializedUpdateRequest.validate
    } yield updateRequest
  }
}

case class FolderFilteringActionNotFoundException(message: String) extends RuntimeException(message: String)

case class FolderFilteringActionCreationRequest(mailboxId: UnparsedMailboxId)

case class FolderFilteringActionSetRequest(create: Option[Map[FolderFilteringActionCreationId, JsObject]],
                                           update: Option[Map[UnparsedFolderFilteringActionId, FolderFilteringActionUpdatePatchObject]]) extends WithoutAccountId with SetRequest {
  override def idCount: Int = create.fold(0)(_.size) + update.fold(0)(_.size)
}

case class FolderFilteringActionCreationResponse(id: TaskId)

case class FolderFilteringActionUpdateResponse(json: JsObject = Json.obj())

case class FolderFilteringActionSetResponse(created: Option[Map[FolderFilteringActionCreationId, FolderFilteringActionCreationResponse]] = None,
                                            notCreated: Option[Map[FolderFilteringActionCreationId, SetError]] = None,
                                            updated: Option[Map[TaskId, FolderFilteringActionUpdateResponse]] = None,
                                            notUpdated: Option[Map[UnparsedFolderFilteringActionId, SetError]] = None) extends WithoutAccountId

case class FolderFilteringAction(id: TaskId,
                                 status: Status,
                                 processedMessageCount: ProcessedMessageCount,
                                 successfulActions: SuccessfulActions,
                                 failedActions: FailedActions,
                                 maximumAppliedActionReached: Boolean)

case class FolderFilteringActionCreationParseException(setError: SetError) extends RuntimeException
case class InvalidStatusUpdateException(message: String) extends IllegalStateException(message: String)