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

import com.linagora.tmail.james.jmap.label.LabelLimit.MAX_LABELS_PER_USER
import com.linagora.tmail.james.jmap.model.{DisplayName, Label, LabelCreationRequest, TooManyLabelsException}
import org.assertj.core.api.Assertions.{assertThatCode, assertThatThrownBy}
import org.junit.jupiter.api.Test
import reactor.core.scala.publisher.SFlux

import scala.jdk.CollectionConverters._

class LabelLimitTest {
  private val present: Seq[Label] = labels(MAX_LABELS_PER_USER - 1)

  @Test
  def shouldAcceptReachingTheMaximum(): Unit =
    assertThatCode(() => assertCanAdd(present, labels(1))).doesNotThrowAnyException()

  @Test
  def shouldRejectABatchExceedingTheMaximum(): Unit =
    assertThatThrownBy(() => assertCanAdd(present, labels(2))).isInstanceOf(classOf[TooManyLabelsException])

  @Test
  def shouldAcceptOverwritingAPresentLabelAtTheMaximum(): Unit = {
    val full: Seq[Label] = present ++ labels(1)

    assertThatCode(() => assertCanAdd(full, Seq(full.head))).doesNotThrowAnyException()
  }

  private def assertCanAdd(present: Seq[Label], added: Seq[Label]): Unit =
    LabelLimit.assertCanAdd(SFlux.fromIterable(present), added.asJava).blockOption()

  private def labels(count: Int): Seq[Label] =
    (1 to count).map(_ => LabelCreationRequest(DisplayName("Label"), None, None).toLabel)
}
