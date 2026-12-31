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

import java.io.InputStream
import java.util.concurrent.{ConcurrentHashMap, Semaphore, TimeoutException}

import io.netty.channel.ConnectTimeoutException
import io.netty.handler.codec.http.HttpHeaderNames.{ACCEPT_ENCODING, CONTENT_ENCODING, CONTENT_LENGTH, CONTENT_TYPE}
import io.netty.handler.codec.http.HttpMethod.GET
import io.netty.handler.codec.http.HttpResponseStatus.OK
import io.netty.handler.ssl.SslHandshakeTimeoutException
import io.netty.handler.ssl.util.InsecureTrustManagerFactory
import io.netty.handler.timeout.{ReadTimeoutException, WriteTimeoutException}
import jakarta.inject.{Inject, Singleton}
import org.apache.commons.io.output.UnsynchronizedByteArrayOutputStream
import org.apache.james.core.Username
import org.apache.james.jmap.api.model.UploadMetaData
import org.apache.james.util.ReactorUtils
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.SMono
import reactor.netty.ByteBufFlux
import reactor.netty.http.Http11SslContextSpec
import reactor.netty.http.client.{HttpClient, HttpClientResponse, HttpClientSecurityUtils}
import reactor.netty.internal.shaded.reactor.pool.{PoolAcquirePendingLimitException, PoolAcquireTimeoutException}
import reactor.netty.tcp.SslProvider

import scala.jdk.DurationConverters._
import scala.util.Try

