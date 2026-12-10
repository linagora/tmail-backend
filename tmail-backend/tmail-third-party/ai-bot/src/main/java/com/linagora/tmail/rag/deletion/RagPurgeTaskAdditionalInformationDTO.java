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

import java.time.Instant;
import java.util.Optional;

import org.apache.james.json.DTOModule;
import org.apache.james.server.task.json.dto.AdditionalInformationDTO;
import org.apache.james.server.task.json.dto.AdditionalInformationDTOModule;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RagPurgeTaskAdditionalInformationDTO(@JsonProperty("type") String type,
                                                   @JsonProperty("timestamp") Instant timestamp,
                                                   @JsonProperty("username") Optional<String> username,
                                                   @JsonProperty("purgedUserCount") long purgedUserCount,
                                                   @JsonProperty("purgedMessageCount") long purgedMessageCount,
                                                   @JsonProperty("failedMessageCount") long failedMessageCount) implements AdditionalInformationDTO {

    public static AdditionalInformationDTOModule<RagPurgeTask.AdditionalInformation, RagPurgeTaskAdditionalInformationDTO> module() {
        return DTOModule.forDomainObject(RagPurgeTask.AdditionalInformation.class)
            .convertToDTO(RagPurgeTaskAdditionalInformationDTO.class)
            .toDomainObjectConverter(RagPurgeTaskAdditionalInformationDTO::toDomainObject)
            .toDTOConverter(RagPurgeTaskAdditionalInformationDTO::fromDomainObject)
            .typeName(RagPurgeTask.TASK_TYPE.asString())
            .withFactory(AdditionalInformationDTOModule::new);
    }

    private static RagPurgeTaskAdditionalInformationDTO fromDomainObject(RagPurgeTask.AdditionalInformation details, String type) {
        return new RagPurgeTaskAdditionalInformationDTO(type,
            details.timestamp(),
            details.username(),
            details.purgedUserCount(),
            details.purgedMessageCount(),
            details.failedMessageCount());
    }

    private RagPurgeTask.AdditionalInformation toDomainObject() {
        return new RagPurgeTask.AdditionalInformation(timestamp, username, purgedUserCount, purgedMessageCount, failedMessageCount);
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public Instant getTimestamp() {
        return timestamp;
    }
}
