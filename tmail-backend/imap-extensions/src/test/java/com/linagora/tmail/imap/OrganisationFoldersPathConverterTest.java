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

package com.linagora.tmail.imap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.imap.encode.FakeImapSession;
import org.apache.james.imap.main.DeniedAccessOnSharedMailboxException;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MailboxSessionUtil;
import org.apache.james.mailbox.model.MailboxPath;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.linagora.tmail.organisation.OrganisationFolders;

class OrganisationFoldersPathConverterTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final Domain OTHER_DOMAIN = Domain.of("other.tld");
    private static final MailboxSession SESSION = MailboxSessionUtil.create(Username.fromLocalPartWithDomain("bob", DOMAIN));
    private static final MailboxPath TEMPLATES = OrganisationFolders.templates(DOMAIN);
    private static final MailboxPath TEMPLATES_SALES = new MailboxPath(OrganisationFolders.NAMESPACE(), OrganisationFolders.owner(DOMAIN), "Templates.Sales");
    private static final MailboxPath OTHER_DOMAIN_TEMPLATES = OrganisationFolders.templates(OTHER_DOMAIN);

    @Nested
    class Normal {
        private final TMailPathConverter testee = new TMailPathConverterFactory().normalPathConverterForSession(SESSION);

        @Test
        void buildFullPathShouldMapToTheOrganisationFoldersOfTheSessionDomain() {
            assertThat(testee.buildFullPath("#OrganisationFolders.Templates")).isEqualTo(TEMPLATES);
        }

        @Test
        void buildFullPathShouldMapSubFolders() {
            assertThat(testee.buildFullPath("#OrganisationFolders.Templates.Sales")).isEqualTo(TEMPLATES_SALES);
        }

        @Test
        void buildFullPathShouldMapADomainQualifiedName() {
            assertThat(testee.buildFullPath("#OrganisationFolders.Templates@other__tld")).isEqualTo(OTHER_DOMAIN_TEMPLATES);
        }

        @Test
        void buildFullPathShouldNotMapANameOnlyStartingLikeTheNamespace() {
            // Not in the namespace: James's default converter takes it, and refuses the namespaces it does not know
            assertThatThrownBy(() -> testee.buildFullPath("#OrganisationFoldersArchive"))
                .isInstanceOf(DeniedAccessOnSharedMailboxException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {"R&D", "Où & quand", "A&-B", "été"})
        void mailboxQueryShouldNotDecodeThePatternAgain(String folder) {
            FakeImapSession imapSession = new FakeImapSession();
            imapSession.setMailboxSession(SESSION);

            assertThat(testee.mailboxQuery("", "#OrganisationFolders.Templates." + folder, imapSession)
                .isPathMatch(new MailboxPath(OrganisationFolders.NAMESPACE(), OrganisationFolders.owner(DOMAIN), "Templates." + folder)))
                .isTrue();
        }

        @Test
        void mailboxNameShouldBeShortInTheSessionDomain() {
            assertThat(testee.mailboxName(false, TEMPLATES_SALES, SESSION)).contains("#OrganisationFolders.Templates.Sales");
        }

        @Test
        void mailboxNameShouldBeQualifiedInAnotherDomain() {
            assertThat(testee.mailboxName(false, OTHER_DOMAIN_TEMPLATES, SESSION)).contains("#OrganisationFolders.Templates@other__tld");
        }
    }

    @Nested
    class FullDomain {
        private final TMailFullDomainPathConverter testee = new TMailPathConverterFactory().fullDomainPathConverterForSession(SESSION);

        @Test
        void buildFullPathShouldMapADomainQualifiedName() {
            assertThat(testee.buildFullPath("#OrganisationFolders.Templates@domain__tld.Sales")).isEqualTo(TEMPLATES_SALES);
        }

        @Test
        void buildFullPathShouldRefuseANameWithoutDomain() {
            assertThatThrownBy(() -> testee.buildFullPath("#OrganisationFolders.Templates"))
                .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void mailboxNameShouldAlwaysBeQualified() {
            assertThat(testee.mailboxName(false, TEMPLATES, SESSION)).contains("#OrganisationFolders.Templates@domain__tld");
        }
    }
}
