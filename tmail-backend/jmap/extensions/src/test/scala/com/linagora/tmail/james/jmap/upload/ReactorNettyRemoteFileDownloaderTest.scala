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

import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.{CountDownLatch, TimeUnit}

import io.netty.buffer.{ByteBuf, Unpooled}
import io.netty.handler.ssl.util.SelfSignedCertificate
import org.apache.james.jmap.api.model.UploadMetaData
import org.assertj.core.api.Assertions.{assertThat, assertThatCode, assertThatThrownBy}
import org.junit.jupiter.api.{AfterEach, BeforeEach, Test}
import reactor.core.publisher.{Flux, Mono}
import reactor.core.scala.publisher.SMono
import reactor.netty.DisposableServer
import reactor.netty.http.Http11SslContextSpec
import reactor.netty.http.server.HttpServer

class ReactorNettyRemoteFileDownloaderTest {
  private val sourceConnectionClosed: CountDownLatch = new CountDownLatch(1)
  private val used: AtomicBoolean = new AtomicBoolean(false)
  private var server: DisposableServer = _

  @BeforeEach
  def setUp(): Unit = {
    val certificate = new SelfSignedCertificate("localhost")
    server = HttpServer.create()
      .port(0)
      .secure(ssl => ssl.sslContext(Http11SslContextSpec.forServer(certificate.certificate(), certificate.privateKey())))
      .doOnConnection(connection => connection.onDispose(() => sourceConnectionClosed.countDown()))
      // Sends a byte often enough to never reach the response timeout
      .route(routes => routes.get("/trickle", (_, response) => response
        .send(Flux.interval(Duration.ofMillis(50)).onBackpressureDrop().map[ByteBuf](_ => Unpooled.copiedBuffer("x", StandardCharsets.UTF_8)),
          (_: ByteBuf) => true))
        .get("/file", (_, response) => response.sendString(Mono.just("content"))))
      .bindNow()
  }

  @AfterEach
  def tearDown(): Unit = server.disposeNow()

  @Test
  def shouldFailAndReleaseTheSourceWhenTheTransferExceedsTheTotalTimeout(): Unit = {
    assertThatThrownBy(() => download(totalTimeout = Duration.ofSeconds(1), maximumSize = 1024 * 1024))
      .isInstanceOf(classOf[RemoteUploadTimeoutException])

    assertThat(sourceConnectionClosed.await(5, TimeUnit.SECONDS)).isTrue
    assertThat(used.get()).isFalse
  }

  @Test
  def shouldFailAndReleaseTheSourceAsSoonAsTheMaximumSizeIsExceeded(): Unit = {
    assertThatThrownBy(() => download(totalTimeout = Duration.ofSeconds(15), maximumSize = 5))
      .isInstanceOf(classOf[RemoteUploadTooLargeException])

    assertThat(sourceConnectionClosed.await(5, TimeUnit.SECONDS)).isTrue
    assertThat(used.get()).isFalse
  }

  @Test
  def shouldNotInterruptTheStorageUponTheTotalTimeout(): Unit = {
    download(testee(totalTimeout = Duration.ofSeconds(2)), "/file", 1024)(_ => SMono(Mono.delay(Duration.ofSeconds(3)))
      .flatMap(_ => {
        used.set(true)
        SMono.empty[UploadMetaData]
      }))

    assertThat(used.get()).isTrue
  }

  @Test
  def shouldRejectAnImportAboveTheMaximumOfConcurrentOnesThenAcceptItOnceOneEnded(): Unit = {
    val downloader = testee(totalTimeout = Duration.ofSeconds(15), maxConcurrentImports = 1)

    download(downloader, "/file", 1024)(_ => {
      assertThatThrownBy(() => download(downloader, "/file", 1024)(_ => SMono.empty))
        .isInstanceOf(classOf[RemoteUploadCapacityException])
      used.set(true)
      SMono.empty
    })

    assertThat(used.get()).isTrue
    assertThatCode(() => download(downloader, "/file", 1024)(_ => SMono.empty)).doesNotThrowAnyException()
  }

  private def download(totalTimeout: Duration, maximumSize: Long): UploadMetaData =
    download(testee(totalTimeout), "/trickle", maximumSize)(_ => SMono.defer(() => {
      used.set(true)
      SMono.empty[UploadMetaData]
    }))

  private def download(downloader: ReactorNettyRemoteFileDownloader, path: String, maximumSize: Long)
                      (use: DownloadedRemoteFile => SMono[UploadMetaData]): UploadMetaData =
    downloader.withDownloadedFile(ValidatedRemoteUrl(URI.create(s"https://localhost:${server.port()}$path"), requiresSsrfValidation = false), maximumSize)(use)
      .block(scala.concurrent.duration.Duration(20, TimeUnit.SECONDS))

  private def testee(totalTimeout: Duration, maxConcurrentImports: Int = 20): ReactorNettyRemoteFileDownloader = {
    val configuration = UploadFromUrlConfiguration(enabled = true,
      allowedSources = Seq(AllowedRemoteSource.parse(s"https://localhost:${server.port()}").toOption.get),
      sourceTrustAllSslCerts = true,
      sourceTotalTimeout = totalTimeout,
      maxConcurrentImports = maxConcurrentImports)
    new ReactorNettyRemoteFileDownloader(configuration, null)
  }
}
