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

package com.linagora.tmail.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;

import jakarta.inject.Inject;

import org.apache.james.GuiceJamesServer;
import org.apache.james.backends.postgres.PostgresExtension;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.mailrepository.api.MailKey;
import org.apache.james.mailrepository.api.MailRepositoryUrl;
import org.apache.james.queue.api.MailQueueFactory;
import org.apache.james.queue.api.MailQueueName;
import org.apache.james.queue.api.ManageableMailQueue;
import org.apache.james.server.core.MailImpl;
import org.apache.james.server.core.configuration.Configuration;
import org.apache.james.utils.GuiceProbe;
import org.apache.james.utils.MailRepositoryProbeImpl;
import org.apache.mailet.Mail;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;

import com.google.inject.multibindings.Multibinder;
import com.linagora.tmail.migration.MigrationProxyServer.EventBusModuleChoice;

/**
 * Mails held by the migration proxy (mail queue, mail repositories) must survive a restart.
 */
class MigrationProxyPersistenceTest {
    static class MailQueueProbe implements GuiceProbe {
        private final MailQueueFactory<? extends ManageableMailQueue> mailQueueFactory;

        @Inject
        MailQueueProbe(MailQueueFactory<? extends ManageableMailQueue> mailQueueFactory) {
            this.mailQueueFactory = mailQueueFactory;
        }

        void enqueue(String queueName, Mail mail) throws Exception {
            mailQueueFactory.createQueue(MailQueueName.of(queueName)).enQueue(mail);
        }

        long size(String queueName) throws Exception {
            return mailQueueFactory.createQueue(MailQueueName.of(queueName)).getSize();
        }
    }

    private static final MailRepositoryUrl ERROR_REPOSITORY = MailRepositoryUrl.from("postgres://var/mail/error/");
    // No mail processor consumes this queue: its mails just wait there.
    private static final String UNCONSUMED_QUEUE = "migrationProxyPersistence";

    @RegisterExtension
    static PostgresExtension postgresExtension = PostgresExtension.empty();

    @TempDir
    File workingDirectory;

    private GuiceJamesServer proxy;

    @AfterEach
    void tearDown() {
        if (proxy != null) {
            proxy.stop();
        }
    }

    @Test
    void mailsShouldSurviveARestart() throws Exception {
        proxy = startProxy();
        MailKey storedKey = proxy.getProbe(MailRepositoryProbeImpl.class).getMailRepositoryStore()
            .select(ERROR_REPOSITORY)
            .store(mail("stored"));
        proxy.getProbe(MailQueueProbe.class).enqueue(UNCONSUMED_QUEUE, mail("queued"));
        proxy.stop();

        proxy = startProxy();

        Mail storedMail = proxy.getProbe(MailRepositoryProbeImpl.class).getMail(ERROR_REPOSITORY, storedKey);
        assertThat(storedMail.getMessage().getSubject()).isEqualTo("stored");
        assertThat(storedMail.getMessage().getContent()).isEqualTo("stored body");
        assertThat(proxy.getProbe(MailQueueProbe.class).size(UNCONSUMED_QUEUE)).isEqualTo(1);
    }

    private GuiceJamesServer startProxy() throws Exception {
        Configuration configuration = Configuration.builder()
            .workingDirectory(workingDirectory)
            .configurationFromClasspath()
            .build();

        GuiceJamesServer server = MigrationProxyServer.createServer(configuration, EventBusModuleChoice.IN_MEMORY)
            .overrideWith(postgresExtension.getModule())
            .overrideWith(MigrationProxyImapProbe.MODULE)
            .overrideWith(binder -> {
                Multibinder.newSetBinder(binder, GuiceProbe.class).addBinding().to(MailQueueProbe.class);
                Multibinder.newSetBinder(binder, GuiceProbe.class).addBinding().to(MailRepositoryProbeImpl.class);
            });
        server.start();
        return server;
    }

    private static Mail mail(String subject) throws Exception {
        return MailImpl.builder()
            .name(subject)
            .sender("sender@domain.tld")
            .addRecipient("recipient@domain.tld")
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject(subject)
                .setText(subject + " body"))
            .build();
    }
}
