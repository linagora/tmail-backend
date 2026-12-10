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

package com.linagora.tmail.rag.deletion;

import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.json.DTOModule;
import org.apache.james.server.task.json.dto.TaskDTO;
import org.apache.james.server.task.json.dto.TaskDTOModule;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RagPurgeTaskDTO(@JsonProperty("type") String type,
                              @JsonProperty("username") Optional<String> username) implements TaskDTO {

    public static TaskDTOModule<RagPurgeTask, RagPurgeTaskDTO> module(RagUserDataPurger purger) {
        return DTOModule.forDomainObject(RagPurgeTask.class)
            .convertToDTO(RagPurgeTaskDTO.class)
            .toDomainObjectConverter(dto -> new RagPurgeTask(purger, dto.username().map(Username::of)))
            .toDTOConverter((task, type) -> new RagPurgeTaskDTO(type, task.getUsername().map(Username::asString)))
            .typeName(RagPurgeTask.TASK_TYPE.asString())
            .withFactory(TaskDTOModule::new);
    }

    @Override
    public String getType() {
        return type;
    }
}
