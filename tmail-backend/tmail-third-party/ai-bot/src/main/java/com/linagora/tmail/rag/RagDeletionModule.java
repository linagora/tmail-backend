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

package com.linagora.tmail.rag;

import static com.linagora.tmail.rag.listener.RagDeletionListener.RAG_DELETION_LISTENER_GROUP;
import static org.apache.james.events.EventDeadLettersHealthCheck.DEAD_LETTERS_IGNORED_GROUPS;

import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.server.task.json.dto.AdditionalInformationDTO;
import org.apache.james.server.task.json.dto.AdditionalInformationDTOModule;
import org.apache.james.server.task.json.dto.TaskDTO;
import org.apache.james.server.task.json.dto.TaskDTOModule;
import org.apache.james.task.Task;
import org.apache.james.task.TaskExecutionDetails;
import org.apache.james.user.api.DeleteUserDataTaskStep;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.dto.DTOModuleInjections;

import com.google.inject.AbstractModule;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;
import com.google.inject.name.Named;
import com.google.inject.name.Names;
import com.linagora.tmail.james.jmap.settings.JmapSettingsUpdateListener;
import com.linagora.tmail.rag.deletion.RagOptOutListener;
import com.linagora.tmail.rag.deletion.RagPurgeRoutes;
import com.linagora.tmail.rag.deletion.RagPurgeTaskAdditionalInformationDTO;
import com.linagora.tmail.rag.deletion.RagPurgeTaskDTO;
import com.linagora.tmail.rag.deletion.RagUserDataPurger;
import com.linagora.tmail.rag.deletion.RagUserDeletionTaskStep;
import com.linagora.tmail.rag.listener.RagDeletionListener;

public class RagDeletionModule extends AbstractModule {
    private static final String CONTENT_DELETION = "contentDeletion";

    @Override
    protected void configure() {
        Multibinder.newSetBinder(binder(), EventListener.ReactiveGroupEventListener.class, Names.named(CONTENT_DELETION))
            .addBinding()
            .to(RagDeletionListener.class);

        Multibinder<Group> deadLetterIgnoredGroups = Multibinder.newSetBinder(binder(), Group.class, Names.named(DEAD_LETTERS_IGNORED_GROUPS));
        deadLetterIgnoredGroups.addBinding().toInstance(RAG_DELETION_LISTENER_GROUP);
        // Backward-compatible old group name (see deprecated wrapper in com.linagora.tmail.mailet.rag)
        deadLetterIgnoredGroups.addBinding().toInstance(new Group() {
            @Override
            public String asString() {
                return "com.linagora.tmail.mailet.rag.RagDeletionListener$RagDeletionListenerGroup";
            }
        });

        Multibinder.newSetBinder(binder(), DeleteUserDataTaskStep.class)
            .addBinding()
            .to(RagUserDeletionTaskStep.class);
        Multibinder.newSetBinder(binder(), JmapSettingsUpdateListener.class)
            .addBinding()
            .to(RagOptOutListener.class);
        Multibinder.newSetBinder(binder(), Routes.class)
            .addBinding()
            .to(RagPurgeRoutes.class);
    }

    @ProvidesIntoSet
    public TaskDTOModule<? extends Task, ? extends TaskDTO> ragPurgeTaskDTO(RagUserDataPurger purger) {
        return RagPurgeTaskDTO.module(purger);
    }

    @ProvidesIntoSet
    public AdditionalInformationDTOModule<? extends TaskExecutionDetails.AdditionalInformation, ? extends AdditionalInformationDTO> ragPurgeAdditionalInformation() {
        return RagPurgeTaskAdditionalInformationDTO.module();
    }

    @Named(DTOModuleInjections.WEBADMIN_DTO)
    @ProvidesIntoSet
    public AdditionalInformationDTOModule<? extends TaskExecutionDetails.AdditionalInformation, ? extends AdditionalInformationDTO> webAdminRagPurgeAdditionalInformation() {
        return RagPurgeTaskAdditionalInformationDTO.module();
    }
}
