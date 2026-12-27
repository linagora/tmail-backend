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

import java.util.concurrent.CopyOnWriteArrayList

import com.linagora.tmail.james.jmap.label.LabelLimit.MAX_LABELS_PER_USER
import com.linagora.tmail.james.jmap.label.LabelRepositoryContract.{ALICE, BLUE, BOB, RED}
import com.linagora.tmail.james.jmap.model.{Color, ColorUpdate, DescriptionUpdate, DisplayName, Label, LabelCreationRequest, LabelId, LabelNotFoundException, LabelReadOnlyException, TooManyLabelsException}
import org.apache.james.core.Username
import org.apache.james.events.EventListener.ExecutionMode
import org.apache.james.events.{Event, EventBus, EventListener, Group}
import org.assertj.core.api.Assertions.{assertThat, assertThatCode, assertThatThrownBy}
import org.junit.jupiter.api.{BeforeEach, Test}
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

object LabelRepositoryContract {
  val ALICE: Username = Username.of("alice@domain.com")
  val BOB: Username = Username.of("bob@domain.com")
  val RED: Color = Color("#FF0000")
  val BLUE: Color = Color("#0000FF")

  class LabelEventCollectorGroup extends Group {}

  class LabelEventCollector extends EventListener.ReactiveGroupEventListener {
    val events: CopyOnWriteArrayList[TmailLabelEvent] = new CopyOnWriteArrayList[TmailLabelEvent]()

    override def getDefaultGroup: Group = new LabelEventCollectorGroup()

    override def isHandling(event: Event): Boolean = event.isInstanceOf[TmailLabelEvent]

    override def getExecutionMode(): ExecutionMode = ExecutionMode.SYNCHRONOUS
    override def reactiveEvent(event: Event): Publisher[Void] = {
      events.add(event.asInstanceOf[TmailLabelEvent])
      SMono.empty[Void]
    }
  }
}

trait LabelRepositoryContract {
  def testee: LabelRepository
  def eventBus: EventBus

