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

import com.linagora.tmail.james.jmap.model.LabelPatchObject.{colorProperty, displayNameProperty, descriptionProperty, updateProperties}
import org.apache.james.jmap.core.Id.Id
import org.apache.james.jmap.core.{AccountId, Properties, SetError, UuidState}
import org.apache.james.jmap.mail.Keyword
import org.apache.james.jmap.method.{SetRequest, WithAccountId}
import play.api.libs.json.{JsObject, JsString, JsValue, Json, JsNull}

case class LabelSetRequest(accountId: AccountId,
                           create: Option[Map[LabelCreationId, JsObject]],
                           update: Option[Map[UnparsedLabelId, LabelPatchObject]],
                           destroy: Option[Seq[UnparsedLabelId]]) extends WithAccountId with SetRequest {
  override def idCount: Int = create.fold(0)(_.size) + update.fold(0)(_.size) + destroy.fold(0)(_.size)
}

case class LabelCreationId(id: Id)

case class LabelCreationResponse(id: LabelId,
                                 keyword: Keyword)

case class LabelSetResponse(accountId: AccountId,
                            oldState: Option[UuidState],
                            newState: UuidState,
                            created: Option[Map[LabelCreationId, LabelCreationResponse]],
                            notCreated: Option[Map[LabelCreationId, SetError]],
                            updated: Option[Map[LabelId, LabelUpdateResponse]],
                            notUpdated: Option[Map[UnparsedLabelId, SetError]],
                            destroyed: Option[Seq[LabelId]],
                            notDestroyed: Option[Map[UnparsedLabelId, SetError]])

object LabelPatchObject {
  private val displayNameProperty: String = "displayName"
  private val colorProperty: String = "color"
  private val descriptionProperty: String = "description"
  private val updateProperties: Set[String] = Set(displayNameProperty, colorProperty, descriptionProperty)
}

case class LabelPatchObject(value: Map[String, JsValue]) {
  def validate(): Either[LabelPatchUpdateValidationException, ValidatedLabelPatchObject] =
    for {
      _ <- validateProperties
      displayName <- validateDisplayName
      color <- validateColor
      description <- validateDescription
    } yield {
      ValidatedLabelPatchObject(displayName, color, description)
    }

  def validateProperties: Either[LabelPatchUpdateValidationException, LabelPatchObject] =
    value.find(mapEntry => !updateProperties.contains(mapEntry._1))
      .map(e => Left(LabelPatchUpdateValidationException("Some unknown properties were specified", Some(e._1))))
      .getOrElse(Right(this))

  private def validateColor: Either[LabelPatchUpdateValidationException, Option[ColorUpdate]] =
    value.get(colorProperty) match {
      case Some(jsValue) => jsValue match {
        case JsString(aString) => Color.validate(aString) match {
          case Right(color: Color) => Right(Some(ColorUpdate(Some(color))))
          case Left(e: IllegalArgumentException) => Left(LabelPatchUpdateValidationException(e.getMessage, Some(colorProperty)))
        }
        case JsNull => Right(Some(ColorUpdate(None)))
        case _ => Left(LabelPatchUpdateValidationException("Expecting a JSON string as an argument", Some(colorProperty)))
      }
      case None => Right(None)
    }

  private def validateDescription: Either[LabelPatchUpdateValidationException, Option[DescriptionUpdate]] =
    value.get(descriptionProperty) match {
      case Some(jsValue) => jsValue match {
        case JsString(aString) => LabelDescription.validate(aString) match {
          case Right(description) => Right(Some(DescriptionUpdate(Some(description))))
          case Left(e: IllegalArgumentException) => Left(LabelPatchUpdateValidationException(e.getMessage, Some(descriptionProperty)))
        }
        case JsNull => Right(Some(DescriptionUpdate(None)))
        case _ => Left(LabelPatchUpdateValidationException("Expecting a JSON string as an argument", Some(descriptionProperty)))
      }
      case None => Right(None)
    }

  private def validateDisplayName: Either[LabelPatchUpdateValidationException, Option[DisplayName]] =
    value.get(displayNameProperty) match {
      case Some(jsValue) => jsValue match {
        case JsString(aString) => DisplayName.validate(aString) match {
          case Right(displayName) => Right(Some(displayName))
          case Left(e: IllegalArgumentException) => Left(LabelPatchUpdateValidationException(e.getMessage, Some(displayNameProperty)))
        }
        case _ => Left(LabelPatchUpdateValidationException("Expecting a JSON string as an argument", Some(displayNameProperty)))
      }
      case None => Right(None)
    }
}

case class ValidatedLabelPatchObject(displayNameUpdate: Option[DisplayName] = None,
                                     colorUpdate: Option[ColorUpdate] = None,
                                     descriptionUpdate: Option[DescriptionUpdate] = None)

case class LabelUpdateResponse(json: JsObject = Json.obj())

case class LabelPatchUpdateValidationException(error: String, property: Option[String] = None) extends IllegalArgumentException {
  def asProperty: Option[Properties] = property.map(value => Properties.toProperties(Set(value)))
}