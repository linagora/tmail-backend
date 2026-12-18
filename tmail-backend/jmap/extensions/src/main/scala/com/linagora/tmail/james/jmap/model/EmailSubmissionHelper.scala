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

import cats.implicits.toTraverseOps
import jakarta.mail.Address
import jakarta.mail.Message.RecipientType
import jakarta.mail.internet.{AddressException, InternetAddress, MimeMessage}
import org.apache.james.core.MailAddress
import org.apache.james.jmap.mail.{EmailSubmissionAddress, Envelope}
import org.apache.james.server.core.AddressFields

import scala.jdk.CollectionConverters._
import scala.util.{Failure, Success, Try}

object EmailSubmissionHelper {
  def resolveEnvelope(mimeMessage: MimeMessage, maybeEnvelope: Option[Envelope]): Try[Envelope] =
    maybeEnvelope.map(Success(_)).getOrElse(extractEnvelope(mimeMessage))

  def extractEnvelope(mimeMessage: MimeMessage): Try[Envelope] = {
    val to: List[Address] = Option(mimeMessage.getRecipients(RecipientType.TO)).toList.flatten
    val cc: List[Address] = Option(mimeMessage.getRecipients(RecipientType.CC)).toList.flatten
    val bcc: List[Address] = Option(mimeMessage.getRecipients(RecipientType.BCC)).toList.flatten
    for {
      mailFrom <- Option(mimeMessage.getFrom).toList.flatten
        .headOption
        .map(_.asInstanceOf[InternetAddress].getAddress)
        .map(s => Try(new MailAddress(s)))
        .getOrElse(Failure(new IllegalArgumentException("Implicit envelope detection requires a from field")))
        .map(EmailSubmissionAddress(_))
      rcptTo <- (to ++ cc ++ bcc)
        .map(_.asInstanceOf[InternetAddress].getAddress)
        .map(s => Try(new MailAddress(s)))
        .sequence
    } yield {
      Envelope(mailFrom, rcptTo.map(EmailSubmissionAddress(_)))
    }
  }

  // The From field defaults to the Sender field, as for MimeMessage::getFrom.
  // Left holds a field that cannot be parsed, as is.
  def senderAddresses(mimeMessage: MimeMessage): List[(String, Either[String, String])] = {
    val sender: Option[String] = Option(mimeMessage.getHeader("Sender", ","))
    val from: Option[String] = Option(mimeMessage.getHeader("From", ",")).orElse(sender)
    sender.toList.flatMap(fieldAddresses).map("sender" -> _) ++
      from.toList.flatMap(fieldAddresses).map("from" -> _)
  }

  private def fieldAddresses(field: String): List[Either[String, String]] =
    try {
      addresses(field).map(Right(_))
    } catch {
      case _: AddressException => List(Left(field))
    }

  @throws[AddressException]
  def addresses(field: String): List[String] =
    AddressFields.parse(field).asScala
      .map(_.getAddress)
      .toList
}
