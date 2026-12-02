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

package com.linagora.tmail.james.jmap.contact

import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.{Locale, UUID}

import com.google.common.collect.{HashBasedTable, ImmutableList, Table, Tables}
import com.google.inject.multibindings.Multibinder
import com.google.inject.{AbstractModule, Scopes}
import com.ibm.icu.impl.locale.XCldrStub.ImmutableMap
import org.apache.commons.lang3.StringUtils
import org.apache.commons.lang3.tuple.Pair
import org.apache.james.core.{Domain, MailAddress, Username}
import org.apache.james.events.Event
import org.apache.james.events.Event.EventId
import org.apache.james.jmap.api.model.AccountId
import org.apache.james.mime4j.dom.address.Mailbox
import org.apache.james.user.api.{DeleteUserDataTaskStep, UsernameChangeTaskStep}
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._
import scala.jdk.OptionConverters._
import scala.util.Try

case class InMemoryEmailAddressContactSearchEngineModule() extends AbstractModule {
  override def configure(): Unit = {
    bind(classOf[InMemoryEmailAddressContactSearchEngine]).in(Scopes.SINGLETON)

    bind(classOf[EmailAddressContactSearchEngine]).to(classOf[InMemoryEmailAddressContactSearchEngine])

    Multibinder.newSetBinder(binder(), classOf[UsernameChangeTaskStep])
      .addBinding()
      .to(classOf[ContactUsernameChangeTaskStep])
    Multibinder.newSetBinder(binder(), classOf[DeleteUserDataTaskStep])
      .addBinding()
      .to(classOf[ContactUserDeletionTaskStep])

    bind(classOf[MinAutoCompleteInputLength])
      .toInstance(MinAutoCompleteInputLength.ONE)
  }
}

object EmailAddressContact {
  private def computeId(mailAddress: MailAddress): UUID = UUID.nameUUIDFromBytes(mailAddress.asString().getBytes(StandardCharsets.UTF_8))

  private def computeId(mailAddress: MailAddress, addressBookId: String): UUID =
    UUID.nameUUIDFromBytes(s"${mailAddress.asString()}$addressBookId".getBytes(StandardCharsets.UTF_8))

  def of(fields: ContactFields): EmailAddressContact =
    EmailAddressContact(id = computeId(fields.address), fields = fields)

  def of(fields: ContactFields, addressBookId: String): EmailAddressContact =
    EmailAddressContact(computeId(fields.address, addressBookId), fields = fields)
}

case class EmailAddressContact(id: UUID, fields: ContactFields)

/**
 * One address can be stored several times: in several address books (eg a collected copy without a name next to the
 * contact the user saved), as a user and as a domain contact. Autocomplete folds these copies, so they neither show
 * twice nor push other addresses out of the limit. Different names of one address are all kept.
 */
object AutoCompleteFold {
  private val MAX_FETCH_SIZE: Int = 256

  // Enough hits to still fill the limit once the copies are folded
  def fetchSize(limit: Int): Int = Math.max(limit, Math.min(limit * 2, MAX_FETCH_SIZE))

  /**
   * Drops the copies without a name of an address that also has a name, then keeps the first contact of each address
   * and name, compared ignoring case. The contacts are expected best first.
   */
  def fold(contacts: Seq[EmailAddressContact], limit: Int): Seq[EmailAddressContact] = {
    val namedAddresses: Set[String] = contacts.filter(hasName).map(lowerCaseAddress).toSet
    contacts
      .filter(contact => hasName(contact) || !namedAddresses.contains(lowerCaseAddress(contact)))
      .distinctBy(contact => contact.fields.identifier())
      .take(limit)
  }

  def fold(contacts: java.util.List[EmailAddressContact], limit: Int): java.util.List[EmailAddressContact] =
    fold(contacts.asScala.toSeq, limit).asJava

  // A collected contact is often named after its address: that is no name
  private def hasName(contact: EmailAddressContact): Boolean = {
    val fullName: String = contact.fields.fullName()
    fullName.nonEmpty && !fullName.equalsIgnoreCase(contact.fields.address.asString())
  }

