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

package com.linagora.tmail.james.jmap

import java.net.URI

import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import org.apache.commons.configuration2.PropertiesConfiguration
import org.apache.james.core.Username
import org.apache.james.jmap.core.UrlPrefixes
import org.apache.james.server.core.MissingArgumentException
import org.assertj.core.api.Assertions.{assertThat, assertThatThrownBy}
import org.junit.jupiter.api.Test
import play.api.libs.json.Json
import reactor.core.publisher.Mono

class ApplicativeAccountsCapabilityFactoryTest {
  private val BOB: Username = Username.of("bob@domain.tld")
  private val ALICE: Username = Username.of("alice@domain.tld")
  private val URL_PREFIXES: UrlPrefixes = UrlPrefixes(new URI("http://localhost"), new URI("ws://localhost"))
  private val ONLY_BOB: ApplyWhenFilter = username => Mono.just(username.equals(BOB))
  private val NO_ANSWER: ApplyWhenFilter = _ => Mono.empty()
  private val FAILING: ApplyWhenFilter = _ => Mono.error(new RuntimeException("boom"))

  private def parse(properties: (String, String)*): ApplicativeAccountsConfiguration = {
    val configuration = new PropertiesConfiguration
    properties.foreach { case (key, value) => configuration.addProperty(key, value) }
    ApplicativeAccountsConfiguration.from(configuration)
  }

  private def capability(configuration: ApplicativeAccountsConfiguration, filter: ApplyWhenFilter, username: Username) =
    new ApplicativeAccountsCapabilityFactory(configuration, filter)
      .createReactive(URL_PREFIXES, username)
      .blockOption()

  @Test
  def shouldBeDisabledByDefault(): Unit =
    assertThat(parse()).isEqualTo(ApplicativeAccountsConfiguration.DEFAULT)

  @Test
  def shouldParseAllProperties(): Unit =
    assertThat(parse("applicative.accounts.enabled" -> "true",
      "applicative.accounts.applyWhen" -> "com.linagora.tmail.saas.filter.SaaSPayingUser",
      "applicative.accounts.url" -> "https://settings.domain.tld/#/app-accounts/new",
      "applicative.accounts.use.intent" -> "true"))
      .isEqualTo(ApplicativeAccountsConfiguration(enabled = true,
        applyWhen = Some("com.linagora.tmail.saas.filter.SaaSPayingUser"),
        url = Some(new URI("https://settings.domain.tld/#/app-accounts/new").toURL),
        useIntent = true))

  @Test
  def shouldRejectInvalidUrl(): Unit =
    assertThatThrownBy(() => parse("applicative.accounts.url" -> "not an url"))
      .isInstanceOf(classOf[MissingArgumentException])

  @Test
  def shouldNotAdvertiseCapabilityWhenDisabled(): Unit =
    assertThat(capability(ApplicativeAccountsConfiguration.DEFAULT, new ApplyWhenFilter.Always(), BOB).isEmpty).isTrue

  @Test
  def shouldAdvertiseCapabilityWhenEnabled(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true"), new ApplyWhenFilter.Always(), BOB)
      .map(_.properties.jsonify()).orNull)
      .isEqualTo(Json.obj("useIntent" -> false))

  @Test
  def shouldExposeUrlAndIntent(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true",
        "applicative.accounts.url" -> "https://settings.domain.tld/#/app-accounts/new",
        "applicative.accounts.use.intent" -> "true"), new ApplyWhenFilter.Always(), BOB)
      .map(_.properties.jsonify()).orNull)
      .isEqualTo(Json.obj("useIntent" -> true, "url" -> "https://settings.domain.tld/#/app-accounts/new"))

  @Test
  def shouldAdvertiseCapabilityToEligibleUsers(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true"), ONLY_BOB, BOB).isDefined).isTrue

  @Test
  def shouldNotAdvertiseCapabilityToNonEligibleUsers(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true"), ONLY_BOB, ALICE).isEmpty).isTrue

  @Test
  def shouldNotAdvertiseCapabilityWhenFilterHasNoAnswer(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true"), NO_ANSWER, BOB).isEmpty).isTrue

  @Test
  def shouldNotAdvertiseCapabilityWhenFilterFails(): Unit =
    assertThat(capability(parse("applicative.accounts.enabled" -> "true"), FAILING, BOB).isEmpty).isTrue
}
