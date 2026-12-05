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

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream

import io.netty.buffer.{ByteBuf, Unpooled}
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.compression.DecompressionException
import io.netty.handler.codec.http.{DefaultHttpResponse, DefaultLastHttpContent, HttpContent, HttpHeaderNames, HttpResponse, HttpResponseStatus, HttpVersion}
import io.netty.util.AsciiString
import org.assertj.core.api.Assertions.{assertThat, assertThatThrownBy}
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class BoundedRemoteContentDecompressorTest {
  @Test
  def shouldCapMaximumAllocationToIntegerRange(): Unit = {
    assertThat(BoundedRemoteContentDecompressor.maximumAllocation(Int.MaxValue.toLong + 1))
      .isEqualTo(Int.MaxValue)
  }

  @Test
  def shouldPreserveMaximumAllocationWithinIntegerRange(): Unit = {
    assertThat(BoundedRemoteContentDecompressor.maximumAllocation(20 * 1024 * 1024))
      .isEqualTo(20 * 1024 * 1024)
  }

  @ParameterizedTest
  @ValueSource(strings = Array("zstd", "br", "snappy", "ZSTD", "gzip, zstd"))
  def shouldRejectContentEncodingsWithoutTotalOutputBound(encoding: String): Unit = {
    val channel = new EmbeddedChannel(new BoundedRemoteContentDecompressor.ZlibOnlyContentDecompressor(1024))

    assertThatThrownBy(() => exchange(channel, HttpHeaderNames.CONTENT_ENCODING, encoding, "x".getBytes(StandardCharsets.UTF_8)))
      .isInstanceOf(classOf[DecompressionException])
  }

  @ParameterizedTest
  @ValueSource(strings = Array("zstd, chunked", "br, chunked"))
  def shouldRejectTransferEncodingsWithoutTotalOutputBound(encoding: String): Unit = {
    val channel = new EmbeddedChannel(new BoundedRemoteContentDecompressor.ZlibOnlyContentDecompressor(1024))

    assertThatThrownBy(() => exchange(channel, HttpHeaderNames.TRANSFER_ENCODING, encoding, "x".getBytes(StandardCharsets.UTF_8)))
      .isInstanceOf(classOf[DecompressionException])
  }

  @ParameterizedTest
  @ValueSource(strings = Array("identity", "chunked"))
  def shouldPassUnencodedContentThrough(encoding: String): Unit = {
    val payload: Array[Byte] = "plain".getBytes(StandardCharsets.UTF_8)
    val channel = new EmbeddedChannel(new BoundedRemoteContentDecompressor.ZlibOnlyContentDecompressor(1024))

    val (_, body) = exchange(channel, HttpHeaderNames.TRANSFER_ENCODING, encoding, payload)

    assertThat(body).isEqualTo(payload)
  }

  @Test
  def shouldDecodeGzip(): Unit = {
    val payload: Array[Byte] = "hello".getBytes(StandardCharsets.UTF_8)
    val channel = new EmbeddedChannel(new BoundedRemoteContentDecompressor.ZlibOnlyContentDecompressor(1024))

    val (response, body) = exchange(channel, HttpHeaderNames.CONTENT_ENCODING, "gzip", gzip(payload))

    assertThat(response.headers().contains(HttpHeaderNames.CONTENT_ENCODING)).isFalse
    assertThat(body).isEqualTo(payload)
  }

  @Test
  def shouldAdvertiseOnlyZlibEncodings(): Unit =
    assertThat(BoundedRemoteContentDecompressor.ACCEPTED_ENCODINGS).isEqualTo("gzip, deflate")

  private def exchange(channel: EmbeddedChannel, header: AsciiString, encoding: String, content: Array[Byte]): (HttpResponse, Array[Byte]) = {
    val response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK)
    response.headers().set(header, encoding)
    channel.writeInbound(response, new DefaultLastHttpContent(Unpooled.wrappedBuffer(content)))
    channel.finish()

    val decodedResponse: HttpResponse = channel.readInbound[HttpResponse]()
    val body = new ByteArrayOutputStream()
    Iterator.continually(channel.readInbound[AnyRef]())
      .takeWhile(_ != null)
      .foreach {
        case httpContent: HttpContent =>
          val buffer: ByteBuf = httpContent.content()
          val bytes = new Array[Byte](buffer.readableBytes())
          buffer.readBytes(bytes)
          body.write(bytes)
          httpContent.release()
        case _ => ()
      }
    (decodedResponse, body.toByteArray)
  }

  private def gzip(payload: Array[Byte]): Array[Byte] = {
    val output = new ByteArrayOutputStream()
    val gzipOutput = new GZIPOutputStream(output)
    gzipOutput.write(payload)
    gzipOutput.close()
    output.toByteArray
  }
}
