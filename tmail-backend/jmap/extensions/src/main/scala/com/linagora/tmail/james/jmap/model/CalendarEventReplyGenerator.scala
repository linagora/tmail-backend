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

import java.net.URI
import java.time.Instant
import java.util
import java.util.function.Predicate

import com.google.common.base.Preconditions
import com.linagora.tmail.james.jmap.calendar.{CalendarEventModifier, CalendarValidation}
import net.fortuna.ical4j.data.DefaultParameterFactorySupplier
import net.fortuna.ical4j.model.component.{VEvent, VTimeZone}
import net.fortuna.ical4j.model.parameter.{Cn, CuType, PartStat, Role, XParameter}
import net.fortuna.ical4j.model.property.immutable.ImmutableMethod
import net.fortuna.ical4j.model.property.{Attendee, DateProperty, DtStamp, LastModified, Method}
import net.fortuna.ical4j.model.{Calendar, Component, Parameter, ParameterFactory, Property, PropertyList}
import org.apache.james.core.MailAddress

import scala.jdk.CollectionConverters._
import scala.jdk.OptionConverters._
import scala.util.Try

case class AttendeeReply(attendee: MailAddress, partStat: PartStat, cn: Option[Cn] = None)

object CalendarEventReplyGenerator {

  val PRODID: String = "-//Linagora//TMail Calendar//EN"

  def generate(eventRequest: Calendar, attendeeReply: AttendeeReply): Calendar = {
    Preconditions.checkArgument(Option(eventRequest.getMethod).exists(method => Method.VALUE_REQUEST.equalsIgnoreCase(method.getValue)),"The method of the event request must be REQUEST".asInstanceOf[Object])
    val requestVEventOpt: Option[VEvent] = eventRequest.getComponents[VEvent](Component.VEVENT).asScala.headOption
    Preconditions.checkArgument(requestVEventOpt.isDefined, "The event request must be a VEVENT".asInstanceOf[Object])

    val requestVEvent: VEvent = requestVEventOpt.get
    val timeZone: Option[VTimeZone] = eventRequest.getComponent[VTimeZone](Component.VTIMEZONE).toScala

    def notProperties(properties: String*): Predicate[Property] = property => !properties.contains(property.getName)

    val replyProperty: util.ArrayList[Property] = Some(new util.ArrayList[Property]())
      .map(propertyList => {
        requestVEvent.getProperties[Property]
          .stream()
          .filter(notProperties(Property.ATTENDEE, Property.DTSTAMP, Property.LAST_MODIFIED))
          .filter(isOptionalDatePropertyWithoutValue.negate())
          .map(withRoundTrippableParameters)
          .forEach(e => propertyList.add(e))

        propertyList.add(withRoundTrippableParameters(buildReplyAttendee(attendeeReply)))
        val replyTime: Instant = Instant.now
        propertyList.add(new DtStamp(replyTime))
        propertyList.add(new LastModified(replyTime))

        propertyList
      }).get

    val replyPropertyList = new PropertyList(replyProperty)
    CalendarValidation.requireValid(replyPropertyList.getAll.asScala.map(_.validate()).toSeq)

    val calendar = new Calendar()
      .withDefaults()
      .withComponent(new VEvent(replyPropertyList))
      .withProdId(PRODID)
      .withProperty(ImmutableMethod.REPLY)

    // withDefaults() already sets CALSCALE, which RFC 5545 section 3.6 forbids to repeat
    Option(eventRequest.getCalendarScale).foreach(calScale => calendar.getFluentTarget.replace[Calendar](calScale))
    timeZone.map(calendar.withComponent)
    calendar.getFluentTarget
  }

  // ical4j can parse a malformed date property (eg. CREATED followed by a control character instead of ':')
  // without assigning its date, which then fails serialization with a NullPointerException: drop it from the reply.
  // DTSTART is required: it is kept so that a malformed value is rejected by validation.
  private val isOptionalDatePropertyWithoutValue: Predicate[Property] = property => property match {
    case dateProperty: DateProperty[_] if dateProperty.getName != Property.DTSTART =>
      Try(dateProperty.getDate).toOption.forall(_ == null)
    case _ => false
  }

  // ical4j decodes the RFC 6868 caret escape (^') before unquoting a parameter value: a value starting and ending with
  // a double quote, written back as ^'...^', is stripped of its quotes when parsed again, and a lone double quote can
  // not be parsed back at all. Such values are normalised so that the REPLY can be read by ical4j based receivers.
  private val DOUBLE_QUOTE: String = "\""
  private val DOUBLE_QUOTE_CHAR: Char = '"'

  private def isNotRoundTrippable(parameter: Parameter): Boolean =
    Option(parameter.getValue).exists(value => value.startsWith(DOUBLE_QUOTE) && value.endsWith(DOUBLE_QUOTE))

  // The request property is copied, so that the request calendar is left untouched
  private def withRoundTrippableParameters(property: Property): Property = {
    val notRoundTrippableParameters: Seq[Parameter] = property.getParameterList.getAll.asScala.toSeq.filter(isNotRoundTrippable)
    if (notRoundTrippableParameters.isEmpty) {
      property
    } else {
      notRoundTrippableParameters.foldLeft(CalendarEventModifier.copyProperty(property))(normalise)
    }
  }

  private def normalise(property: Property, parameter: Parameter): Property = {
    val withoutParameter: Property = property.remove[Property](parameter)
    Some(stripSurroundingDoubleQuotes(parameter.getValue))
      .filter(_.nonEmpty)
      .map(value => withoutParameter.add[Property](buildParameter(parameter.getName, value)))
      .getOrElse(withoutParameter)
  }

  // Linear time on purpose: a regex such as ^"+|"+$ takes quadratic time on a long run of inner double quotes
  private def stripSurroundingDoubleQuotes(value: String): String = {
    val start: Int = value.indexWhere(_ != DOUBLE_QUOTE_CHAR)
    if (start < 0) {
      ""
    } else {
      value.substring(start, value.lastIndexWhere(_ != DOUBLE_QUOTE_CHAR) + 1)
    }
  }

  private val PARAMETER_FACTORIES: Seq[ParameterFactory[_ <: Parameter]] = new DefaultParameterFactorySupplier().get().asScala.toSeq

  // ParameterBuilder decodes the RFC 6868 caret escapes: the value, already decoded when parsing the request, is
  // handed to the parameter factories directly so that it is not decoded a second time (eg. ^^ turned into ^)
  private def buildParameter(name: String, value: String): Parameter =
    PARAMETER_FACTORIES.find(_.supports(name))
      .map(_.createParameter(value).asInstanceOf[Parameter])
      .getOrElse(new XParameter(name, value))

  private def buildReplyAttendee(attendeeReply: AttendeeReply): Attendee =
    Some(new Attendee(new URI("mailto", attendeeReply.attendee.asString(), null))
      .withParameter(Role.REQ_PARTICIPANT)
      .withParameter(attendeeReply.partStat)
      .withParameter(CuType.INDIVIDUAL))
      .map(attendee => {
        attendeeReply.cn.map(cn => attendee.withParameter(cn))
        attendee
      }).get.getFluentTarget.asInstanceOf[Attendee]
}
