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

package com.linagora.tmail.team

import org.reactivestreams.Publisher
import reactor.core.scala.publisher.SMono

trait TeamMailboxCallback {
  def teamMailboxAdded(teamMailbox: TeamMailbox): Publisher[Void]

  def teamMailboxRemoved(teamMailbox: TeamMailbox): Publisher[Void]

  def teamMailboxRenamed(from: TeamMailbox, to: TeamMailbox): Publisher[Void] =
    SMono(teamMailboxRemoved(from))
      .`then`(SMono(teamMailboxAdded(to)))
}
