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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.james.server.core.configuration.Configuration;

/**
 * A {@code conf} directory holding what a proxy that only routes mails needs, and nothing about IMAP: no
 * {@code imapserver.xml}, and {@code imap.enabled=false} as the only {@code imap.} key.
 */
class SmtpRelayOnlyConfiguration {
    private static final List<String> FILES = List.of("blob.properties", "dnsservice.xml", "domainlist.xml",
        "mailetcontainer.xml", "mailrepositorystore.xml", "postgres.properties", "recipientrewritetable.xml",
        "smtpserver.xml", "usersrepository.xml", "webadmin.properties");

    private final Path workingDirectory;
    private final Path conf;

    SmtpRelayOnlyConfiguration(File workingDirectory) throws IOException {
        this.workingDirectory = workingDirectory.toPath();
        this.conf = Files.createDirectories(this.workingDirectory.resolve("conf"));
        for (String file : FILES) {
            copy(file);
        }
        properties("imap.enabled=false");
    }

    SmtpRelayOnlyConfiguration copy(String file) throws IOException {
        try (InputStream content = ClassLoader.getSystemResourceAsStream(file)) {
            return write(file, new String(content.readAllBytes()));
        }
    }

    SmtpRelayOnlyConfiguration properties(String... lines) throws IOException {
        return write("migrationproxy.properties", String.join("\n", lines));
    }

    SmtpRelayOnlyConfiguration write(String file, String content) throws IOException {
        Files.writeString(conf.resolve(file), content);
        return this;
    }

    Configuration build() {
        return Configuration.builder()
            .workingDirectory(workingDirectory.toFile())
            .build();
    }
}