  private def lowerCaseAddress(contact: EmailAddressContact): String = contact.fields.address.asString().toLowerCase(Locale.US)
}

/**
 * Text can be written composed (NFC: "é" as U+00E9) or decomposed (NFD: "e" followed by U+0301).
 * Both read the same, yet they do not compare equal nor produce the same search tokens.
 *
 * Contacts are indexed and searched in their composed form so that they match whatever the form they were written in.
 */
object UnicodeNormalization {
  def nfc(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)

  def nfc(address: MailAddress): MailAddress =
    if (Normalizer.isNormalized(address.asString(), Normalizer.Form.NFC)) {
      address
    } else {
      new MailAddress(nfc(address.asString()))
    }
}

object ContactFields {
  def of(mailAddress: MailAddress, displayName: String): ContactFields = ContactFields(mailAddress, firstname = Option(displayName).getOrElse(""), surname = "")

  def of(address: MailAddress, firstname: String, surname: String): ContactFields =
    ContactFields(address, firstname = Option(firstname).getOrElse(""), surname = Option(surname).getOrElse(""))

  def of(mailbox: Mailbox): ContactFields =
    Try(new MailAddress(mailbox.getAddress))
      .map(mailAddress => ContactFields.of(mailAddress, mailbox.getName)) match {
      case scala.util.Success(value) => value.asInstanceOf[ContactFields]
      case scala.util.Failure(_) => throw new IllegalArgumentException(s"Invalid mailAddress: ${mailbox.getAddress}")
    }
}

case class ContactFields(address: MailAddress, firstname: String = "", surname: String = "") {
  def nfc(): ContactFields = ContactFields(UnicodeNormalization.nfc(address), UnicodeNormalization.nfc(firstname), UnicodeNormalization.nfc(surname))

  def contains(part: String): Boolean =
    address.asString().contains(part) || firstname.contains(part) || surname.contains(part)

  def fullName(): String =
    s"${StringUtils.defaultIfBlank(firstname, StringUtils.EMPTY)} ${StringUtils.defaultIfBlank(surname, StringUtils.EMPTY)}".trim

  def identifier(): String = s"${address.asString().toLowerCase}:${fullName().toLowerCase}"
}

case class ContactNotFoundException(mailAddress: MailAddress) extends RuntimeException {
  override def getMessage: String = s"The contact ${mailAddress.asString()} can not be found"
}

object MinAutoCompleteInputLength {
  val ONE: MinAutoCompleteInputLength = MinAutoCompleteInputLength(1)
}

case class MinAutoCompleteInputLength(value: Int)

trait EmailAddressContactSearchEngine {
  def index(accountId: AccountId, fields: ContactFields): Publisher[EmailAddressContact]

  def index(accountId: AccountId, fields: ContactFields, addressBookId: String): Publisher[EmailAddressContact]

  def index(domain: Domain, fields: ContactFields): Publisher[EmailAddressContact]

  def update(accountId: AccountId, updatedFields: ContactFields): Publisher[EmailAddressContact]

  def update(accountId: AccountId, updatedFields: ContactFields, addressBookId: String): Publisher[EmailAddressContact]

  def update(domain: Domain, updatedFields: ContactFields): Publisher[EmailAddressContact]

  def delete(accountId: AccountId, mailAddress: MailAddress): Publisher[Void]

  def delete(accountId: AccountId, mailAddress: MailAddress, addressBookId: String): Publisher[Void]

  def delete(domain: Domain, mailAddress: MailAddress): Publisher[Void]

  def autoComplete(accountId: AccountId, part: String, limit: Int = 256): Publisher[EmailAddressContact]

  def list(accountId: AccountId): Publisher[EmailAddressContact]

  def list(accountId: AccountId, addressBookId: String): Publisher[EmailAddressContact]

  def list(domain: Domain): Publisher[EmailAddressContact]

  def listDomainsContacts(): Publisher[EmailAddressContact]