  @Test
  def addLabelFromCreationRequestShouldSucceed(): Unit = {
    val creationRequest: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))
    val createdLabel: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block()

    assertThat(createdLabel.displayName).isEqualTo(DisplayName("Important"))
    assertThat(createdLabel.color).isEqualTo(Some(RED))
    assertThat(createdLabel.description).isEqualTo(Some("This is an important label it should be dealt with quickly"))
  }

  @Test
  def addLabelShouldSucceed(): Unit = {
    val label: Label = LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")).toLabel
    SMono.fromPublisher(testee.addLabel(ALICE, label)).block()

    assertThat(SMono.fromPublisher(testee.listLabels(ALICE)).block())
      .isEqualTo(label)
  }

  @Test
  def addLabelFromCreationRequestShouldGenerateRandomValuesForLabelIdAndKeyword(): Unit = {
    val creationRequest1: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))
    val creationRequest2: LabelCreationRequest = LabelCreationRequest(DisplayName("Later"), Some(RED), Some("This is a label for things to do later"))

    val createdLabel1: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest1)).block()
    val createdLabel2: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest2)).block()

    assertThat(createdLabel1.id).isNotEqualTo(createdLabel2.id)
    assertThat(createdLabel1.keyword).isNotEqualTo(createdLabel2.keyword)
  }

  @Test
  def addLabelFromCreationRequestShouldSupportCreatingSameLabelDisplayNameForDifferentUsers(): Unit = {
    val creationRequest: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))
    val aliceCreatedLabel: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block()
    val bobCreatedLabel: Label = SMono.fromPublisher(testee.addLabel(BOB, creationRequest)).block()

    assertThat(aliceCreatedLabel.displayName).isEqualTo(DisplayName("Important"))
    assertThat(bobCreatedLabel.displayName).isEqualTo(DisplayName("Important"))
  }

  @Test
  def addLabelFromCreationRequestShouldSupportCreatingSameLabelDisplayNameForAUser(): Unit = {
    val creationRequest: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), Some(RED), None)
    val existingLabel: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block()
    val newLabel: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).containsExactlyInAnyOrder(existingLabel, newLabel)
    assertThat(existingLabel.keyword).isNotEqualTo(newLabel.keyword)
  }

  @Test
  def addLabelsFromCreationRequestShouldSucceed(): Unit = {
    val creationRequest1: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))
    val creationRequest2: LabelCreationRequest = LabelCreationRequest(DisplayName("Later"), Some(RED), Some("This is a label for things to do later"))
    SFlux.fromPublisher(testee.addLabels(ALICE, java.util.List.of(creationRequest1, creationRequest2))).collectSeq().block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).hasSize(2)
  }

  @Test
  def addLabelShouldRejectMoreLabelsThanTheMaximum(): Unit = {
    val creationRequest: LabelCreationRequest = LabelCreationRequest(DisplayName("Important"), None, None)
    fillLabels(ALICE)

    assertThatThrownBy(() => SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block())
      .isInstanceOf(classOf[TooManyLabelsException])
    assertThatThrownBy(() => SMono.fromPublisher(testee.addLabel(ALICE, creationRequest.toLabel)).block())
      .isInstanceOf(classOf[TooManyLabelsException])
    assertThatCode(() => SMono.fromPublisher(testee.addLabel(BOB, creationRequest)).block())
      .doesNotThrowAnyException()
    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).count().block()).isEqualTo(MAX_LABELS_PER_USER)
  }

  @Test
  def addLabelIgnoringLimitShouldExceedTheMaximum(): Unit = {
    fillLabels(ALICE)

    SMono.fromPublisher(testee.addLabelIgnoringLimit(ALICE, LabelCreationRequest(DisplayName("Important"), None, None).toLabel)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).count().block()).isEqualTo(MAX_LABELS_PER_USER + 1)
  }

  private def fillLabels(username: Username): Seq[Label] =
    SFlux.fromPublisher(testee.addLabels(username, java.util.Collections.nCopies(MAX_LABELS_PER_USER, LabelCreationRequest(DisplayName("Label"), None, None))))
      .collectSeq()
      .block()

  @Test
  def updateNonExistingLabelShouldThrowException(): Unit = {
    val randomLabelId = LabelId.generate()

    assertThatThrownBy(() => SMono.fromPublisher(testee.updateLabel(ALICE, randomLabelId, Some(DisplayName("New display name")))).block())
      .isInstanceOf(classOf[LabelNotFoundException])
  }

  @Test
  def updateOnlyDisplayNameShouldSucceed(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), None)))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId, Some(DisplayName("New display name")))).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.displayName)
      .isEqualTo(DisplayName("New display name"))
  }

  @Test
  def updateOnlyDisplayNameShouldNotOverrideColor(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId, Some(DisplayName("New display name")))).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.color)
      .isEqualTo(Some(RED))
  }

  @Test
  def updateOnlyColorShouldSucceed(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId, newColor = Some(ColorUpdate(Some(BLUE))))).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.color)
      .isEqualTo(Some(BLUE))
  }

  @Test
  def updateOnlyColorShouldNotOverrideDisplayName(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId, newColor = Some(ColorUpdate(Some(BLUE))))).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.displayName)
      .isEqualTo(DisplayName("Important"))
  }

  @Test
  def updateBothDisplayNameAndColorShouldSucceed(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newDisplayName = Some(DisplayName("New Display Name")),
      newColor = Some(ColorUpdate(Some(BLUE))),
      newDescription = Some(DescriptionUpdate(Some("Trying new documentation"))))).block()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head

    assertThat(updatedLabel.displayName).isEqualTo(DisplayName("New Display Name"))
    assertThat(updatedLabel.color).isEqualTo(Some(BLUE))
    assertThat(updatedLabel.description).isEqualTo(Some("Trying new documentation"))
  }

  @Test
  def updateBothEmptyDisplayNameAndColorShouldNotOverrideAnything(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId, newDisplayName = None, newColor = None)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.displayName)
      .isEqualTo(DisplayName("Important"))
    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.color)
      .isEqualTo(Some(RED))
  }

  @Test
  def updateShouldBeIdempotent(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newDisplayName = Some(DisplayName("New Display Name")))).block()

    assertThatCode(() => SMono.fromPublisher(testee.updateLabel(
      ALICE, labelId, newDisplayName = Some(DisplayName("New Display Name"))))
      .block())
      .doesNotThrowAnyException()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head
    assertThat(updatedLabel.displayName).isEqualTo(DisplayName("New Display Name"))
  }

  @Test
  def getNonExistingLabelsShouldReturnEmpty(): Unit = {
    val randomLabelId = LabelId.generate()

    val labels = SFlux.fromPublisher(testee.getLabels(ALICE, java.util.List.of(randomLabelId)))
      .collectSeq().block()

    assertThat(labels.asJava).isEmpty()
  }

  @Test
  def getShouldReturnRequestedLabels(): Unit = {
    val label1 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()
    val label2 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()
    val label3 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()

    val labels = SFlux.fromPublisher(testee.getLabels(ALICE, java.util.List.of(label1.id, label2.id)))
      .collectSeq().block()

    assertThat(labels.asJava).containsExactlyInAnyOrder(label1, label2)
  }

  @Test
  def getShouldNotReturnOtherUsersLabels(): Unit = {
    val aliceLabel = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()
    val bobLabel = SMono.fromPublisher(testee.addLabel(BOB, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()

    val labels = SFlux.fromPublisher(testee.getLabels(ALICE, java.util.List.of(aliceLabel.id)))
      .collectSeq().block()

    assertThat(labels.asJava).containsOnly(aliceLabel)
  }

  @Test
  def listShouldReturnEmptyByDefault(): Unit = {
    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).isEmpty()
  }

  @Test
  def listShouldReturnAllLabelsOfTheUser(): Unit = {
    val label1 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()
    val label2 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).containsExactlyInAnyOrder(label1, label2)
  }

  @Test
  def listShouldNotReturnOtherUsersLabels(): Unit = {
    val aliceLabel = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()
    val bobLabel = SMono.fromPublisher(testee.addLabel(BOB, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly")))).block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).containsOnly(aliceLabel)
  }

  @Test
  def deleteShouldSucceed(): Unit = {
    val label1 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()
    val label2 = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()

    SMono.fromPublisher(testee.deleteLabel(ALICE, label1.id)).block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()
    assertThat(labels.asJava).containsOnly(label2)
  }

  @Test
  def deleteShouldNotRemoveOtherUsersLabels(): Unit = {
    val aliceLabel = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()
    val bobLabel = SMono.fromPublisher(testee.addLabel(BOB, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()

    SMono.fromPublisher(testee.deleteLabel(ALICE, aliceLabel.id)).block()

    val labels = SFlux.fromPublisher(testee.listLabels(BOB)).collectSeq().block()
    assertThat(labels.asJava).containsOnly(bobLabel)
  }

  @Test
  def deleteShouldBeIdempotent(): Unit = {
    val randomLabelId = LabelId.generate()

    assertThatCode(() => SMono.fromPublisher(testee.deleteLabel(ALICE, randomLabelId)).block())
      .doesNotThrowAnyException()
  }

  @Test
  def deleteAllShouldSucceed(): Unit = {
    SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()
    SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()

    SMono.fromPublisher(testee.deleteAllLabels(ALICE)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().asJava)
      .isEmpty()
  }

  @Test
  def deleteAllShouldNotDeleteLabelsOfOtherUsers(): Unit = {
    SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()
    val bobLabel = SMono.fromPublisher(testee.addLabel(BOB, LabelCreationRequest(DisplayName("Important"), Some(RED), Some("This is an important label it should be dealt with quickly"))))
      .block()

    SMono.fromPublisher(testee.deleteAllLabels(ALICE)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(BOB)).collectSeq().block().asJava)
      .containsOnly(bobLabel)
  }

  @Test
  def addLabelWithoutDescriptionShouldSucceed(): Unit = {
    val creationRequest: LabelCreationRequest = LabelCreationRequest(DisplayName("Simple"), Some(RED), None)
    val createdLabel: Label = SMono.fromPublisher(testee.addLabel(ALICE, creationRequest)).block()

    assertThat(createdLabel.displayName).isEqualTo(DisplayName("Simple"))
    assertThat(createdLabel.color).isEqualTo(Some(RED))
    assertThat(createdLabel.description).isEqualTo(None)
  }

  @Test
  def updateOnlyDescriptionShouldSucceed(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Important"), Some(RED), None)))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newDescription = Some(DescriptionUpdate(Some("New description"))))).block()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head
    assertThat(updatedLabel.description).isEqualTo(Some("New description"))
    assertThat(updatedLabel.displayName).isEqualTo(DisplayName("Important"))
    assertThat(updatedLabel.color).isEqualTo(Some(RED))

  }

  @Test
  def updateExistingDescriptionShouldSucceed(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Important"), Some(RED), Some("Old description"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newDescription = Some(DescriptionUpdate(Some("New description"))))).block()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head
    assertThat(updatedLabel.description).isEqualTo(Some("New description"))
    assertThat(updatedLabel.displayName).isEqualTo(DisplayName("Important"))
    assertThat(updatedLabel.color).isEqualTo(Some(RED))
  }

  @Test
  def updateDescriptionToNullShouldRemoveIt(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Important"), Some(RED), Some("Initial description"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newDescription = Some(DescriptionUpdate(None)))).block()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head
    assertThat(updatedLabel.description).isEqualTo(None)
  }

  @Test
  def updateColorToNullShouldRemoveIt(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Important"), Some(RED), Some("Initial description"))))
      .block().id

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newColor = Some(ColorUpdate(None)))).block()

    val updatedLabel = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head
    assertThat(updatedLabel.color).isEqualTo(None)
    assertThat(updatedLabel.displayName).isEqualTo(DisplayName("Important"))
    assertThat(updatedLabel.description).isEqualTo(Some("Initial description"))
  }

  @Test
  def updateColorToNullShouldNotAffectOtherLabels(): Unit = {
    val labelId = SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Important"), Some(RED), None)))
      .block().id
    SMono.fromPublisher(testee.addLabel(ALICE,
        LabelCreationRequest(DisplayName("Other"), Some(BLUE), None)))
      .block()

    SMono.fromPublisher(testee.updateLabel(ALICE, labelId,
      newColor = Some(ColorUpdate(None)))).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()
      .filter(_.displayName == DisplayName("Other")).head.color)
      .isEqualTo(Some(BLUE))
  }

  @Test
  def getLabelsShouldReturnDescription(): Unit = {
    val label1 = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("With Desc"), Some(RED), Some("First description")))).block()
    val label2 = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Without Desc"), Some(BLUE), None))).block()

    val labels = SFlux.fromPublisher(testee.getLabels(ALICE, java.util.List.of(label1.id, label2.id)))
      .collectSeq().block()

    val labelWithDesc = labels.find(_.id == label1.id).get
    val labelWithoutDesc = labels.find(_.id == label2.id).get

    assertThat(labelWithDesc.description).isEqualTo(Some("First description"))
    assertThat(labelWithoutDesc.description).isEqualTo(None)
  }

  @Test
  def listLabelsShouldReturnDescription(): Unit = {
    SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Described"), Some(RED), Some("This label has description")))).block()
    SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Not Described"), Some(BLUE), None))).block()

    val labels = SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block()

    assertThat(labels.asJava).hasSize(2)
    val describedLabel = labels.find(_.displayName == DisplayName("Described")).get
    val notDescribedLabel = labels.find(_.displayName == DisplayName("Not Described")).get

    assertThat(describedLabel.description).isEqualTo(Some("This label has description"))
    assertThat(notDescribedLabel.description).isEqualTo(None)
  }

  @Test
  def addLabelShouldDefaultReadOnlyToFalse(): Unit = {
    val label = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Important"), Some(RED), None))).block()

    assertThat(label.readOnly).isFalse
  }

  @Test
  def addLabelShouldSupportReadOnly(): Unit = {
    val label = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Important"), Some(RED), None, true))).block()

    assertThat(label.readOnly).isTrue
  }

  @Test
  def setLabelReadOnlyShouldSucceed(): Unit = {
    val label = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Important"), Some(RED), None))).block()

    SMono.fromPublisher(testee.setLabelReadOnly(ALICE, label.id, readOnly = true)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.readOnly).isTrue
  }

  @Test
  def setLabelReadOnlyShouldAllowTogglingBackToFalse(): Unit = {
    val label = SMono.fromPublisher(testee.addLabel(ALICE,
      LabelCreationRequest(DisplayName("Important"), Some(RED), None))).block()

    SMono.fromPublisher(testee.setLabelReadOnly(ALICE, label.id, readOnly = true)).block()
    SMono.fromPublisher(testee.setLabelReadOnly(ALICE, label.id, readOnly = false)).block()

    assertThat(SFlux.fromPublisher(testee.listLabels(ALICE)).collectSeq().block().head.readOnly).isFalse
  }

  @Test
  def setLabelReadOnlyShouldThrowWhenLabelDoesNotExist(): Unit = {
    val randomLabelId = LabelId.generate()

    assertThatThrownBy(() => SMono.fromPublisher(testee.setLabelReadOnly(ALICE, randomLabelId, readOnly = true)).block())
      .isInstanceOf(classOf[LabelNotFoundException])
  }

  @Test
  def addLabelFromCreationRequestShouldDispatchLabelCreatedEvent(): Unit = {
    val eventCollector = new LabelRepositoryContract.LabelEventCollector()
    eventBus.register(eventCollector, eventCollector.getDefaultGroup)

    val createdLabel = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Work"), Some(RED), None))).block()

    assertThat(eventCollector.events.asScala.map(_.getClass).asJava)
      .containsOnly(classOf[LabelCreated])
    assertThat(eventCollector.events.asScala.map(_.asInstanceOf[LabelCreated].label).asJava)
      .containsOnly(createdLabel)
    assertThat(eventCollector.events.asScala.map(_.getUsername).asJava)
      .containsOnly(ALICE)
  }

  @Test
  def addLabelShouldDispatchLabelCreatedEvent(): Unit = {
    val eventCollector = new LabelRepositoryContract.LabelEventCollector()
    eventBus.register(eventCollector, eventCollector.getDefaultGroup)

    val label = LabelCreationRequest(DisplayName("Work"), Some(RED), None).toLabel
    SMono.fromPublisher(testee.addLabel(ALICE, label)).block()

    assertThat(eventCollector.events.asScala.map(_.getClass).asJava)
      .containsOnly(classOf[LabelCreated])
    assertThat(eventCollector.events.asScala.map(_.asInstanceOf[LabelCreated].label).asJava)
      .containsOnly(label)
  }

  @Test
  def addLabelsShouldDispatchOneLabelCreatedEventPerLabel(): Unit = {
    val eventCollector = new LabelRepositoryContract.LabelEventCollector()
    eventBus.register(eventCollector, eventCollector.getDefaultGroup)

    SFlux.fromPublisher(testee.addLabels(ALICE, java.util.List.of(
      LabelCreationRequest(DisplayName("Work"), Some(RED), None),
      LabelCreationRequest(DisplayName("Personal"), Some(BLUE), None)
    ))).collectSeq().block()

    assertThat(eventCollector.events.asScala.filter(_.isInstanceOf[LabelCreated]).asJava)
      .hasSize(2)
  }

  @Test
  def updateLabelShouldDispatchLabelUpdatedEvent(): Unit = {
    val eventCollector = new LabelRepositoryContract.LabelEventCollector()
    eventBus.register(eventCollector, eventCollector.getDefaultGroup)

    val label = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Work"), Some(RED), None))).block()
    eventCollector.events.clear()

    SMono.fromPublisher(testee.updateLabel(ALICE, label.id, newDisplayName = Some(DisplayName("Work updated")))).block()

    assertThat(eventCollector.events.asScala.map(_.getClass).asJava)
      .containsOnly(classOf[LabelUpdated])
    val updatedEvent = eventCollector.events.get(0).asInstanceOf[LabelUpdated]
    assertThat(updatedEvent.getUsername).isEqualTo(ALICE)
    assertThat(updatedEvent.updatedLabel.displayName).isEqualTo(DisplayName("Work updated"))
    assertThat(updatedEvent.updatedLabel.id).isEqualTo(label.id)
  }

  @Test
  def deleteLabelShouldDispatchLabelDestroyedEvent(): Unit = {
    val eventCollector = new LabelRepositoryContract.LabelEventCollector()
    eventBus.register(eventCollector, eventCollector.getDefaultGroup)

    val label = SMono.fromPublisher(testee.addLabel(ALICE, LabelCreationRequest(DisplayName("Work"), Some(RED), None))).block()
    eventCollector.events.clear()

    SMono.fromPublisher(testee.deleteLabel(ALICE, label.id)).block()

    assertThat(eventCollector.events.asScala.map(_.getClass).asJava)
      .containsOnly(classOf[LabelDestroyed])
    val destroyedEvent = eventCollector.events.get(0).asInstanceOf[LabelDestroyed]
    assertThat(destroyedEvent.getUsername).isEqualTo(ALICE)
    assertThat(destroyedEvent.labelId).isEqualTo(label.id)
  }
}
