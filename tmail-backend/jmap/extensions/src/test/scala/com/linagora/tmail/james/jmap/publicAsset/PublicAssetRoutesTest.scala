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

package com.linagora.tmail.james.jmap.publicAsset

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.util.UUID

import io.netty.handler.codec.http.HttpMethod
import org.apache.james.core.Username
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.{AfterEach, BeforeEach, Test}
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{mock, when}
import play.api.libs.json.Json
import reactor.core.publisher.Mono
import reactor.netty.DisposableServer
import reactor.netty.http.server.HttpServer

class PublicAssetRoutesTest {
  private val publicAssetRepository: PublicAssetRepository = mock(classOf[PublicAssetRepository])
  private var server: DisposableServer = _

  @BeforeEach
  def setUp(): Unit = {
    val getAsset = new PublicAssetRoutes(publicAssetRepository).routes()
      .filter(_.getEndpoint.getMethod.equals(HttpMethod.GET))
      .findFirst().get()
    server = HttpServer.create()
      .port(0)
      .route(routes => routes.get("/publicAsset/{username}/{assetId}", (request, response) => getAsset.getAction.handleRequest(request, response)))
      .bindNow()
  }

  @AfterEach
  def tearDown(): Unit = server.disposeNow()

  @Test
  def getAssetShouldNotTellTheClientTheMessageOfAnUnexpectedError(): Unit = {
    when(publicAssetRepository.get(any[Username](), any[PublicAssetId]())).thenReturn(Mono.error(new RuntimeException("Can not reach s3.internal.tld")))

    val response = HttpClient.newHttpClient().send(
      HttpRequest.newBuilder(URI.create(s"http://localhost:${server.port()}/publicAsset/bob@domain.tld/${UUID.randomUUID()}")).build(),
      HttpResponse.BodyHandlers.ofString())

    assertThat(response.statusCode()).isEqualTo(500)
    assertThat((Json.parse(response.body()) \ "detail").as[String]).isEqualTo("Internal server error")
  }
}
