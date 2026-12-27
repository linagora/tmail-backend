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

import java.io.FileNotFoundException
import java.util

import com.google.common.collect.{ImmutableList, ImmutableSet}
import com.google.inject.multibindings.Multibinder
import com.google.inject.name.Named
import com.google.inject.{AbstractModule, Provides, Scopes}
import com.linagora.tmail.james.jmap.model.{ColorUpdate, DescriptionUpdate, DisplayName, Label, LabelCreationRequest, LabelId, LabelNotFoundException}
import jakarta.inject.Inject
import org.apache.james.backends.cassandra.components.CassandraDataDefinition
import org.apache.james.core.Username
import org.apache.james.events.{Event, EventBus, RegistrationKey}
import org.apache.james.jmap.mail.Keyword
import org.apache.james.user.api.{DeleteUserDataTaskStep, UsernameChangeTaskStep}
import org.apache.james.utils.PropertiesProvider
import org.reactivestreams.Publisher
import reactor.core.scala.publisher.{SFlux, SMono}

import scala.jdk.CollectionConverters._

class CassandraLabelRepository @Inject()(dao: CassandraLabelDAO, @Named("TMAIL_EVENT_BUS") eventBus: EventBus) extends LabelRepository {
  private val NO_REGISTRATION_KEYS: util.Set[RegistrationKey] = ImmutableSet.of

  override def addLabel(username: Username, labelCreationRequest: LabelCreationRequest): Publisher[Label] =
    addLabels(username, ImmutableList.of(labelCreationRequest))

  override def addLabel(username: Username, label: Label): Publisher[Void] =
    LabelLimit.assertCanAdd(dao.selectAll(username), ImmutableList.of(label))
      .`then`(insert(username, label))
      .`then`(SMono.empty)

  override def addLabelIgnoringLimit(username: Username, label: Label): Publisher[Void] =
    insert(username, label)
      .`then`(SMono.empty)

  override def addLabels(username: Username, labelCreationRequests: java.util.Collection[LabelCreationRequest]): Publisher[Label] =
    SMono.fromCallable(() => labelCreationRequests.asScala.map(_.toLabel).toSeq)
      .flatMapMany(labels => LabelLimit.assertCanAdd(dao.selectAll(username), labels.asJava)
        .thenMany(SFlux.fromIterable(labels).concatMap(insert(username, _))))

  private def insert(username: Username, label: Label): SMono[Label] =
    dao.insert(username, label)
      .`then`(dispatch(LabelCreated(Event.EventId.random(), username, label)))
      .`then`(SMono.just(label))

  override def updateLabel(username: Username, labelId: LabelId, newDisplayName: Option[DisplayName], newColor: Option[ColorUpdate], newDescription: Option[DescriptionUpdate]): Publisher[Void] =
    dao.selectOne(username, labelId.toKeyword)
      .switchIfEmpty(SMono.error(LabelNotFoundException(labelId)))
      .flatMap(oldLabel => {
        val updatedLabel = oldLabel.copy(
          displayName = newDisplayName.getOrElse(oldLabel.displayName),
          color = newColor.map(_.value).getOrElse(oldLabel.color),
          description = newDescription match {
            case Some(DescriptionUpdate(Some(desc))) => Some(desc)
            case Some(DescriptionUpdate(None)) => None
            case None => oldLabel.description
          }
        )
        dao.updateLabel(username, labelId.toKeyword, newDisplayName, newColor, newDescription)
          .`then`(dispatch(LabelUpdated(Event.EventId.random(), username, updatedLabel)))
      })
      .`then`(SMono.empty)

  override def getLabels(username: Username, ids: java.util.Collection[LabelId]): Publisher[Label] =
    dao.selectSome(username = username,
      keywords = ids.stream()
        .map(_.toKeyword)
        .toList
        .asInstanceOf[java.util.Collection[Keyword]])

  override def listLabels(username: Username): Publisher[Label] =
    dao.selectAll(username)

  override def deleteLabel(username: Username, labelId: LabelId): Publisher[Void] =
    dao.deleteOne(username, labelId.toKeyword)
      .`then`(dispatch(LabelDestroyed(Event.EventId.random(), username, labelId)))
      .`then`(SMono.empty)

  override def deleteAllLabels(username: Username): Publisher[Void] =
    dao.selectAll(username)
      .map(label => LabelId.fromKeyword(label.keyword))
      .concatMap(labelId => deleteLabel(username, labelId))
      .thenMany(SMono.empty)

  override def setLabelReadOnly(username: Username, labelId: LabelId, readOnly: Boolean): Publisher[Void] =
    dao.selectOne(username, labelId.toKeyword)
      .switchIfEmpty(SMono.error(LabelNotFoundException(labelId)))
      .flatMap(label => {
        val updatedLabel = label.copy(readOnly = readOnly)
        dao.setReadOnly(username, labelId.toKeyword, readOnly)
          .`then`(dispatch(LabelUpdated(Event.EventId.random(), username, updatedLabel)))
      })

  private def dispatch(event: TmailLabelEvent): SMono[Void] =
    SMono.fromPublisher(eventBus.dispatch(event, NO_REGISTRATION_KEYS))
}

case class CassandraLabelRepositoryModule() extends AbstractModule {
  override def configure(): Unit = {
    Multibinder.newSetBinder(binder, classOf[CassandraDataDefinition])
      .addBinding().toInstance(CassandraLabelTable.MODULE)
    Multibinder.newSetBinder(binder, classOf[CassandraDataDefinition])
      .addBinding().toInstance(CassandraLabelChangeTable.MODULE)

    bind(classOf[CassandraLabelDAO]).in(Scopes.SINGLETON)

    bind(classOf[LabelRepository]).to(classOf[CassandraLabelRepository])
    bind(classOf[CassandraLabelRepository]).in(Scopes.SINGLETON)

    Multibinder.newSetBinder(binder(), classOf[UsernameChangeTaskStep])
      .addBinding()
      .to(classOf[LabelUsernameChangeTaskStep])

    Multibinder.newSetBinder(binder(), classOf[DeleteUserDataTaskStep])
      .addBinding()
      .to(classOf[LabelUserDeletionTaskStep])

    bind(classOf[LabelChangeRepository]).to(classOf[CassandraLabelChangeRepository])
    bind(classOf[CassandraLabelChangeRepository]).in(Scopes.SINGLETON)
  }

  @Provides
  def provideCassandraLabelChangesConfiguration(propertiesProvider: PropertiesProvider): CassandraLabelChangesConfiguration = {
    try {
      CassandraLabelChangesConfiguration.from(propertiesProvider.getConfiguration("cassandra"))
    } catch {
      case _: FileNotFoundException => CassandraLabelChangesConfiguration.DEFAULT
    }
  }
}
