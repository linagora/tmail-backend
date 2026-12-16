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

package com.linagora.tmail.james.jmap.saas

import java.net.URI

import com.linagora.tmail.saas.api.DomainSendingValidator
import com.linagora.tmail.saas.api.memory.MemorySaaSAccountRepository
import com.linagora.tmail.saas.model.SaaSAccount
import org.apache.james.core.{Domain, Username}
import org.apache.james.jmap.core.UrlPrefixes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import play.api.libs.json.Json
import reactor.core.publisher.Mono

class SaaSCapabilityFactoryTest {
  private val BOB: Username = Username.of("bob@domain.tld")
  private val URL_PREFIXES: UrlPrefixes = UrlPrefixes(new URI("http://localhost"), new URI("ws://localhost"))

  private def capability(repository: MemorySaaSAccountRepository) =
    new SaaSCapabilityFactory(repository, new DomainSendingValidator(repository))
      .createReactive(URL_PREFIXES, BOB)
      .blockOption()
      .map(_.properties.jsonify())

  @Test
  def shouldOmitCapabilityWhenAccountLookupFails(): Unit = {
    val repository = new MemorySaaSAccountRepository {
      override def getSaaSAccount(username: Username): Publisher[SaaSAccount] = Mono.error(new RuntimeException("boom"))
    }

    assertThat(capability(repository).isEmpty).isTrue
  }

  @Test
  def shouldConsiderMailDnsValidatedWhenItsLookupFails(): Unit = {
    val repository = new MemorySaaSAccountRepository {
      override def getMailDnsConfigurationValidated(domain: Domain): Publisher[java.lang.Boolean] = Mono.error(new RuntimeException("boom"))
    }
    Mono.from(repository.upsertSaasAccount(BOB, new SaaSAccount(true, true))).block()

    assertThat(capability(repository).orNull)
      .isEqualTo(Json.obj("isPaying" -> true, "canUpgrade" -> true, "mailDnsConfigurationValidated" -> true))
  }
}
