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
import com.linagora.tmail.common.chatlanguagemodel.{AiService, GatewayAttribution}
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import com.linagora.tmail.jmap.aibot.scribe.AIChatCompletionRoutes.LOGGER
import com.linagora.tmail.scribe.{ChatCompletionResult, InvalidChatCompletionRequestException, ScribeClient}
import io.netty.handler.codec.http.HttpHeaderNames.{CONTENT_LENGTH, CONTENT_TYPE}
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus.{BAD_REQUEST, INTERNAL_SERVER_ERROR, UNAUTHORIZED}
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
            case true => postRequest(request, response, mailbox.getUser)
            case false =>
              respondDetails(response, ProblemDetails(status = UNAUTHORIZED, detail = "User is not eligible for AI chat completion"))
          })
      .onErrorResume {
        case e: UnauthorizedException =>
          LOGGER.warn("Unauthorized", e)
          respondDetails(e.addHeaders(response), ProblemDetails(status = UNAUTHORIZED, detail = e.getMessage))
        case e: InvalidChatCompletionRequestException =>
          LOGGER.info("Invalid chat completion request: {}", e.getMessage)
          respondDetails(response, ProblemDetails(status = BAD_REQUEST, detail = e.getMessage))
        case e =>
          LOGGER.error("Unexpected error upon calling LLM chat completion {}", request.uri(), e)
          respondDetails(response, ProblemDetails(status = INTERNAL_SERVER_ERROR, detail = e.getMessage))
      }
      .asJava()
      .`then`

  private def postRequest(request: HttpServerRequest, response: HttpServerResponse, user: Username): SMono[Unit] =
    SMono.fromPublisher(request
        .receive()
        .aggregate()
        .asByteArray())
      // an empty body makes the aggregation complete without a value: it must still be checked, and answered with a 400
      .defaultIfEmpty(Array.emptyByteArray)
      .flatMap(input => SMono.fromPublisher(metricFactory.decoratePublisherWithTimerMetric("JMAP-ai-chat-completion",
          scribeClient.proxyChatCompletions(GatewayAttribution.of(AiService.SCRIBE, user), input))))
      .flatMap(result => sendResponse(response, result)
        .`then`())

  private def sendResponse(response: HttpServerResponse, chatCompletionResult: ChatCompletionResult): SMono[Void] = {
    val result = response.status(chatCompletionResult.status())

    chatCompletionResult.headers().entries().forEach(header => result.addHeader(header.getKey, header.getValue))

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
