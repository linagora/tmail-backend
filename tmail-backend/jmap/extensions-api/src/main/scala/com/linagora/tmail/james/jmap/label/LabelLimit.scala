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

package com.linagora.tmail.james.jmap.label

import java.util

import com.linagora.tmail.james.jmap.model.{Label, TooManyLabelsException}
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

object LabelLimit {
  val MAX_LABELS_PER_USER: Int = Integer.getInteger("tmail.jmap.max.labels", 1000)

  /**
   * Fails when adding the given labels brings the user above the limit. Overwriting present labels is always possible.
   *
   * Best effort: labels added concurrently may slightly exceed the limit.
   */
  def assertCanAdd(presentLabels: Publisher[Label], addedLabels: util.Collection[Label]): SMono[Void] =
    SFlux(presentLabels)
      .map(_.keyword)
      .collectSeq()
      .flatMap(presentKeywords => {
        val newKeywords = addedLabels.asScala.map(_.keyword).toSet -- presentKeywords
        if (newKeywords.nonEmpty && presentKeywords.size + newKeywords.size > MAX_LABELS_PER_USER) {
          SMono.error(TooManyLabelsException(MAX_LABELS_PER_USER))
        } else {
          SMono.empty
        }
      })
}
