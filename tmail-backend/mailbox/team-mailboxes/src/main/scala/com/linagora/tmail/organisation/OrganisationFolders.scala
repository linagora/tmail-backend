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

package com.linagora.tmail.organisation

import org.apache.james.core.{Domain, Username}
import org.apache.james.mailbox.model.MailboxACL.{Rfc4314Rights, Right}
import org.apache.james.mailbox.model.MailboxConstants.NAMESPACE_PREFIX_CHAR
import org.apache.james.mailbox.model.MailboxPath
import org.apache.james.mailbox.store.{DomainImplicitRightsProvider, ImplicitRightsProvider}

/**
 * The organisation folders of a domain are mailboxes of a reserved system user, `organisation-folders@<domain>`, in their
 * own namespace. Every user of the domain reads them without any ACL entry: see [[RIGHTS_PROVIDER]].
 */
object OrganisationFolders {
  val NAMESPACE: String = s"${NAMESPACE_PREFIX_CHAR}OrganisationFolders"
  val OWNER_LOCAL_PART: String = "organisation-folders"
  val TEMPLATES: String = "Templates"
  // Read-only: \Seen is one flag shared by every reader, that readers can not change
  val READER_RIGHTS: Rfc4314Rights = new Rfc4314Rights(Right.Lookup, Right.Read)
  // Lists the folders and subscribes the users to them too: nothing per user is stored
  val RIGHTS_PROVIDER: ImplicitRightsProvider = new DomainImplicitRightsProvider(NAMESPACE, OWNER_LOCAL_PART, READER_RIGHTS)

  def owner(domain: Domain): Username = Username.fromLocalPartWithDomain(OWNER_LOCAL_PART, domain)

  def templates(domain: Domain): MailboxPath = new MailboxPath(NAMESPACE, owner(domain), TEMPLATES)

  def isOrganisationFolder(path: MailboxPath): Boolean = NAMESPACE.equalsIgnoreCase(path.getNamespace)

  def isOwner(username: Username): Boolean = OWNER_LOCAL_PART.equalsIgnoreCase(username.getLocalPart)
}
