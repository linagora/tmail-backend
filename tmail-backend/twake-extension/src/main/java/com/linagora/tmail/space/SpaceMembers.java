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

package com.linagora.tmail.space;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import jakarta.inject.Inject;

import org.apache.james.core.Username;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.ImmutableMap;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxMember;
import com.linagora.tmail.team.TeamMailboxRepository;
import com.linagora.tmail.team.TeamMemberRole;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * The members of a space's team mailbox. Admins become managers, editors members and viewers readers. Members are
 * matched by email, case insensitive.
 *
 * <p>The system accounts of a team mailbox (its owner, its admin and its own address) are never space members: their
 * rights stay as the team mailbox creation set them.</p>
 */
public class SpaceMembers {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpaceMembers.class);
    private static final TeamMemberRole MANAGER = TeamMemberRole.apply(TeamMemberRole.ManagerRole());
    private static final TeamMemberRole MEMBER = TeamMemberRole.apply(TeamMemberRole.MemberRole());
    private static final TeamMemberRole READER = TeamMemberRole.apply(TeamMemberRole.ReaderRole());
    private static final List<TeamMemberRole> WEAKEST_FIRST = List.of(READER, MEMBER, MANAGER);

    private final TeamMailboxRepository teamMailboxRepository;

    @Inject
    public SpaceMembers(TeamMailboxRepository teamMailboxRepository) {
        this.teamMailboxRepository = teamMailboxRepository;
    }

    /**
     * Makes the members of the team mailbox those of the space, removing anyone else: the users holding rights on the
     * team mailbox without being listed as members, such as a manager deprived of the Lookup right, included. The extra
     * senders keep their Post right.
     */
    public Mono<Void> set(TeamMailbox teamMailbox, Collection<SpaceSnapshot.Member> members) {
        Map<Username, TeamMemberRole> wanted = wanted(teamMailbox, members);
        Mono<Map<Username, TeamMailboxMember>> currentMembers = Flux.from(teamMailboxRepository.listMembers(teamMailbox))
            .filter(member -> !isSystemAccount(teamMailbox, member.username()))
            .collectMap(member -> normalize(member.username()));
        return Mono.zip(currentMembers, usersWithRights(teamMailbox))
            .flatMap(current -> Flux.concat(
                    Flux.fromIterable(current.getT2())
                        .filter(username -> !wanted.containsKey(normalize(username)))
                        .concatMap(username -> remove(teamMailbox, username)),
                    Flux.fromIterable(wanted.entrySet())
                        .filter(entry -> !hasRole(current.getT1().get(entry.getKey()), entry.getValue()))
                        .concatMap(entry -> add(teamMailbox, entry.getKey(), entry.getValue())))
                .then());
    }

    /** Adds the named members, or changes their role. */
    public Mono<Void> change(TeamMailbox teamMailbox, Collection<SpaceSnapshot.Member> members) {
        return Flux.fromIterable(members)
            .filter(member -> isMember(teamMailbox, member))
            .concatMap(member -> add(teamMailbox, username(member), teamRole(member.role())))
            .then();
    }

    public Mono<Void> remove(TeamMailbox teamMailbox, Collection<SpaceSnapshot.Member> members) {
        return Flux.fromIterable(members)
            .filter(member -> isMember(teamMailbox, member))
            .concatMap(member -> remove(teamMailbox, username(member)))
            .then();
    }

    /** Grants the current members their rights again, so that they reach the folders created after they joined. */
    public Mono<Void> regrant(TeamMailbox teamMailbox) {
        return Flux.from(teamMailboxRepository.listMembers(teamMailbox))
            .filter(member -> !isSystemAccount(teamMailbox, member.username()))
            .concatMap(member -> Mono.from(teamMailboxRepository.addMember(teamMailbox, member)))
            .then();
    }

    /**
     * Revokes the rights of every user on the team mailbox, members or not, but its system accounts. The extra senders keep
     * their Post right. Every folder is looked at: a user whose removal failed may have left the root folder only.
     */
    public Mono<Void> removeAll(TeamMailbox teamMailbox) {
        return Flux.from(teamMailboxRepository.listUsersWithRightsOnAnyFolder(teamMailbox))
            .filter(username -> !isSystemAccount(teamMailbox, username))
            .collectList()
            .flatMapMany(Flux::fromIterable)
            .concatMap(username -> remove(teamMailbox, username))
            .then();
    }

    private Mono<List<Username>> usersWithRights(TeamMailbox teamMailbox) {
        return Flux.from(teamMailboxRepository.listUsersWithRights(teamMailbox))
            .filter(username -> !isSystemAccount(teamMailbox, username))
            .collectList();
    }

    private Mono<Void> add(TeamMailbox teamMailbox, Username username, TeamMemberRole role) {
        return Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.of(username, role)));
    }

    private Mono<Void> remove(TeamMailbox teamMailbox, Username username) {
        return Mono.from(teamMailboxRepository.removeMember(teamMailbox, username));
    }

    private static boolean hasRole(TeamMailboxMember member, TeamMemberRole role) {
        return member != null && member.role().equals(role);
    }

    private static Map<Username, TeamMemberRole> wanted(TeamMailbox teamMailbox, Collection<SpaceSnapshot.Member> members) {
        return members.stream()
            .filter(member -> isMember(teamMailbox, member))
            .collect(ImmutableMap.toImmutableMap(SpaceMembers::username, member -> teamRole(member.role()), SpaceMembers::strongest));
    }

    private static TeamMemberRole strongest(TeamMemberRole a, TeamMemberRole b) {
        return WEAKEST_FIRST.indexOf(a) >= WEAKEST_FIRST.indexOf(b) ? a : b;
    }

    private static TeamMemberRole teamRole(SpaceSnapshot.Role role) {
        return switch (role) {
            case ADMIN -> MANAGER;
            case EDITOR -> MEMBER;
            case VIEWER -> READER;
        };
    }

    private static boolean isMember(TeamMailbox teamMailbox, SpaceSnapshot.Member member) {
        if (!hasEmail(member)) {
            return false;
        }
        if (isSystemAccount(teamMailbox, username(member))) {
            LOGGER.warn("Ignoring the space member {}: it is a system account of the team mailbox {}", member.email(),
                teamMailbox.asMailAddress().asString());
            return false;
        }
        return true;
    }

    private static boolean isSystemAccount(TeamMailbox teamMailbox, Username username) {
        Username normalized = normalize(username);
        return Stream.of(teamMailbox.owner(), teamMailbox.admin(), teamMailbox.self())
            .map(SpaceMembers::normalize)
            .anyMatch(normalized::equals);
    }

    private static boolean hasEmail(SpaceSnapshot.Member member) {
        return member.email() != null && !member.email().isBlank();
    }

    private static Username username(SpaceSnapshot.Member member) {
        return normalize(Username.of(member.email()));
    }

    private static Username normalize(Username username) {
        return Username.of(username.asString().toLowerCase(Locale.US));
    }
}
