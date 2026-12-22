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

package com.linagora.tmail.jmap.aibot

import java.io.ByteArrayOutputStream

import io.netty.handler.codec.http.HttpHeaderNames.CONTENT_LENGTH
import org.apache.james.jmap.core.MaxSizeRequest
import reactor.core.scala.publisher.SMono
import reactor.netty.http.server.HttpServerRequest

case class RequestBodyTooLargeException(maxSize: Long) extends RuntimeException(s"The request body exceeds $maxSize bytes")

object BoundedRequestBody {
  val MAX_SIZE: Long = MaxSizeRequest.DEFAULT

  // Counts the bytes as they are received, so that an oversized body is refused without being held in memory
  def read(request: HttpServerRequest, maxSize: Long = MAX_SIZE): SMono[Array[Byte]] =
    Option(request.requestHeaders().get(CONTENT_LENGTH))
      .flatMap(_.trim.toLongOption)
      .filter(_ > maxSize)
      .map(_ => SMono.error[Array[Byte]](RequestBodyTooLargeException(maxSize)))
      .getOrElse(SMono.fromPublisher(request.receive()
          .asByteArray()
          .collect(() => new ByteArrayOutputStream(), (buffer: ByteArrayOutputStream, chunk: Array[Byte]) => {
            if (buffer.size().toLong + chunk.length > maxSize) {
              throw RequestBodyTooLargeException(maxSize)
            }
            buffer.write(chunk)
          }))
        .filter(_.size() > 0)
        .map(_.toByteArray))
}
