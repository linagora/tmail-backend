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

package com.linagora.tmail.james.jmap.upload

import java.util.Locale

import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.compression.DecompressionException
import io.netty.handler.codec.http.HttpContentDecompressor
import reactor.netty.{Connection, NettyPipeline}

object BoundedRemoteContentDecompressor {
  // Netty bounds each decode() by maxAllocation only for zlib. Its zstd and brotli decoders
  // do not bound the total output, so a small bomb would exhaust the heap on the event loop.
  // Those encodings are neither advertised nor decoded: a response using them, as its Content-Encoding or
  // as its Transfer-Encoding (that Netty decodes too), fails.
  private val DECODED_ENCODINGS: Set[String] = Set("gzip", "x-gzip", "deflate", "x-deflate")
  private val UNENCODED: Set[String] = Set("identity", "chunked")

  val ACCEPTED_ENCODINGS: String = "gzip, deflate"

  def install(connection: Connection, maximumSize: Long): Unit = {
    val pipeline = connection.channel().pipeline()
    if (pipeline.get(NettyPipeline.HttpDecompressor) == null) {
      val decompressor = new ZlibOnlyContentDecompressor(maximumAllocation(maximumSize))
      if (pipeline.get(NettyPipeline.ReactiveBridge) == null) {
        pipeline.addLast(NettyPipeline.HttpDecompressor, decompressor)
      } else {
        pipeline.addBefore(NettyPipeline.ReactiveBridge, NettyPipeline.HttpDecompressor, decompressor)
      }
    }
  }

  private[upload] def maximumAllocation(maximumSize: Long): Int =
    Math.min(maximumSize, Int.MaxValue.toLong).toInt

  private[upload] class ZlibOnlyContentDecompressor(maximumAllocation: Int) extends HttpContentDecompressor(false, maximumAllocation) {
    override protected def newContentDecoder(encoding: String): EmbeddedChannel =
      encoding.trim.toLowerCase(Locale.US) match {
        case decoded if DECODED_ENCODINGS.contains(decoded) => super.newContentDecoder(encoding)
        case unencoded if UNENCODED.contains(unencoded) => null
        case _ => throw new DecompressionException(s"Unsupported encoding: $encoding")
      }
  }
}