  def get(accountId: AccountId, mailAddress: MailAddress): Publisher[EmailAddressContact]

  def get(domain: Domain, mailAddress: MailAddress): Publisher[EmailAddressContact]
}

trait TmailEvent extends Event

trait TmailContactUserEvent extends TmailEvent

case class TmailContactUserAddedEvent(eventId: EventId, username: Username, contact: ContactFields) extends TmailContactUserEvent {
  override def getUsername: Username = username

  override def isNoop: Boolean = false

  override def getEventId: EventId = eventId
}

class InMemoryEmailAddressContactSearchEngine extends EmailAddressContactSearchEngine {
  private val userContactList: Table[AccountId, Pair[MailAddress, Option[String]], EmailAddressContact] = Tables.synchronizedTable(HashBasedTable.create())
  private val domainContactList: Table[Domain, MailAddress, EmailAddressContact] = Tables.synchronizedTable(HashBasedTable.create())

  private def userContacts(accountId: AccountId): SFlux[EmailAddressContact] =
    SFlux.defer(userContactList.synchronized {
      SFlux.fromIterable(ImmutableList.copyOf(userContactList.row(accountId).values()).asScala)
    })

  private def userContactEntries(accountId: AccountId): SFlux[(Pair[MailAddress, Option[String]], EmailAddressContact)] =
    SFlux.defer(userContactList.synchronized {
      SFlux.fromIterable(ImmutableMap.copyOf(userContactList.row(accountId)).asScala)
    })

  private def domainContacts(domain: Domain): SFlux[EmailAddressContact] =
    SFlux.defer(domainContactList.synchronized {
      SFlux.fromIterable(ImmutableList.copyOf(domainContactList.row(domain).values()).asScala)
    })

  private def domainContacts(): SFlux[EmailAddressContact] =
    SFlux.defer(domainContactList.synchronized {
      SFlux.fromIterable(ImmutableList.copyOf(domainContactList.values()).asScala)
    })

  override def index(accountId: AccountId, fields: ContactFields): Publisher[EmailAddressContact] =
    index(accountId, EmailAddressContact.of(fields.nfc()), None)

  override def index(accountId: AccountId, fields: ContactFields, addressBookId: String): Publisher[EmailAddressContact] =
    index(accountId, EmailAddressContact.of(fields.nfc(), addressBookId), Some(addressBookId))

  private def index(accountId: AccountId, addressContact: EmailAddressContact, addressBookId: Option[String]): SMono[EmailAddressContact] =
    domainContacts()
      .filter(contact => contact.fields.address.equals(addressContact.fields.address))
      .count()
      .map(hits => hits == 0)
      .flatMap(_ => SMono.fromCallable(() => userContactList.put(accountId, Pair.of(addressContact.fields.address, addressBookId), addressContact)))
      .`then`(SMono.just(addressContact))

  override def index(domain: Domain, fields: ContactFields): Publisher[EmailAddressContact] =
    index(domain, EmailAddressContact.of(fields.nfc()))

  private def index(domain: Domain, addressContact: EmailAddressContact): Publisher[EmailAddressContact] =
    SMono.fromCallable(() => domainContactList.put(domain, addressContact.fields.address, addressContact))
      .`then`(SMono.just(addressContact))

  override def update(accountId: AccountId, updatedFields: ContactFields): Publisher[EmailAddressContact] = {
    val nfcFields = updatedFields.nfc()
    SMono.fromCallable(() => userContactList.put(accountId, Pair.of(nfcFields.address, None), EmailAddressContact.of(nfcFields)))
  }

  override def update(accountId: AccountId, updatedFields: ContactFields, addressBookId: String): Publisher[EmailAddressContact] = {
    val nfcFields = updatedFields.nfc()
    SMono.fromCallable(() => userContactList.put(accountId, Pair.of(nfcFields.address, Some(addressBookId)), EmailAddressContact.of(nfcFields, addressBookId)))
  }

  override def update(domain: Domain, updatedFields: ContactFields): Publisher[EmailAddressContact] = {
    val nfcFields = updatedFields.nfc()
    SMono.fromCallable(() => domainContactList.put(domain, nfcFields.address, EmailAddressContact.of(nfcFields)))
  }

