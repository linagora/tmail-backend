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

package com.linagora.tmail.james.jmap.projections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MessageManager;
import org.apache.james.mailbox.acl.MailboxACLResolver;
import org.apache.james.mailbox.acl.UnionMailboxACLResolver;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxACL.EntryKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.Iterables;

class MailboxReadRightsResolverTest {
    private static final Username OWNER = Username.of("owner@domain.tld");
    private static final Username OUTSIDER = Username.of("outsider@domain.tld");

    @Test
    void shouldResolveOwnerWhenAclIsEmpty() {
        MailboxReadRightsResolver testee = new MailboxReadRightsResolver(new UnionMailboxACLResolver());

        // assume acl is disabled and we have MailboxACL.EMPTY returned
        List<Username> usersHavingReadRight = testee.usersHavingReadRight(OWNER, MailboxACL.EMPTY)
            .collectList()
            .block();

        assertThat(usersHavingReadRight).containsExactly(OWNER);
    }

    @Test
    void shouldResolveOwnerFromMailboxResolvedAclWhenAclIsEmpty() throws Exception {
        MailboxReadRightsResolver testee = new MailboxReadRightsResolver(new UnionMailboxACLResolver());
        MessageManager mailbox = mock(MessageManager.class);
        MailboxSession ownerSession = mock(MailboxSession.class);

        // assume acl is disabled and we have MailboxACL.EMPTY returned
        when(mailbox.getResolvedAcl(ownerSession)).thenReturn(MailboxACL.EMPTY);

        List<Username> usersHavingReadRight = testee.usersHavingReadRight(OWNER, mailbox, ownerSession)
            .collectList()
            .block();

        assertThat(usersHavingReadRight).containsExactly(OWNER);
    }

    @Test
    void shouldResolveOwnerReadRightWhenAclIsEmpty() {
        MailboxReadRightsResolver testee = new MailboxReadRightsResolver(new UnionMailboxACLResolver());

        // assume acl is disabled and we have MailboxACL.EMPTY returned
        Boolean ownerHasReadRight = testee.hasReadRight(OWNER, MailboxACL.EMPTY, OWNER)
            .block();
        Boolean outsiderHasReadRight = testee.hasReadRight(OWNER, MailboxACL.EMPTY, OUTSIDER)
            .block();

        assertThat(ownerHasReadRight).isTrue();
        assertThat(outsiderHasReadRight).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "alice@domain.tld=r&bob@domain.tld=lr&carol@domain.tld=l",
        "alice@domain.tld=r&-alice@domain.tld=r&bob@domain.tld=r",
        "alice@domain.tld=l&bob@domain.tld=l&anyone=r",
        "alice@domain.tld=r&bob@domain.tld=l&-anyone=r",
        "alice@domain.tld=l&-bob@domain.tld=r&authenticated=r",
        "alice@domain.tld=r&-authenticated=r&owner=r",
        "alice@domain.tld=r&-owner=r&-owner@domain.tld=r",
        "owner@domain.tld=r&alice@domain.tld=r",
        "$team=r&-$team=r&alice@domain.tld=l&bob@domain.tld=r",
        "$anyone=r&alice@domain.tld=l",
        "-$anyone=r&alice@domain.tld=r",
        "ALICE@domain.tld=r&bob@domain.tld=r",
        "Alice@domain.tld=r&alice@domain.tld=l"
    })
    void shouldReturnTheUsersWhoseRightsOnTheWholeAclHoldRead(String serializedAcl) throws Exception {
        MailboxACL acl = aclOf(serializedAcl);
        UnionMailboxACLResolver aclResolver = new UnionMailboxACLResolver();
        Set<Username> expected = new LinkedHashSet<>();
        for (Username username : Iterables.concat(List.of(OWNER), usersOf(acl))) {
            if (aclResolver.resolveRights(username, acl, OWNER).contains(MailboxACL.Right.Read)) {
                expected.add(username);
            }
        }

        assertThat(new MailboxReadRightsResolver(aclResolver).usersHavingReadRight(OWNER, acl).collectList().block())
            .containsExactlyElementsOf(expected);
    }

    @Test
    void shouldNotResolveTheRightsOfAUserFromTheEntriesOfTheOthers() throws Exception {
        MailboxACL acl = new MailboxACL(IntStream.range(0, 100)
            .boxed()
            .flatMap(i -> Stream.of(EntryKey.createUserEntryKey("user" + i + "@domain.tld"), EntryKey.createGroupEntryKey("group" + i)))
            .collect(ImmutableMap.toImmutableMap(key -> key, key -> new MailboxACL.Rfc4314Rights(MailboxACL.Right.Read))));
        MailboxACLResolver aclResolver = spy(new UnionMailboxACLResolver());

        assertThat(new MailboxReadRightsResolver(aclResolver).usersHavingReadRight(OWNER, acl).collectList().block())
            .hasSize(101);

        verify(aclResolver, times(101)).resolveRights(any(), argThat(resolvedAcl -> resolvedAcl.getEntries().size() <= 1), eq(OWNER));
    }

    private static MailboxACL aclOf(String serializedAcl) throws Exception {
        ImmutableMap.Builder<EntryKey, MailboxACL.Rfc4314Rights> entries = ImmutableMap.builder();
        for (String entry : Splitter.on('&').split(serializedAcl)) {
            List<String> parts = Splitter.on('=').splitToList(entry);
            entries.put(EntryKey.deserialize(parts.get(0)), MailboxACL.Rfc4314Rights.fromSerializedRfc4314Rights(parts.get(1)));
        }
        return new MailboxACL(entries.build());
    }

    private static List<Username> usersOf(MailboxACL acl) {
        return acl.getEntries().keySet()
            .stream()
            .filter(entryKey -> MailboxACL.NameType.user.equals(entryKey.getNameType()))
            .map(entryKey -> Username.of(entryKey.getName()))
            .toList();
    }
}
