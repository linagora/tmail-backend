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

import com.linagora.tmail.james.jmap.label.LabelRepositoryContract.{ALICE, BOB, RED}
import com.linagora.tmail.james.jmap.label.LabelUsernameChangeTaskStepTest.{LABEL_1, LABEL_2}
import com.linagora.tmail.james.jmap.model.{DisplayName, Label, LabelCreationRequest}
import org.apache.james.events.delivery.InVmEventDelivery
import org.apache.james.events.{InVMEventBus, MemoryEventDeadLetters, RetryBackoffConfiguration}
import org.apache.james.metrics.tests.RecordingMetricFactory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.{BeforeEach, Test}
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

object LabelUsernameChangeTaskStepTest {
  val LABEL_1: Label = LabelCreationRequest(DisplayName("Label 1"), Some(RED), None).toLabel
  val LABEL_2: Label = LabelCreationRequest(DisplayName("Label 2"), Some(RED), None).toLabel
}

class LabelUsernameChangeTaskStepTest {
  var labelRepository: LabelRepository = _
  var testee: LabelUsernameChangeTaskStep = _

  @BeforeEach
  def beforeEach(): Unit = {
    labelRepository = new MemoryLabelRepository(new InVMEventBus(new InVmEventDelivery(new RecordingMetricFactory()), RetryBackoffConfiguration.FAST, new MemoryEventDeadLetters()))
    testee = new LabelUsernameChangeTaskStep(labelRepository)
  }

  @Test
  def shouldMigrateLabels(): Unit = {
    SMono(labelRepository.addLabel(ALICE, LABEL_1)).block()
    SMono(labelRepository.addLabel(ALICE, LABEL_2)).block()

    SMono(testee.changeUsername(oldUsername = ALICE, newUsername = BOB)).block()

    assertThat(SFlux(labelRepository.listLabels(BOB)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(LABEL_1, LABEL_2)
  }

  @Test
  def shouldMigrateLabelsAboveTheLimit(): Unit = {
    val request: LabelCreationRequest = LabelCreationRequest(DisplayName("Label"), None, None)
    SFlux(labelRepository.addLabels(BOB, java.util.Collections.nCopies(LabelLimit.MAX_LABELS_PER_USER, request))).collectSeq().block()
    SMono(labelRepository.addLabel(ALICE, LABEL_1)).block()

    SMono(testee.changeUsername(oldUsername = ALICE, newUsername = BOB)).block()

    assertThat(SFlux(labelRepository.listLabels(BOB)).collectSeq().block().asJava).contains(LABEL_1)
    assertThat(SFlux(labelRepository.listLabels(ALICE)).collectSeq().block().asJava).isEmpty()
  }

  @Test
  def shouldRemoveLabelsFromOldAccount(): Unit = {
    SMono(labelRepository.addLabel(ALICE, LABEL_1)).block()
    SMono(labelRepository.addLabel(ALICE, LABEL_2)).block()

    SMono(testee.changeUsername(oldUsername = ALICE, newUsername = BOB)).block()

    assertThat(SFlux(labelRepository.listLabels(ALICE)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def shouldNotOverrideExistingLabelsOfNewAccount(): Unit = {
    SMono(labelRepository.addLabel(ALICE, LABEL_1)).block()
    SMono(labelRepository.addLabel(BOB, LABEL_2)).block()

    SMono(testee.changeUsername(oldUsername = ALICE, newUsername = BOB)).block()

    assertThat(SFlux(labelRepository.listLabels(BOB)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(LABEL_1, LABEL_2)
  }

  @Test
  def shouldKeepTheLabelOfNewAccountOnKeywordCollision(): Unit = {
    val oldUserLabel: Label = LABEL_1.copy(displayName = DisplayName("From old"))
    val newUserLabel: Label = LABEL_1.copy(displayName = DisplayName("From new"), description = Some("new user's own"))
    SMono(labelRepository.addLabel(ALICE, oldUserLabel)).block()
    SMono(labelRepository.addLabel(ALICE, LABEL_2)).block()
    SMono(labelRepository.addLabel(BOB, newUserLabel)).block()

    SMono(testee.changeUsername(oldUsername = ALICE, newUsername = BOB)).block()

    assertThat(SFlux(labelRepository.listLabels(BOB)).collectSeq().block().asJava)
      .containsExactlyInAnyOrder(newUserLabel, LABEL_2)
    assertThat(SFlux(labelRepository.listLabels(ALICE)).collectSeq().block().asJava)
      .isEmpty()
  }
}