  override def delete(accountId: AccountId, mailAddress: MailAddress): Publisher[Void] =
    userContactEntries(accountId)
      .filter { case (_, contact) => contact.fields.address == UnicodeNormalization.nfc(mailAddress) }
      .doOnNext { case (key, _) => userContactList.remove(accountId, key) }
      .thenMany(SMono.empty)

  override def delete(accountId: AccountId, mailAddress: MailAddress, addressBookId: String): Publisher[Void] =
    userContactEntries(accountId)
      .filter { case (pair, contact) => contact.fields.address == UnicodeNormalization.nfc(mailAddress) && pair.getValue.contains(addressBookId) }
      .doOnNext { case (key, _) => userContactList.remove(accountId, key) }
      .thenMany(SMono.empty)

  override def delete(domain: Domain, mailAddress: MailAddress): Publisher[Void] =
    SMono.fromCallable(() => domainContactList.remove(domain, UnicodeNormalization.nfc(mailAddress)))
      .`then`(SMono.empty)

  override def autoComplete(accountId: AccountId, part: String, limit: Int): Publisher[EmailAddressContact] = {
    val maybeDomain: Option[Domain] = Username.of(accountId.getIdentifier).getDomainPart.toScala
    val searchedPart: String = searchable(part)
    SFlux.concat(
        maybeDomain.map(domainContacts).getOrElse(SFlux.empty),
        userContacts(accountId))
      .filter(contact => searchable(contact.fields.address.asString()).contains(searchedPart)
        || searchable(contact.fields.firstname).contains(searchedPart)
        || searchable(contact.fields.surname).contains(searchedPart))
      .sort(Ordering.by[EmailAddressContact, String](contact => contact.fields.address.asString))
      .collectSeq()
      .flatMapIterable(contacts => AutoCompleteFold.fold(contacts, limit))
      .map(lowerCaseEmailAddress)
  }

  // Case and accent insensitive, as the OpenSearch implementation
  private def searchable(value: String): String =
    StringUtils.stripAccents(UnicodeNormalization.nfc(value).toLowerCase)

  private def lowerCaseContact(contact: EmailAddressContact): EmailAddressContact =
    EmailAddressContact(contact.id, ContactFields(address = new MailAddress(contact.fields.address.asString().toLowerCase),
      firstname = contact.fields.firstname.toLowerCase, surname = contact.fields.surname.toLowerCase))

  private def lowerCaseEmailAddress(contact: EmailAddressContact): EmailAddressContact =
    EmailAddressContact(contact.id, ContactFields(address = new MailAddress(contact.fields.address.asString().toLowerCase),
      firstname = contact.fields.firstname, surname = contact.fields.surname))

  override def list(accountId: AccountId): Publisher[EmailAddressContact] =
    userContacts(accountId)

  override def list(domain: Domain): Publisher[EmailAddressContact] =
    domainContacts(domain)

  override def listDomainsContacts(): Publisher[EmailAddressContact] =
    domainContacts()

  override def get(accountId: AccountId, mailAddress: MailAddress): Publisher[EmailAddressContact] =
    userContacts(accountId)
      .filter(lowerCaseContact(_).fields.address.equals(UnicodeNormalization.nfc(mailAddress)))
      .switchIfEmpty(SMono.error(ContactNotFoundException(mailAddress)))

  override def get(domain: Domain, mailAddress: MailAddress): Publisher[EmailAddressContact] =
    domainContacts(domain)
      .filter(lowerCaseContact(_).fields.address.equals(UnicodeNormalization.nfc(mailAddress)))
      .singleOrEmpty()
      .switchIfEmpty(SMono.error(ContactNotFoundException(mailAddress)))

  override def list(accountId: AccountId, addressBookId: String): Publisher[EmailAddressContact] =
    userContactEntries(accountId)
      .collect {
        case (key, contact) if key.getValue.contains(addressBookId) => contact
      }
}
