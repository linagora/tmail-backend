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

import java.util
import java.util.Optional

import org.apache.james.UserEntityValidator
import org.apache.james.UserEntityValidator.{EntityType, ValidationFailure}
import org.apache.james.core.Username

// MailboxPath.belongsTo compares the user only: a real account with this name would own every organisation folder of its domain
class OrganisationFoldersUserEntityValidator extends UserEntityValidator {
  override def canCreate(username: Username, ignoredTypes: util.Set[EntityType]): Optional[ValidationFailure] =
    if (OrganisationFolders.isOwner(username)) {
      Optional.of(new ValidationFailure(s"'${username.asString}' is reserved for the organisation folders"))
    } else {
      Optional.empty()
    }
}