@Singleton
class ReactorNettyRemoteFileDownloader @Inject()(configuration: UploadFromUrlConfiguration,
                                                  ssrfValidator: SsrfRemoteUrlValidator) extends RemoteFileDownloader {
  private val sslContextSpec: SslProvider.GenericSslContextSpec[_] = configuration.sourceTrustAllSslCerts match {
    case true => Http11SslContextSpec.forClient()
      .configure(builder => {
        builder.trustManager(InsecureTrustManagerFactory.INSTANCE)
        ()
      })
    case false => Http11SslContextSpec.forClient()
  }

  private val sslProvider = SslProvider.builder()
    .sslContext(sslContextSpec)
    .handlerConfigurator(HttpClientSecurityUtils.HOSTNAME_VERIFICATION_CONFIGURER)
    .build()

  private val baseClient = HttpClient.create()
    .disableRetry(true)
    .followRedirect(false)
    .secure(sslProvider)
    .responseTimeout(configuration.sourceResponseTimeout)
    .headers(headers => headers.set(ACCEPT_ENCODING, BoundedRemoteContentDecompressor.ACCEPTED_ENCODINGS))

  private val httpClient = if (configuration.usesSsrfProtection) {
    baseClient.resolver(ssrfValidator.addressResolverGroup)
  } else {
    baseClient
  }

  // Each import holds its file in memory
  private val availableImports: Semaphore = new Semaphore(configuration.maxConcurrentImports)
  // Without it, one user could take every import slot of the node
  private val importsByUser: ConcurrentHashMap[Username, Integer] = new ConcurrentHashMap()

  override def withDownloadedFile(remoteUrl: ValidatedRemoteUrl,
                                  maximumSize: Long,
                                  user: Username)
                                 (use: DownloadedRemoteFile => SMono[UploadMetaData]): SMono[UploadMetaData] =
    SMono(Mono.using[UploadMetaData, Username](
      () => acquireImport(user),
      (_: Username) => download(remoteUrl, maximumSize)
        // Not bounded by the total timeout: interrupting the storage could leave a blob that nothing references
        .flatMap(file => SMono.defer(() => use(file)).subscribeOn(ReactorUtils.BLOCKING_CALL_WRAPPER))
        .asJava(),
      (holder: Username) => releaseImport(holder)))

  private def acquireImport(user: Username): Username = {
    acquireUserSlot(user)
    if (!availableImports.tryAcquire()) {
      releaseUserSlot(user)
      throw RemoteUploadCapacityException()
    }
    user
  }

  // Checked first: a user at their limit does not take a slot of the node, even briefly
  private def acquireUserSlot(user: Username): Unit =
    importsByUser.compute(user, (_, count) => Option(count).map(_.intValue()) match {
      case None => Integer.valueOf(1)
      case Some(current) if current >= configuration.maxConcurrentImportsPerUser => throw RemoteUploadCapacityException()
      case Some(current) => Integer.valueOf(current + 1)
    })

  private def releaseImport(user: Username): Unit = {
    availableImports.release()
    releaseUserSlot(user)
  }

  // Drops the entry with the last import, so that the map does not grow with the number of users
  private def releaseUserSlot(user: Username): Unit =
    importsByUser.computeIfPresent(user, (_, count) => if (count.intValue() <= 1) {
      null
    } else {
      Integer.valueOf(count.intValue() - 1)
    })

  private def download(remoteUrl: ValidatedRemoteUrl, maximumSize: Long): SMono[DownloadedRemoteFile] =
    SMono.defer(() =>
      validateIfNeeded(remoteUrl)
        .flatMap(_ => fetch(remoteUrl, maximumSize)))
      // The response timeout only bounds the inactivity: a source sending a byte from time to time never reaches it
      .timeout(configuration.sourceTotalTimeout.toScala)
      .onErrorResume {
        case exception: RemoteUploadException => SMono.error(exception)
        case exception if isPoolAcquireFailure(exception) => SMono.error(RemoteUploadCapacityException(exception))
        case exception if isTimeout(exception) => SMono.error(RemoteUploadTimeoutException(exception))
        case exception => SMono.error(RemoteUpstreamException(exception))
      }

  private def validateIfNeeded(remoteUrl: ValidatedRemoteUrl): SMono[Unit] =
    if (remoteUrl.requiresSsrfValidation) {
      ssrfValidator.validate(remoteUrl.uri)
    } else {
      SMono.just(())
    }

  private def fetch(remoteUrl: ValidatedRemoteUrl,
                    maximumSize: Long): SMono[DownloadedRemoteFile] = {
    val client = httpClient.doOnConnected(connection => BoundedRemoteContentDecompressor.install(connection, maximumSize))
    val request: HttpClient.RequestSender = client.request(GET)
      .uri(remoteUrl.uri)

    SMono.fromPublisher(request
      .response((response: HttpClientResponse, body: ByteBufFlux) =>
        handleResponse(response, body, maximumSize))
      .single())
  }

  private def handleResponse(response: HttpClientResponse,
                             body: ByteBufFlux,
                             maximumUploadSize: Long): Publisher[DownloadedRemoteFile] = {
    val unsupportedEncoding = hasUnsupportedEncoding(response)
    val contentLength: Option[Long] = identityContentLength(response, unsupportedEncoding)

    (response.status(), unsupportedEncoding, contentLength) match {
      case (status, _, _) if status != OK => Mono.error(RemoteUpstreamException())
      case (_, true, _) => Mono.error(RemoteUpstreamException())
      case (_, _, Some(length)) if length > maximumUploadSize => Mono.error(RemoteUploadTooLargeException(Some(length)))
      case _ => receive(body, maximumUploadSize)
        .map(content => DownloadedRemoteFile(Option(response.responseHeaders().get(CONTENT_TYPE)), content))
    }
  }

  // Reading the body through a blocking InputStream would hold a thread at the pace of the source
  private def receive(body: ByteBufFlux, maximumSize: Long): Mono[InputStream] =
    body.asByteArray()
      .collect[UnsynchronizedByteArrayOutputStream](() => UnsynchronizedByteArrayOutputStream.builder().get(),
        (received: UnsynchronizedByteArrayOutputStream, bytes: Array[Byte]) => {
          val size: Long = received.size().toLong + bytes.length
          if (size > maximumSize) {
            throw RemoteUploadTooLargeException(Some(size))
          }
          received.write(bytes)
        })
      .map(_.toInputStream)

  private def hasUnsupportedEncoding(response: HttpClientResponse): Boolean =
    Option(response.responseHeaders().get(CONTENT_ENCODING))
      .toSeq
      .flatMap(_.split(","))
      .map(_.trim)
      .filter(_.nonEmpty)
      .exists(encoding => !encoding.equalsIgnoreCase("identity"))

  private def identityContentLength(response: HttpClientResponse, unsupportedEncoding: Boolean): Option[Long] =
    if (unsupportedEncoding) {
      None
    } else {
      Option(response.responseHeaders().get(CONTENT_LENGTH))
        .flatMap(value => Try(value.toLong).toOption)
        .filter(_ >= 0)
    }

  private def isTimeout(exception: Throwable): Boolean = exception match {
    case _: ConnectTimeoutException |
         _: SslHandshakeTimeoutException |
         _: ReadTimeoutException |
         _: WriteTimeoutException |
         _: TimeoutException => true
    case _ => false
  }

  private def isPoolAcquireFailure(exception: Throwable): Boolean = exception match {
    case _: PoolAcquirePendingLimitException |
         _: PoolAcquireTimeoutException => true
    case _ => false
  }
}
