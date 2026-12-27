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

package com.linagora.tmail.jmap.aibot.scribe

import java.nio.charset.StandardCharsets
import java.util.stream
import java.util.stream.Stream
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import com.linagora.tmail.jmap.aibot.scribe.AIChatCompletionRoutes.{LOGGER, RELAYED_HEADERS}
import com.linagora.tmail.jmap.aibot.{BoundedRequestBody, RequestBodyTooLargeException}
import com.linagora.tmail.scribe.{ChatCompletionResult, ScribeClient}
import io.netty.handler.codec.http.HttpHeaderNames.{CACHE_CONTROL, CONTENT_ENCODING, CONTENT_LENGTH, CONTENT_TYPE, RETRY_AFTER}
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus.{BAD_REQUEST, INTERNAL_SERVER_ERROR, REQUEST_ENTITY_TOO_LARGE, UNAUTHORIZED}
import io.netty.util.AsciiString
import jakarta.inject.{Inject, Named}
import org.apache.james.core.Username
import org.apache.james.jmap.HttpConstants.JSON_CONTENT_TYPE
import org.apache.james.jmap.core.ProblemDetails
import org.apache.james.jmap.exceptions.UnauthorizedException
import org.apache.james.jmap.http.Authenticator
import org.apache.james.jmap.http.rfc8621.InjectionKeys
import org.apache.james.jmap.json.ResponseSerializer
import org.apache.james.jmap.{Endpoint, JMAPRoute, JMAPRoutes}
import org.apache.james.metrics.api.MetricFactory
import org.slf4j.{Logger, LoggerFactory}
import play.api.libs.json.Json
import reactor.core.publisher.Mono
import reactor.core.scala.publisher.SMono
import reactor.netty.http.server.{HttpServerRequest, HttpServerResponse}

object AIChatCompletionRoutes {
  val LOGGER: Logger = LoggerFactory.getLogger(classOf[AIChatCompletionRoutes])

  // The other headers of the gateway describe its internals: spend of the API key, provider, URL of the model, cookies...
  private val RELAYED_HEADERS: Seq[AsciiString] = Seq(CONTENT_TYPE, CONTENT_ENCODING, CACHE_CONTROL, RETRY_AFTER)
}

class AIChatCompletionRoutes @Inject()(@Named(InjectionKeys.RFC_8621) val authenticator: Authenticator,
                                       val scribeClient: ScribeClient,
                                       val metricFactory: MetricFactory,
                                       val applyWhenFilter: ApplyWhenFilter) extends JMAPRoutes {
  private val jmapAiUri = "/ai/v1/chat/completions"

  override def routes(): stream.Stream[JMAPRoute] = Stream.of(
    JMAPRoute.builder
      .endpoint(new Endpoint(HttpMethod.POST, jmapAiUri))
      .action(this.post)
      .corsHeaders,
    JMAPRoute.builder
      .endpoint(new Endpoint(HttpMethod.OPTIONS, jmapAiUri))
      .action(JMAPRoutes.CORS_CONTROL)
      .noCorsHeaders)

  private def post(request: HttpServerRequest, response: HttpServerResponse): Mono[Void] =
    SMono(authenticator.authenticate(request))
      .flatMap(mailbox =>
        SMono(applyWhenFilter.isEligible(mailbox.getUser))
          .map(_.booleanValue())
          .flatMap {
            case true => postRequest(mailbox.getUser, request, response)
            case false =>
              respondDetails(response, ProblemDetails(status = UNAUTHORIZED, detail = "User is not eligible for AI chat completion"))
          })
      .onErrorResume {
        case e: UnauthorizedException =>
          LOGGER.warn("Unauthorized", e)
          respondDetails(e.addHeaders(response), ProblemDetails(status = UNAUTHORIZED, detail = e.getMessage))
        case e: IllegalArgumentException =>
          respondDetails(response, ProblemDetails(status = BAD_REQUEST, detail = e.getMessage))
        case e: RequestBodyTooLargeException =>
          respondDetails(response, ProblemDetails(status = REQUEST_ENTITY_TOO_LARGE, detail = e.getMessage))
        case e =>
          LOGGER.error("Unexpected error upon calling LLM chat completion {}", request.uri(), e)
          respondDetails(response, ProblemDetails(status = INTERNAL_SERVER_ERROR, detail = "Unexpected error upon calling the AI service"))
      }
      .asJava()
      .`then`

  private def postRequest(user: Username, request: HttpServerRequest, response: HttpServerResponse): SMono[Unit] =
    BoundedRequestBody.read(request)
      .switchIfEmpty(SMono.just(Array.emptyByteArray))
      .flatMap(input => SMono.fromPublisher(metricFactory.decoratePublisherWithTimerMetric("JMAP-ai-chat-completion",
          scribeClient.proxyChatCompletions(user, input))))
      .flatMap(result => sendResponse(response, result)
        .`then`())

  private def sendResponse(response: HttpServerResponse, chatCompletionResult: ChatCompletionResult): SMono[Void] = {
    val result = response.status(chatCompletionResult.status())

    RELAYED_HEADERS.foreach(name => chatCompletionResult.headers().getAll(name)
      .forEach(value => result.addHeader(name, value)))
    result.header(CONTENT_LENGTH, Integer.toString(chatCompletionResult.body().length))

    SMono.fromPublisher(result.sendByteArray(SMono.just(chatCompletionResult.body()))
      .`then`())
  }

  private def respondDetails(httpServerResponse: HttpServerResponse, details: ProblemDetails): SMono[Unit] =
    SMono.fromCallable(() => ResponseSerializer.serialize(details))
      .map(Json.stringify)
      .map(_.getBytes(StandardCharsets.UTF_8))
      .flatMap(bytes =>
        SMono.fromPublisher(httpServerResponse.status(details.status)
            .header(CONTENT_TYPE, JSON_CONTENT_TYPE)
            .header(CONTENT_LENGTH, Integer.toString(bytes.length))
            .sendByteArray(SMono.just(bytes))
            .`then`)
          .`then`)
}
