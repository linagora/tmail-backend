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

package com.linagora.tmail.rag.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import reactor.core.publisher.Mono;

class PartitionTest {
    private static final String ADDRESS_PATTERN = "{localPart}.twake.{domainName}";
    private static final Partition.Factory FACTORY = Partition.Factory.fromPattern(ADDRESS_PATTERN);
    private static final Username ALICE = Username.of("jean-pierre.martin@example.com");
    private static final Username BOB = Username.of("bob@example.com");
    private static final WorkspaceResolver ALICE_ONLY_WORKSPACE = username -> Mono.justOrEmpty(
        Workspace.fromAttributeValue(username.equals(ALICE) ? "https://jeanpierremartin.workplace.example/" : null));

    @Test
    void forUsernameShouldSubstituteLocalPartAndDomain() {
        assertThat(FACTORY.forUsername(BOB).block())
            .isEqualTo(new Partition("bob.twake.example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bob.twake.example.com/file/x", "x?y", "x#y", "x%2Fy", "x\\y"})
    void forUsernameShouldRejectPathDelimitingCharacters(String localPart) {
        Username username = Username.fromLocalPartWithDomain(localPart, Domain.of("example.com"));

        assertThatThrownBy(() -> FACTORY.forUsername(username).block())
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constructorShouldRejectControlCharacters() {
        assertThatThrownBy(() -> new Partition("bob\n.twake.example.com"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fromPatternShouldRejectWorkspacePattern() {
        assertThatThrownBy(() -> Partition.Factory.fromPattern("{workspace}"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void forUsernameShouldUseTheWorkspaceWhenResolved() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN, ALICE_ONLY_WORKSPACE);

        assertThat(factory.forUsername(ALICE).block())
            .isEqualTo(new Partition("jeanpierremartin.workplace.example"));
    }

    @Test
    void forUsernameShouldFallBackToTheAddressPatternWhenNoWorkspace() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN, ALICE_ONLY_WORKSPACE);

        assertThat(factory.forUsername(BOB).block())
            .isEqualTo(new Partition("bob.twake.example.com"));
    }

    @Test
    void forUsernameShouldPropagateWorkspaceResolutionFailures() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN,
            username -> Mono.error(new RuntimeException("LDAP is down")));

        assertThatThrownBy(() -> factory.forUsername(BOB).block())
            .hasMessageContaining("LDAP is down");
    }

    @Test
    void fromWorkspacePatternShouldRejectFallbackWithoutAddressPlaceholders() {
        assertThatThrownBy(() -> Partition.Factory.fromWorkspacePattern("{workspace}", "{localPart}", ALICE_ONLY_WORKSPACE))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void forUsernameShouldNotExpandPlaceholdersInsertedFromTheUsername() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN, ALICE_ONLY_WORKSPACE);
        Username username = Username.fromLocalPartWithDomain("bob{workspace}{domainName}", Domain.of("example.com"));

        assertThat(factory.forUsername(username).block())
            .isEqualTo(new Partition("bob{workspace}{domainname}.twake.example.com"));
    }

    @Test
    void candidatesForUsernameShouldIncludeTheFallbackPartitionWhenWorkspaceResolved() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN, ALICE_ONLY_WORKSPACE);

        assertThat(factory.candidatesForUsername(ALICE).collectList().block())
            .containsExactly(new Partition("jeanpierremartin.workplace.example"),
                new Partition("jean-pierre.martin.twake.example.com"));
    }

    @Test
    void candidatesForUsernameShouldNotDuplicateTheFallbackPartition() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN, ALICE_ONLY_WORKSPACE);

        assertThat(factory.candidatesForUsername(BOB).collectList().block())
            .containsExactly(new Partition("bob.twake.example.com"));
    }

    @Test
    void candidatesForUsernameShouldOmitAFallbackTheUsernameCannotForm() {
        Partition.Factory factory = Partition.Factory.fromWorkspacePattern("{workspace}", ADDRESS_PATTERN,
            any -> Mono.justOrEmpty(Workspace.fromAttributeValue("https://workplace.example/")));
        Username username = Username.fromLocalPartWithDomain("bob%tag", Domain.of("example.com"));

        assertThat(factory.candidatesForUsername(username).collectList().block())
            .containsExactly(new Partition("workplace.example"));
    }
}
