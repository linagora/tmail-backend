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

package com.linagora.tmail.quota;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.james.json.DTOModule;
import org.apache.james.server.task.json.dto.AdditionalInformationDTO;
import org.apache.james.server.task.json.dto.AdditionalInformationDTOModule;
import org.apache.james.server.task.json.dto.TaskDTO;
import org.apache.james.server.task.json.dto.TaskDTOModule;
import org.apache.james.task.Task;
import org.apache.james.task.TaskExecutionDetails;
import org.apache.james.task.TaskType;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Reports the size usage of every user and team mailbox, for a cron job and to load the existing mailboxes. */
public class MailUsageReportTask implements Task {
    static final TaskType TASK_TYPE = TaskType.of("mail-usage-report");

    public record Details(Instant timestamp, long reportedMailboxes, long failedMailboxes) implements TaskExecutionDetails.AdditionalInformation {
    }

    public record MailUsageReportTaskDTO(@JsonProperty("type") String type) implements TaskDTO {
        public static TaskDTOModule<MailUsageReportTask, MailUsageReportTaskDTO> module(MailUsageScan scan) {
            return DTOModule.forDomainObject(MailUsageReportTask.class)
                .convertToDTO(MailUsageReportTaskDTO.class)
                .toDomainObjectConverter(dto -> new MailUsageReportTask(scan))
                .toDTOConverter((task, typeName) -> new MailUsageReportTaskDTO(typeName))
                .typeName(TASK_TYPE.asString())
                .withFactory(TaskDTOModule::new);
        }

        @Override
        public String getType() {
            return type;
        }
    }

    public record DetailsDTO(@JsonProperty("type") String type,
                             @JsonProperty("timestamp") Instant timestamp,
                             @JsonProperty("reportedMailboxes") long reportedMailboxes,
                             @JsonProperty("failedMailboxes") long failedMailboxes) implements AdditionalInformationDTO {
        public static final AdditionalInformationDTOModule<Details, DetailsDTO> SERIALIZATION_MODULE =
            DTOModule.forDomainObject(Details.class)
                .convertToDTO(DetailsDTO.class)
                .toDomainObjectConverter(dto -> new Details(dto.timestamp(), dto.reportedMailboxes(), dto.failedMailboxes()))
                .toDTOConverter((details, typeName) -> new DetailsDTO(typeName, details.timestamp(), details.reportedMailboxes(), details.failedMailboxes()))
                .typeName(TASK_TYPE.asString())
                .withFactory(AdditionalInformationDTOModule::new);

        @Override
        public String getType() {
            return type;
        }

        @Override
        public Instant getTimestamp() {
            return timestamp;
        }
    }

    private final MailUsageScan scan;
    private final AtomicLong reportedMailboxes = new AtomicLong();
    private final AtomicLong failedMailboxes = new AtomicLong();

    public MailUsageReportTask(MailUsageScan scan) {
        this.scan = scan;
    }

    @Override
    public Result run() {
        scan.reportAll()
            .doOnNext(reported -> (reported ? reportedMailboxes : failedMailboxes).incrementAndGet())
            .then()
            .block();
        return failedMailboxes.get() == 0 ? Result.COMPLETED : Result.PARTIAL;
    }

    @Override
    public TaskType type() {
        return TASK_TYPE;
    }

    @Override
    public Optional<TaskExecutionDetails.AdditionalInformation> details() {
        return Optional.of(new Details(Clock.systemUTC().instant(), reportedMailboxes.get(), failedMailboxes.get()));
    }
}
