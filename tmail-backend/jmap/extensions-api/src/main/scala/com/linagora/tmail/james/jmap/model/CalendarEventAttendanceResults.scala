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

package com.linagora.tmail.james.jmap.model;

import com.linagora.tmail.james.jmap.AttendanceStatus
import org.apache.james.jmap.core.SetError
import org.apache.james.jmap.core.SetError.SetErrorDescription
import org.apache.james.jmap.mail.BlobId

object CalendarEventAttendanceResults {
  val AttendanceResult: CalendarEventAttendanceResults.type = this

  def merge(r1: CalendarEventAttendanceResults, r2: CalendarEventAttendanceResults): CalendarEventAttendanceResults =
    CalendarEventAttendanceResults(
      done = r1.done ++ r2.done,
      notFound = (r1.notFound ++ r2.notFound).reduceOption((notFound1, notFound2) => notFound1.merge(notFound2)),
      notDone = (r1.notDone ++ r2.notDone).reduceOption((notDone1, notDone2) => notDone1.merge(notDone2)))

  def notFound(blobId: BlobId): CalendarEventAttendanceResults = CalendarEventAttendanceResults(notFound = Some(CalendarEventNotFound(Set(blobId.value))))

  def empty: CalendarEventAttendanceResults = CalendarEventAttendanceResults()

  def done(eventAttendanceEntry: EventAttendanceStatusEntry): CalendarEventAttendanceResults =
    CalendarEventAttendanceResults(List(eventAttendanceEntry))

  def done(blobId: String, eventAttendanceStatus: AttendanceStatus): CalendarEventAttendanceResults =
    done(EventAttendanceStatusEntry(blobId, eventAttendanceStatus))

  def notDone(notParsable: CalendarEventNotParsable): CalendarEventAttendanceResults =
    notParsable.value match {
      case set if set.isEmpty => CalendarEventAttendanceResults()
      case _ => CalendarEventAttendanceResults(notDone = Some(CalendarEventNotDone(notParsable.asSetErrorMap)))
    }

  def notDone(blobId: BlobId, throwable: Throwable): CalendarEventAttendanceResults =
    CalendarEventAttendanceResults(notDone = Some(CalendarEventNotDone(Map(blobId.value -> asSetError(throwable)))), done = List(), notFound = None)

  private def asSetError(throwable: Throwable): SetError = throwable match {
    case _: InvalidCalendarFileException | _: IllegalArgumentException =>
      SetError.invalidPatch(SetErrorDescription(throwable.getMessage))
    case _ =>
      SetError.serverFail(SetErrorDescription(throwable.getMessage))
  }
}

case class CalendarEventAttendanceResults(done: List[EventAttendanceStatusEntry] = List(),
                                          notFound: Option[CalendarEventNotFound] = Option.empty,
                                          notDone: Option[CalendarEventNotDone] = Option.empty)

object EventAttendanceStatusEntry {
  def of(blobId: BlobId, eventAttendanceStatus: AttendanceStatus, isFree: Boolean): EventAttendanceStatusEntry = EventAttendanceStatusEntry(blobId.value.value, eventAttendanceStatus, Some(isFree))
}

case class EventAttendanceStatusEntry(blobId: String,
                                      eventAttendanceStatus: AttendanceStatus,
                                      isFree: Option[Boolean] = None)