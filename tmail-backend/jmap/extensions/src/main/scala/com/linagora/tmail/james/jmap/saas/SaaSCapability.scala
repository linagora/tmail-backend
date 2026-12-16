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

import com.google.inject.AbstractModule
import com.google.inject.multibindings.Multibinder
import com.linagora.tmail.james.jmap.method.CapabilityIdentifier.LINAGORA_SAAS
import com.linagora.tmail.saas.api.{DomainSendingValidator, SaaSAccountRepository}
import com.linagora.tmail.saas.model.{SaaSAccount}
import jakarta.inject.Inject
import org.apache.james.core.Username
import org.apache.james.jmap.core.CapabilityIdentifier.CapabilityIdentifier
import org.apache.james.jmap.core.{Capability, CapabilityFactory, CapabilityProperties, UrlPrefixes}
import org.slf4j.{Logger, LoggerFactory}
import play.api.libs.json.{JsObject, Json}
import reactor.core.scala.publisher.SMono

import scala.jdk.OptionConverters._

case class SaaSCapabilityProperties(saasAccount: SaaSAccount, mailDnsConfigurationValidated: Boolean) extends CapabilityProperties {
  override def jsonify(): JsObject = Json.obj("isPaying" -> saasAccount.isPaying,
    "canUpgrade" -> saasAccount.canUpgrade,
    "mailDnsConfigurationValidated" -> mailDnsConfigurationValidated)
}

final case class SaaSCapability(properties: SaaSCapabilityProperties,
                                identifier: CapabilityIdentifier = LINAGORA_SAAS) extends Capability

object SaaSCapabilityFactory {
  private val LOGGER: Logger = LoggerFactory.getLogger(classOf[SaaSCapabilityFactory])
}

class SaaSCapabilityFactory @Inject()(val saaSUserRepository: SaaSAccountRepository,
                                      val domainSendingValidator: DomainSendingValidator) extends CapabilityFactory {
  override def create(urlPrefixes: UrlPrefixes, username: Username): Capability =
    this.createReactive(urlPrefixes, username).block()

  override def createReactive(urlPrefixes: UrlPrefixes, username: Username): SMono[Capability] =
    SMono(saaSUserRepository.getSaaSAccount(username))
      .flatMap(saaSPlan => mailDnsConfigurationValidated(username)
        .map(mailDnsValidated => SaaSCapability(SaaSCapabilityProperties(saaSPlan, mailDnsValidated))))
      // Lenient: an optional capability must not fail the whole session
      .onErrorResume(e => {
        SaaSCapabilityFactory.LOGGER.warn("Failed to load the SaaS account of {}, omitting the SaaS capability", username.asString(), e)
        SMono.empty
      })

  // Domain level status: false while the domain awaits mail DNS validation, hence cannot send mails.
  private def mailDnsConfigurationValidated(username: Username): SMono[Boolean] =
    username.getDomainPart.toScala
      .map(domain => SMono(domainSendingValidator.isMailDnsConfigurationValidated(domain)).map(_.booleanValue())
        // Lenient: like domains without DNS state, considered validated
        .onErrorResume(e => {
          SaaSCapabilityFactory.LOGGER.warn("Failed to load the mail DNS configuration status of {}, considering it validated", domain.asString(), e)
          SMono.just(true)
        }))
      .getOrElse(SMono.just(true))

  override def id(): CapabilityIdentifier = LINAGORA_SAAS
}

class SaaSCapabilitiesModule extends AbstractModule {
  override def configure(): Unit = {
    Multibinder.newSetBinder(binder(), classOf[CapabilityFactory])
      .addBinding()
      .to(classOf[SaaSCapabilityFactory])
  }
}
