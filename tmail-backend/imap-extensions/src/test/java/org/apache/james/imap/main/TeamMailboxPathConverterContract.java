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

package org.apache.james.imap.main;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.encode.FakeImapSession;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MailboxSessionUtil;
import org.apache.james.mailbox.model.MailboxFolderDelimiterAwareTest;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.search.MailboxQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

public abstract class TeamMailboxPathConverterContract extends MailboxFolderDelimiterAwareTest {
    public static final boolean RELATIVE = true;

    public final MailboxSession mailboxSession = MailboxSessionUtil.create(Username.of("username"), folderDelimiter());

    abstract PathConverter teamMailboxPathConverter();

    abstract Username teamMailboxUsername();


    @Test
    public void buildFullPathShouldAcceptTeamMailboxName() {
        assertThat(teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#TeamMailbox.sale")))
            .isEqualTo(new MailboxPath("#TeamMailbox", teamMailboxUsername(), "sale"));
    }

    @Test
    public void buildFullPathShouldShouldReturnFullTeamMailboxName() {
        assertThat(teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#TeamMailbox.sale.INBOX")))
            .isEqualTo(new MailboxPath("#TeamMailbox", teamMailboxUsername(),  adjustToActiveFolderDelimiter("sale.INBOX")));
    }

    @Test
    public void buildFullPathWithTeamMailboxNamespaceShouldIgnoreCase() {
        assertThat(teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#teammailbox.sale")))
            .isEqualTo(new MailboxPath("#TeamMailbox", teamMailboxUsername(), "sale"));
    }

    @Test
    public void mailboxNameShouldReturnNamespaceAndNameWhenRelative() {
        assertThat(teamMailboxPathConverter().mailboxName(RELATIVE, new MailboxPath("#TeamMailbox", teamMailboxUsername(), "sale"), mailboxSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sale"));
    }

    @Test
    public void mailboxNameShouldReturnNamespaceAndNameWhenNotRelative() {
        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, new MailboxPath("#TeamMailbox", teamMailboxUsername(), "sale"), mailboxSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sale"));
    }

    @Test
    public void mailboxNameShouldRenderTeamMailboxOfTheSessionDomain() {
        MailboxSession domainSession = MailboxSessionUtil.create(Username.of("user@domain.tld"), folderDelimiter());
        MailboxPath sameDomainTeam = new MailboxPath("#TeamMailbox", Username.of("team-mailbox@domain.tld"), "sales");

        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, sameDomainTeam, domainSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sales"));
    }

    @Test
    public void mailboxNameOfATeamMailboxOfAnotherDomainShouldBeQualifiedWithItsDomain() {
        MailboxSession domainSession = MailboxSessionUtil.create(Username.of("user@domain.tld"), folderDelimiter());
        MailboxPath otherDomainTeam = new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other.tld"), "sales");

        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, otherDomainTeam, domainSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sales@") + escapedOtherDomain());
    }

    @Test
    public void mailboxNameOfAFolderOfATeamMailboxOfAnotherDomainShouldBeQualifiedWithItsDomain() {
        MailboxSession domainSession = MailboxSessionUtil.create(Username.of("user@domain.tld"), folderDelimiter());
        MailboxPath otherDomainTeam = new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other.tld"), adjustToActiveFolderDelimiter("sales.INBOX"));

        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, otherDomainTeam, domainSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sales@") + escapedOtherDomain() + adjustToActiveFolderDelimiter(".INBOX"));
    }

    @Test
    public void mailboxNameOfATeamMailboxWithADomainShouldBeQualifiedForASessionWithoutDomain() {
        MailboxPath otherDomainTeam = new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other.tld"), "sales");

        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, otherDomainTeam, mailboxSession))
            .contains(adjustToActiveFolderDelimiter("#TeamMailbox.sales@") + escapedOtherDomain());
    }

    @Test
    public void buildFullPathShouldResolveADomainQualifiedTeamMailboxName() {
        assertThat(teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#TeamMailbox.sales@") + escapedOtherDomain()))
            .isEqualTo(new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other.tld"), "sales"));
    }

    @Test
    public void buildFullPathShouldResolveAFolderOfADomainQualifiedTeamMailboxName() {
        assertThat(teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#TeamMailbox.sales@") + escapedOtherDomain() + adjustToActiveFolderDelimiter(".INBOX")))
            .isEqualTo(new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other.tld"), adjustToActiveFolderDelimiter("sales.INBOX")));
    }

    // Such names go to James' default converter, which denies any '#' namespace but #private and #user.
    @Test
    public void buildFullPathShouldNotMapANameThatOnlyStartsLikeTheTeamNamespace() {
        assertThatThrownBy(() -> teamMailboxPathConverter().buildFullPath("#TeamMailboxes"))
            .isInstanceOf(DeniedAccessOnSharedMailboxException.class);
    }

    @Test
    public void buildFullPathShouldNotMapAFolderWhoseFirstSegmentOnlyStartsLikeTheTeamNamespace() {
        assertThatThrownBy(() -> teamMailboxPathConverter().buildFullPath(adjustToActiveFolderDelimiter("#TeamMailboxX.sales")))
            .isInstanceOf(DeniedAccessOnSharedMailboxException.class);
    }

    @Test
    public void buildFullPathShouldMapTheBareTeamNamespace() {
        assertThat(teamMailboxPathConverter().buildFullPath("#TeamMailbox").getNamespace())
            .isEqualTo("#TeamMailbox");
    }

    @Test
    public void mailboxQueryShouldNotMapAReferenceThatOnlyStartsLikeTheTeamNamespace() {
        ImapSession imapSession = new FakeImapSession();
        imapSession.setMailboxSession(mailboxSession);

        assertThatThrownBy(() -> teamMailboxPathConverter().mailboxQuery("#teammailbox\u000b", "*", imapSession))
            .isInstanceOf(DeniedAccessOnSharedMailboxException.class);
    }

    @Test
    public void mailboxQueryShouldNotDecodeTheReferenceNameTheParserDecoded() {
        ImapSession imapSession = new FakeImapSession();
        imapSession.setMailboxSession(mailboxSession);

        MailboxQuery query = teamMailboxPathConverter().mailboxQuery(adjustToActiveFolderDelimiter("#TeamMailbox.sale.R&D été"), "*", imapSession);

        assertThat(query.isPathMatch(new MailboxPath("#TeamMailbox", teamMailboxUsername(), adjustToActiveFolderDelimiter("sale.R&D été.2026"))))
            .isTrue();
    }

    @Test
    public void mailboxQueryShouldNotMapAPatternThatOnlyStartsLikeTheTeamNamespace() {
        ImapSession imapSession = new FakeImapSession();
        imapSession.setMailboxSession(mailboxSession);

        assertThat(teamMailboxPathConverter().mailboxQuery("", "#TeamMailboxes", imapSession).getNamespace())
            .isNotEqualTo(Optional.of("#TeamMailbox"));
    }

    // The LIST parser hands over a decoded pattern: decoding it again fails on 'R&D', and turns 'A&-B' into 'A&B'
    @ParameterizedTest
    @ValueSource(strings = {"R&D", "Où & quand", "A&-B", "été"})
    public void mailboxQueryShouldNotDecodeThePatternOfAPersonalMailboxAgain(String folder) {
        ImapSession imapSession = new FakeImapSession();
        imapSession.setMailboxSession(mailboxSession);

        assertThat(teamMailboxPathConverter().mailboxQuery("", folder, imapSession)
                .isPathMatch(MailboxPath.forUser(mailboxSession.getUser(), folder)))
            .isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"R&D", "Où & quand", "A&-B", "été"})
    public void mailboxQueryShouldNotDecodeThePatternOfATeamMailboxAgain(String folder) {
        ImapSession imapSession = new FakeImapSession();
        imapSession.setMailboxSession(mailboxSession);
        MailboxPath teamFolder = new MailboxPath("#TeamMailbox", teamMailboxUsername(), adjustToActiveFolderDelimiter("sale.") + folder);

        assertThat(teamMailboxPathConverter().mailboxQuery("", adjustToActiveFolderDelimiter("#TeamMailbox.sale.") + folder, imapSession)
                .isPathMatch(teamFolder))
            .isTrue();
        assertThat(teamMailboxPathConverter().mailboxQuery(adjustToActiveFolderDelimiter("#TeamMailbox.sale."), folder, imapSession)
                .isPathMatch(teamFolder))
            .isTrue();
    }

    @Test
    public void teamMailboxOfAnotherDomainShouldRoundTrip() {
        MailboxSession domainSession = MailboxSessionUtil.create(Username.of("user@domain.tld"), folderDelimiter());
        MailboxPath otherDomainTeam = new MailboxPath("#TeamMailbox", Username.of("team-mailbox@other_domain.tld"), adjustToActiveFolderDelimiter("sales.INBOX"));

        assertThat(teamMailboxPathConverter().mailboxName(!RELATIVE, otherDomainTeam, domainSession)
                .map(teamMailboxPathConverter()::buildFullPath))
            .contains(otherDomainTeam);
    }

    private String escapedOtherDomain() {
        return "other.tld".replace(String.valueOf(folderDelimiter()), "__");
    }
}
