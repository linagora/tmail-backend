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

import java.net.URL

import com.google.inject.AbstractModule
import com.google.inject.multibindings.Multibinder
import com.linagora.tmail.james.jmap.event.ApplyWhenFilter
import com.linagora.tmail.james.jmap.method.CapabilityIdentifier.LINAGORA_APPLICATIVE_ACCOUNTS
import jakarta.inject.Inject
import org.apache.james.core.Username
import org.apache.james.jmap.core.CapabilityIdentifier.CapabilityIdentifier
import org.apache.james.jmap.core.{Capability, CapabilityFactory, CapabilityProperties, UrlPrefixes}
import org.apache.james.utils.{ClassName, GuiceLoader, NamingScheme}
import org.slf4j.{Logger, LoggerFactory}
import play.api.libs.json.{JsObject, Json}
import reactor.core.scala.publisher.SMono

import scala.util.Try

case class ApplicativeAccountsProperties(url: Option[URL], useIntent: Boolean) extends CapabilityProperties {
  override def jsonify(): JsObject =
    Json.obj("useIntent" -> useIntent) ++
      url.map(value => Json.obj("url" -> value.toString)).getOrElse(Json.obj())
}

case class ApplicativeAccountsCapability(properties: ApplicativeAccountsProperties,
                                         identifier: CapabilityIdentifier = LINAGORA_APPLICATIVE_ACCOUNTS) extends Capability

object ApplicativeAccountsCapabilityFactory {
  private val LOGGER: Logger = LoggerFactory.getLogger(classOf[ApplicativeAccountsCapabilityFactory])

  // Loaded at startup so that a misconfigured class fails fast; only when enabled so that a disabled
  // capability never requires the bindings of its filter (eg the SaaS account repository)
  private def applyWhen(configuration: ApplicativeAccountsConfiguration, guiceLoader: GuiceLoader): ApplyWhenFilter =
    configuration.applyWhen
      .filter(_ => configuration.enabled)
      .map(className => Try(guiceLoader.withNamingSheme[ApplyWhenFilter](NamingScheme.IDENTITY).instantiate(new ClassName(className)))
        .fold(e => throw new IllegalArgumentException(s"Failed to load `${ApplicativeAccountsConfiguration.APPLY_WHEN_PROPERTY}` filter `$className`", e),
          filter => filter))
      .getOrElse(new ApplyWhenFilter.Always())
}

class ApplicativeAccountsCapabilityFactory(configuration: ApplicativeAccountsConfiguration,
                                           applyWhen: ApplyWhenFilter) extends CapabilityFactory {
  private val capability: Capability = ApplicativeAccountsCapability(ApplicativeAccountsProperties(configuration.url, configuration.useIntent))

  @Inject
  def this(jmapConfig: JMAPExtensionConfiguration, guiceLoader: GuiceLoader) =
    this(jmapConfig.applicativeAccountsConfiguration,
      ApplicativeAccountsCapabilityFactory.applyWhen(jmapConfig.applicativeAccountsConfiguration, guiceLoader))

  override def create(urlPrefixes: UrlPrefixes, username: Username): Capability =
    createReactive(urlPrefixes, username).block()

  override def createReactive(urlPrefixes: UrlPrefixes, username: Username): SMono[Capability] =
    if (configuration.enabled) {
      SMono(applyWhen.isEligible(username))
        .filter(_.booleanValue())
        .map(_ => capability)
        // Lenient: an optional capability must not fail the whole session
        .onErrorResume(e => {
          ApplicativeAccountsCapabilityFactory.LOGGER.warn("Failed to evaluate applicative accounts eligibility for {}, omitting the capability", username.asString(), e)
          SMono.empty
        })
    } else {
      SMono.empty
    }

  override def id(): CapabilityIdentifier = LINAGORA_APPLICATIVE_ACCOUNTS
}

class ApplicativeAccountsCapabilitiesModule extends AbstractModule {
  override def configure(): Unit = {
    Multibinder.newSetBinder(binder(), classOf[CapabilityFactory])
      .addBinding()
      .to(classOf[ApplicativeAccountsCapabilityFactory])
  }
}
