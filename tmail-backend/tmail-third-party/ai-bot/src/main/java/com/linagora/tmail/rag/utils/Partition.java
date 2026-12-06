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

import java.util.Optional;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;

import com.google.common.base.CharMatcher;
import com.google.common.base.Preconditions;

import reactor.core.publisher.Mono;

public record Partition(String partitionName) {
    public static final String LOCAL_PART_PLACEHOLDER = "{localPart}";
    public static final String DOMAIN_NAME_PLACEHOLDER = "{domainName}";
    public static final String WORKSPACE_PLACEHOLDER = "{workspace}";

    private static final CharMatcher FORBIDDEN_CHARACTERS = CharMatcher.anyOf("/\\?#%")
        .or(CharMatcher.javaIsoControl());

    public Partition {
        Preconditions.checkArgument(FORBIDDEN_CHARACTERS.matchesNoneOf(partitionName),
            "RAG partition name must not contain '/', '\\', '?', '#', '%' nor control characters: %s", partitionName);
    }

    public static boolean isAddressPattern(String pattern) {
        return pattern.contains(LOCAL_PART_PLACEHOLDER) && pattern.contains(DOMAIN_NAME_PLACEHOLDER);
    }

    public static boolean isWorkspacePattern(String pattern) {
        return pattern.contains(WORKSPACE_PLACEHOLDER);
    }

    /**
     * Builds the partition from {@code pattern} when the user has a workspace, from {@code fallbackPattern} otherwise.
     */
    public static class Factory {
        private final String pattern;
        private final String fallbackPattern;
        private final WorkspaceResolver workspaceResolver;

        private Factory(String pattern, String fallbackPattern, WorkspaceResolver workspaceResolver) {
            this.pattern = pattern;
            this.fallbackPattern = fallbackPattern;
            this.workspaceResolver = workspaceResolver;
        }

        public static Factory fromPattern(String addressPattern) {
            checkAddressPattern(addressPattern);
            return new Factory(addressPattern, addressPattern, WorkspaceResolver.NONE);
        }

        public static Factory fromWorkspacePattern(String workspacePattern, String fallbackAddressPattern, WorkspaceResolver workspaceResolver) {
            Preconditions.checkArgument(isWorkspacePattern(workspacePattern), "Pattern must contain %s", WORKSPACE_PLACEHOLDER);
            checkAddressPattern(fallbackAddressPattern);
            return new Factory(workspacePattern, fallbackAddressPattern, workspaceResolver);
        }

        private static void checkAddressPattern(String addressPattern) {
            Preconditions.checkArgument(isAddressPattern(addressPattern) && !isWorkspacePattern(addressPattern),
                "Address pattern must contain %s and %s but not %s: %s",
                LOCAL_PART_PLACEHOLDER, DOMAIN_NAME_PLACEHOLDER, WORKSPACE_PLACEHOLDER, addressPattern);
        }

        public Mono<Partition> forUsername(Username username) {
            return workspaceResolver.resolve(username)
                .map(workspace -> interpolate(pattern, username, Optional.of(workspace)))
                .switchIfEmpty(Mono.fromCallable(() -> interpolate(fallbackPattern, username, Optional.empty())));
        }

        private static Partition interpolate(String pattern, Username username, Optional<Workspace> workspace) {
            String partitionName = pattern
                .replace(LOCAL_PART_PLACEHOLDER, username.getLocalPart())
                .replace(DOMAIN_NAME_PLACEHOLDER, domainName(pattern, username))
                .replace(WORKSPACE_PLACEHOLDER, workspace.map(Workspace::host).orElse(""));
            return new Partition(partitionName);
        }

        private static String domainName(String pattern, Username username) {
            Preconditions.checkArgument(!pattern.contains(DOMAIN_NAME_PLACEHOLDER) || username.hasDomainPart(),
                "Username must have a domain part for RAG partitioning");
            return username.getDomainPart()
                .map(Domain::asString)
                .orElse("");
        }
    }
}
