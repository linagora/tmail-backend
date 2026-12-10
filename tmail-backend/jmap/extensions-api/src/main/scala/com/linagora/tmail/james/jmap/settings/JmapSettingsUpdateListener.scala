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

package com.linagora.tmail.james.jmap.settings

import org.apache.james.core.Username
import org.reactivestreams.Publisher

object JmapSettingsUpdateListener {
  val NO_SETTINGS: JmapSettings = JmapSettings(Map(), JmapSettingsStateFactory.INITIAL)
}

/**
 * Reacts to a user changing their settings, given the settings before and after the change.
 *
 * A user without settings is represented by [[JmapSettingsUpdateListener.NO_SETTINGS]].
 */
trait JmapSettingsUpdateListener {
  def onUpdate(username: Username, before: JmapSettings, after: JmapSettings): Publisher[Void]
}
