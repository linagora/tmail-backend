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

import java.io.FileNotFoundException;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.events.EventListener;
import org.apache.james.server.task.json.dto.AdditionalInformationDTO;
import org.apache.james.server.task.json.dto.AdditionalInformationDTOModule;
import org.apache.james.server.task.json.dto.TaskDTO;
import org.apache.james.server.task.json.dto.TaskDTOModule;
import org.apache.james.task.Task;
import org.apache.james.task.TaskExecutionDetails;
import org.apache.james.utils.PropertiesProvider;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.dto.DTOModuleInjections;

import com.google.inject.AbstractModule;
import com.google.inject.Provides;
import com.google.inject.Scopes;
import com.google.inject.multibindings.Multibinder;
import com.google.inject.multibindings.ProvidesIntoSet;

/**
 * Reports the size usage of the user and team mailboxes to Twake Quota. Declared in {@code extensions.properties}:
 *
 * <pre>{@code
 * guice.extension.module=com.linagora.tmail.quota.MailUsageModule
 * }</pre>
 *
 * It needs TMail to run with RabbitMQ, and reads the optional {@code mail-usage.properties}.
 */
public class MailUsageModule extends AbstractModule {
    @Override
    protected void configure() {
        bind(MailUsageReporter.class).in(Scopes.SINGLETON);
        bind(MailUsageListener.class).in(Scopes.SINGLETON);
        bind(MailUsageScan.class).in(Scopes.SINGLETON);

        Multibinder.newSetBinder(binder(), EventListener.ReactiveGroupEventListener.class)
            .addBinding()
            .to(MailUsageListener.class);

        Multibinder.newSetBinder(binder(), Routes.class)
            .addBinding()
            .to(MailUsageRoutes.class);
    }

    @Provides
    @Singleton
    MailUsageConfiguration provideConfiguration(PropertiesProvider propertiesProvider) throws ConfigurationException {
        try {
            return MailUsageConfiguration.from(propertiesProvider.getConfiguration("mail-usage"));
        } catch (FileNotFoundException e) {
            return MailUsageConfiguration.DEFAULT;
        }
    }

    @ProvidesIntoSet
    TaskDTOModule<? extends Task, ? extends TaskDTO> reportTask(MailUsageScan scan) {
        return MailUsageReportTask.MailUsageReportTaskDTO.module(scan);
    }

    @ProvidesIntoSet
    AdditionalInformationDTOModule<? extends TaskExecutionDetails.AdditionalInformation, ? extends AdditionalInformationDTO> reportDetails() {
        return MailUsageReportTask.DetailsDTO.SERIALIZATION_MODULE;
    }

    @Named(DTOModuleInjections.WEBADMIN_DTO)
    @ProvidesIntoSet
    AdditionalInformationDTOModule<? extends TaskExecutionDetails.AdditionalInformation, ? extends AdditionalInformationDTO> webAdminReportDetails() {
        return MailUsageReportTask.DetailsDTO.SERIALIZATION_MODULE;
    }
}
