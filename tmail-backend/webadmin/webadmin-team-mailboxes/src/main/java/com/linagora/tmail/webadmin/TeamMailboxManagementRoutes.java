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

package com.linagora.tmail.webadmin;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.inject.Inject;
import jakarta.mail.internet.AddressException;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.domainlist.api.DomainList;
import org.apache.james.domainlist.api.DomainListException;
import org.apache.james.mailbox.CrossDomainAccess;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.exception.DifferentDomainException;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.exception.MailboxExistsException;
import org.apache.james.mailbox.exception.MailboxNameException;
import org.apache.james.mailbox.exception.MailboxNotFoundException;
import org.apache.james.mailbox.exception.UnsupportedRightException;
import org.apache.james.mailbox.model.MailboxACL;
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.search.MailboxQuery;
import org.apache.james.mailbox.model.search.PrefixedWildcard;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.user.api.UsersRepositoryException;
import org.apache.james.webadmin.Constants;
import org.apache.james.webadmin.Routes;
import org.apache.james.webadmin.utils.ErrorResponder;
import org.apache.james.webadmin.utils.JsonExtractException;
import org.apache.james.webadmin.utils.JsonExtractor;
import org.apache.james.webadmin.utils.JsonTransformer;
import org.apache.james.webadmin.utils.Responses;
import org.eclipse.jetty.http.HttpStatus;
import org.reactivestreams.Publisher;

import com.google.common.base.Preconditions;
import com.google.common.base.Throwables;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxMailReception;
import com.linagora.tmail.team.TeamMailboxMember;
import com.linagora.tmail.team.TeamMailboxName;
import com.linagora.tmail.team.TeamMailboxNameConflictException;
import com.linagora.tmail.team.TeamMailboxNameSpace;
import com.linagora.tmail.team.TeamMailboxNotFoundException;
import com.linagora.tmail.team.TeamMailboxRepository;
import com.linagora.tmail.team.TeamMailboxRepositoryImpl;
import com.linagora.tmail.team.TeamMemberRole;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;
import spark.HaltException;
import spark.Request;
import spark.Route;
import spark.Service;

public class TeamMailboxManagementRoutes implements Routes {
    public record TeamMailboxFolderResponse(String mailboxName, String mailboxId) {}

    public record TeamMailboxResponse(String name, String emailAddress) {
            static TeamMailboxResponse from(TeamMailbox teamMailbox) {
                Preconditions.checkNotNull(teamMailbox);
                return new TeamMailboxResponse(teamMailbox.mailboxName().asString(), teamMailbox.asMailAddress().asString());
            }

            static TeamMailboxResponse of(String name, String emailAddress) {
                Preconditions.checkNotNull(name);
                Preconditions.checkNotNull(emailAddress);
                return new TeamMailboxResponse(name, emailAddress);
            }

    }

    public record SubAddressingResponse(boolean enabled) {}

    public record MailReceptionResponse(boolean enabled) {}

    static class SubAddressingDTO {
        private Boolean enabled;

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(Boolean enabled) {
            this.enabled = enabled;
        }
    }

    static class TeamMailboxMemberResponse {
        private final Username username;
        private final String role;

        TeamMailboxMemberResponse(Username username, String role) {
            this.username = username;
            this.role = role;
        }

        public String getUsername() {
            return username.asString();
        }

        public String getRole() {
            return role;
        }
    }

    private static final String TEAM_MAILBOX_DOMAIN_PARAM = ":dom";
    private static final String TEAM_MAILBOX_NAME_PARAM = ":name";
    private static final String MEMBER_USERNAME_PARAM = ":username";
    private static final String FOLDER_NAME_PARAM = ":folderName";
    private static final String ACL_USER_PARAM = ":aclUser";
    private static final String EXTRA_SENDER_USERNAME_PARAM = ":senderUsername";
    private static final String ROLE_PARAM = "role";
    public static final String TEAM_MAILBOXES_BASE_PATH = "/team-mailboxes";
    public static final String BASE_PATH = Constants.SEPARATOR + "domains" + Constants.SEPARATOR + TEAM_MAILBOX_DOMAIN_PARAM + Constants.SEPARATOR + "team-mailboxes";
    public static final String MEMBER_BASE_PATH = BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM + Constants.SEPARATOR + "members";
    public static final String MAILBOX_BASE_PATH = BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM + Constants.SEPARATOR + "mailboxes";
    public static final String EXTRA_SENDERS_BASE_PATH = BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM + "/extraSenders";
    public static final String EXTRA_SENDER_USER_PATH = EXTRA_SENDERS_BASE_PATH + Constants.SEPARATOR + EXTRA_SENDER_USERNAME_PARAM;
    public static final String MAIL_RECEPTION_PATH = BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM + "/mail-reception";
    public static final String REMOTE_MAIL_RECEPTION_PATH = BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM + "/remote-mail-reception";

    private static final JsonExtractor<SubAddressingDTO> SUB_ADDRESSING_JSON_EXTRACTOR = new JsonExtractor<>(SubAddressingDTO.class);

    private final TeamMailboxRepository teamMailboxRepository;
    private final DomainList domainList;
    private final MailboxManager mailboxManager;
    private final TeamMailboxMailReception teamMailboxMailReception;
    private final UsersRepository usersRepository;
    private final JsonTransformer jsonTransformer;

    @Inject
    public TeamMailboxManagementRoutes(TeamMailboxRepository teamMailboxRepository,
                                       DomainList domainList,
                                       MailboxManager mailboxManager,
                                       TeamMailboxMailReception teamMailboxMailReception,
                                       UsersRepository usersRepository,
                                       JsonTransformer jsonTransformer) {
        this.teamMailboxRepository = teamMailboxRepository;
        this.domainList = domainList;
        this.mailboxManager = mailboxManager;
        this.teamMailboxMailReception = teamMailboxMailReception;
        this.usersRepository = usersRepository;
        this.jsonTransformer = jsonTransformer;
    }

    @Override
    public String getBasePath() {
        return BASE_PATH;
    }

    @Override
    public void define(Service service) {
        service.post(TEAM_MAILBOXES_BASE_PATH, repositionSystemRights(), jsonTransformer);

        service.get(BASE_PATH, getTeamMailboxesByDomain(), jsonTransformer);
        service.delete(BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM, deleteTeamMailbox(), jsonTransformer);
        service.put(BASE_PATH + Constants.SEPARATOR + TEAM_MAILBOX_NAME_PARAM, addTeamMailbox(), jsonTransformer);

        service.get(MAILBOX_BASE_PATH, getMailboxFolders(), jsonTransformer);
        service.put(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM, createMailboxFolder(), jsonTransformer);
        service.delete(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM, deleteMailboxFolder(), jsonTransformer);
        service.get(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/messageCount", messageCount());
        service.get(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/unseenMessageCount", unseenMessageCount());
        service.get(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/extraAcl", getExtraAcl(), jsonTransformer);
        service.put(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/extraAcl" + Constants.SEPARATOR + ACL_USER_PARAM, setExtraAclUser(), jsonTransformer);
        service.delete(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/extraAcl" + Constants.SEPARATOR + ACL_USER_PARAM, deleteExtraAclUser(), jsonTransformer);
        service.delete(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/extraAcl", deleteExtraAcl(), jsonTransformer);
        service.get(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/subaddressing", getSubAddressing(), jsonTransformer);
        service.put(MAILBOX_BASE_PATH + Constants.SEPARATOR + FOLDER_NAME_PARAM + "/subaddressing", setSubAddressing(), jsonTransformer);

        service.get(MEMBER_BASE_PATH, getMembers(), jsonTransformer);
        service.delete(MEMBER_BASE_PATH + Constants.SEPARATOR + MEMBER_USERNAME_PARAM, deleteMember(), jsonTransformer);
        service.put(MEMBER_BASE_PATH + Constants.SEPARATOR + MEMBER_USERNAME_PARAM, addMember(), jsonTransformer);

        service.get(MAIL_RECEPTION_PATH, getMailReception(teamMailboxMailReception::isMailReceptionEnabled), jsonTransformer);
        service.put(MAIL_RECEPTION_PATH, setMailReception(teamMailboxMailReception::setMailReceptionEnabled), jsonTransformer);
        service.get(REMOTE_MAIL_RECEPTION_PATH, getMailReception(teamMailboxMailReception::isRemoteMailReceptionEnabled), jsonTransformer);
        service.put(REMOTE_MAIL_RECEPTION_PATH, setMailReception(teamMailboxMailReception::setRemoteMailReceptionEnabled), jsonTransformer);

        service.get(EXTRA_SENDERS_BASE_PATH, getExtraSenders(), jsonTransformer);
        service.put(EXTRA_SENDER_USER_PATH, addExtraSender(), jsonTransformer);
        service.delete(EXTRA_SENDER_USER_PATH, deleteExtraSender(), jsonTransformer);
    }

    private Domain extractDomain(Request request) {
        return Domain.of(request.params(TEAM_MAILBOX_DOMAIN_PARAM));
    }

    private TeamMailboxName extractName(Request request) {
        return TeamMailboxName.fromString(request.params(TEAM_MAILBOX_NAME_PARAM))
            .fold(e -> {
                throw e;
            }, x -> x);
    }

    private Username extractMemberUser(Request request) {
        return Username.of(request.params(MEMBER_USERNAME_PARAM));
    }

    private TeamMemberRole extractRole(Request request) {
        String role = request.queryParams(ROLE_PARAM);
        if (Objects.isNull(role)) {
            return new TeamMemberRole(TeamMemberRole.MemberRole());
        }
        return OptionConverters.toJava(TeamMemberRole.from(role)).orElseThrow(() -> ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message("Wrong role: " + role)
            .haltError());
    }

    private HaltException teamMailboxNotFoundException(TeamMailbox teamMailbox, Exception exception) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.NOT_FOUND_404)
            .type(ErrorResponder.ErrorType.NOT_FOUND)
            .message("The requested team mailbox does not exists")
            .cause(exception)
            .haltError();
    }

    public Route repositionSystemRights() {
        return (request, response) -> {
            String action = request.queryParams("action");
            if (!"repositionSystemRights".equals(action)) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Invalid action supplied: " + action + ". Supported actions: [repositionSystemRights]")
                    .haltError();
            }
            MailboxSession session = mailboxManager.createSystemSession(Username.of("repositionSystemRights"));

            Flux.fromIterable(mailboxManager.list(session))
                .filter(mailboxPath -> mailboxPath.getNamespace().equals("#TeamMailbox"))

                .flatMap(mailboxPath -> {
                    TeamMailbox teamMailbox = TeamMailbox.from(mailboxPath).get();
                    MailboxSession ownerSession = mailboxManager.createSystemSession(teamMailbox.owner());

                    return Mono.from(mailboxManager.applyRightsCommandReactive(mailboxPath, MailboxACL.command().forUser(teamMailbox.admin()).rights(MailboxACL.FULL_RIGHTS).asReplacement(), ownerSession))
                        .then(Mono.from(mailboxManager.applyRightsCommandReactive(mailboxPath, MailboxACL.command().forUser(teamMailbox.self()).rights(MailboxACL.FULL_RIGHTS).asReplacement(), ownerSession)));
                })
                .then()
                .block();

            return Responses.returnNoContent(response);
        };
    }

    public Route getTeamMailboxesByDomain() {
        return (request, response) -> {
            Domain domain = extractDomain(request);
            return Flux.from(teamMailboxRepository.listTeamMailboxes(domain))
                .map(TeamMailboxResponse::from)
                .collectList().block();
        };
    }

    public Route deleteTeamMailbox() {
        return (request, response) -> {
            Domain domain = extractDomain(request);
            TeamMailboxName teamMailboxName = extractName(request);
            TeamMailbox teamMailbox = new TeamMailbox(domain, teamMailboxName);

            Mono.from(teamMailboxRepository.deleteTeamMailbox(teamMailbox))
                .block();
            return Responses.returnNoContent(response);
        };
    }

    public Route addTeamMailbox() {
        return (request, response) -> {
            Domain domain = extractDomain(request);
            TeamMailboxName teamMailboxName = extractName(request);
            if (!domainList.containsDomain(domain)) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The domain do not exist: " + domain.asString())
                    .haltError();
            }

            TeamMailbox teamMailbox = new TeamMailbox(domain, teamMailboxName);

            return Mono.from(teamMailboxRepository.createTeamMailbox(teamMailbox))
                .then(Mono.just(Responses.returnNoContent(response)))
                .onErrorResume(TeamMailboxNameConflictException.class, e -> {
                    throw ErrorResponder.builder()
                        .statusCode(HttpStatus.CONFLICT_409)
                        .type(ErrorResponder.ErrorType.WRONG_STATE)
                        .message(e.getMessage())
                        .haltError();
                })
                .onErrorResume(MailboxNameException.class, e -> {
                    throw ErrorResponder.builder()
                        .statusCode(HttpStatus.BAD_REQUEST_400)
                        .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                        .message("Attempt to create an invalid team mailbox")
                        .cause(e)
                        .haltError();
                })
                .block();
        };
    }

    public Route getMailboxFolders() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.self());
            String teamMailboxNameStr = teamMailbox.mailboxName().asString();
            String folderPrefix = teamMailboxNameStr + MailboxConstants.FOLDER_DELIMITER;

            MailboxQuery query = MailboxQuery.builder()
                .namespace(TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE())
                .user(teamMailbox.owner())
                .expression(new PrefixedWildcard(teamMailboxNameStr))
                .build();

            return mailboxManager.search(query, MailboxManager.MailboxSearchFetchType.Minimal, session)
                .filter(metaData -> TeamMailboxRepositoryImpl.belongsTo(metaData.getPath(), teamMailbox))
                .map(metaData -> {
                    String fullName = metaData.getPath().getName();
                    String mailboxName = fullName.startsWith(folderPrefix) ? fullName.substring(folderPrefix.length()) : fullName;
                    return new TeamMailboxFolderResponse(mailboxName, metaData.getId().serialize());
                })
                .collectList()
                .block();
        };
    }

    public Route createMailboxFolder() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            if (folderName.startsWith(String.valueOf(MailboxConstants.NAMESPACE_PREFIX_CHAR))) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Attempt to create an invalid mailbox: a folder name can not start with the namespace prefix '#'")
                    .haltError();
            }
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                mailboxManager.createMailbox(teamMailbox.mailboxPath(folderName), session);
            } catch (MailboxExistsException e) {
                // Idempotent
            } catch (MailboxNameException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Attempt to create an invalid mailbox")
                    .cause(e)
                    .haltError();
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route deleteMailboxFolder() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxPath folderPath = teamMailbox.mailboxPath(folderName);
            try {
                folderPath.assertAcceptable(MailboxConstants.FOLDER_DELIMITER);
            } catch (MailboxNameException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Attempt to delete an invalid mailbox")
                    .cause(e)
                    .haltError();
            }
            if (teamMailbox.defaultMailboxPaths().contains(folderPath)) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("'" + folderName + "' is a system folder of the team mailbox and can not be deleted")
                    .haltError();
            }
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                mailboxManager.deleteMailbox(folderPath, session);
            } catch (MailboxNotFoundException e) {
                // Idempotent - folder does not exist
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route messageCount() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                return mailboxManager.getMailbox(teamMailbox.mailboxPath(folderName), session)
                    .getMessageCount(session);
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
        };
    }

    public Route unseenMessageCount() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                return mailboxManager.getMailbox(teamMailbox.mailboxPath(folderName), session)
                    .getMailboxCounters(session)
                    .getUnseen();
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
        };
    }

    private Username extractAclUser(Request request) {
        return Username.of(request.params(ACL_USER_PARAM));
    }

    private void assertNotProtectedAclUser(Username aclUser, TeamMailbox teamMailbox) {
        assertNotProtectedUser(aclUser, teamMailbox, "managed via extraAcl");
    }

    private void assertNotProtectedExtraSender(Username sender, TeamMailbox teamMailbox) {
        assertNotProtectedUser(sender, teamMailbox, "managed as an extra sender");
    }

    private boolean isMember(Username user, TeamMailbox teamMailbox) {
        return Flux.from(teamMailboxRepository.listMembers(teamMailbox))
            .any(member -> member.username().equals(user))
            .block();
    }

    private boolean hasExtraAcl(Username user, MailboxPath folder, MailboxSession session) throws MailboxException {
        return mailboxManager.listRights(folder, session)
            .getEntries()
            .containsKey(MailboxACL.EntryKey.createUserEntryKey(user));
    }

    // Domain administrators can call these routes: the answer must not tell whether a user of another domain exists. A user
    // who already has access is not checked, so that the rights granted before cross domain access was disabled can be reduced
    private void assertExistingUser(Username user, TeamMailbox teamMailbox, Supplier<HaltException> unmanagedDomainError) throws DomainListException, UsersRepositoryException {
        Optional<Domain> domain = user.getDomainPart();
        if (!CrossDomainAccess.isAllowed(user, teamMailbox.self())) {
            throw unmanagedDomainError.get();
        }
        if (domain.isEmpty() || !domainList.containsDomain(domain.get())) {
            throw unmanagedDomainError.get();
        }
        if (!usersRepository.contains(user)) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.NOT_FOUND_404)
                .type(ErrorResponder.ErrorType.NOT_FOUND)
                .message("User " + user.asString() + " does not exist")
                .haltError();
        }
    }

    private void assertNotProtectedUser(Username aclUser, TeamMailbox teamMailbox, String action) {
        Set<String> systemUsernames = Set.of(teamMailbox.owner().asString(), teamMailbox.admin().asString(), teamMailbox.self().asString());
        if (systemUsernames.contains(aclUser.asString())) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message(aclUser.asString() + " is a system user and cannot be " + action)
                .haltError();
        }
        if (isMember(aclUser, teamMailbox)) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message(aclUser.asString() + " is a team mailbox member and cannot be " + action)
                .haltError();
        }
    }

    public Route getExtraAcl() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());

            Set<String> systemUsernames = Set.of(teamMailbox.owner().asString(), teamMailbox.admin().asString(), teamMailbox.self().asString());
            Set<String> memberUsernames = Flux.from(teamMailboxRepository.listMembers(teamMailbox))
                .map(member -> member.username().asString())
                .collect(Collectors.toSet())
                .block();

            try {
                MailboxACL acl = mailboxManager.listRights(teamMailbox.mailboxPath(folderName), session);
                return acl.getEntries().entrySet().stream()
                    .filter(e -> !e.getKey().isNegative())
                    .filter(e -> MailboxACL.NameType.user.equals(e.getKey().getNameType()))
                    .filter(e -> !systemUsernames.contains(e.getKey().getName()))
                    .filter(e -> !memberUsernames.contains(e.getKey().getName()))
                    .collect(Collectors.toMap(e -> e.getKey().getName(), e -> e.getValue().serialize()));
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
        };
    }

    public Route setExtraAclUser() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            Username aclUser = extractAclUser(request);
            assertNotProtectedAclUser(aclUser, teamMailbox);

            MailboxACL.Rfc4314Rights rights;
            try {
                rights = MailboxACL.Rfc4314Rights.deserialize(request.body().trim());
            } catch (UnsupportedRightException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.BAD_REQUEST_400)
                    .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                    .message("Invalid rights: " + request.body())
                    .cause(e)
                    .haltError();
            }

            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
            try {
                mailboxManager.getMailbox(teamMailbox.mailboxPath(folderName), session);
                if (!hasExtraAcl(aclUser, teamMailbox.mailboxPath(folderName), session)) {
                    assertExistingUser(aclUser, teamMailbox, () -> userOfDifferentDomainException(teamMailbox, aclUser));
                }
                mailboxManager.applyRightsCommand(
                    teamMailbox.mailboxPath(folderName),
                    MailboxACL.command().forUser(aclUser).rights(rights).asReplacement(),
                    session);
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            } catch (MailboxException | RuntimeException e) {
                if (isCausedByDifferentDomain(e)) {
                    throw userOfDifferentDomainException(teamMailbox, aclUser);
                }
                throw e;
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route deleteExtraAclUser() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            Username aclUser = extractAclUser(request);
            assertNotProtectedAclUser(aclUser, teamMailbox);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());

            try {
                MailboxACL currentAcl = mailboxManager.listRights(teamMailbox.mailboxPath(folderName), session);
                MailboxACL.EntryKey userKey = MailboxACL.EntryKey.createUserEntryKey(aclUser);
                MailboxACL.Rfc4314Rights userRights = currentAcl.getEntries().get(userKey);
                if (userRights != null) {
                    mailboxManager.setRights(teamMailbox.mailboxPath(folderName), currentAcl.except(userKey, userRights), session);
                }
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route deleteExtraAcl() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());

            Set<String> systemUsernames = Set.of(teamMailbox.owner().asString(), teamMailbox.self().asString(), teamMailbox.admin().asString());
            Set<String> memberUsernames = Flux.from(teamMailboxRepository.listMembers(teamMailbox))
                .map(member -> member.username().asString())
                .collect(Collectors.toSet())
                .block();

            try {
                MailboxACL currentAcl = mailboxManager.listRights(teamMailbox.mailboxPath(folderName), session);
                Map<MailboxACL.EntryKey, MailboxACL.Rfc4314Rights> standardEntries = currentAcl.getEntries().entrySet().stream()
                    .filter(e -> !MailboxACL.NameType.user.equals(e.getKey().getNameType())
                        || e.getKey().isNegative()
                        || systemUsernames.contains(e.getKey().getName())
                        || memberUsernames.contains(e.getKey().getName()))
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
                mailboxManager.setRights(teamMailbox.mailboxPath(folderName), new MailboxACL(standardEntries), session);
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route getSubAddressing() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                MailboxACL acl = mailboxManager.listRights(teamMailbox.mailboxPath(folderName), session);
                boolean enabled = Optional.ofNullable(acl.getEntries().get(MailboxACL.ANYONE_KEY))
                    .map(rights -> rights.contains(MailboxACL.Right.Post))
                    .orElse(false);
                return new SubAddressingResponse(enabled);
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
        };
    }

    public Route setSubAddressing() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            boolean enabled = extractEnabled(request);

            String folderName = request.params(FOLDER_NAME_PARAM);
            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.owner());
            try {
                mailboxManager.getMailbox(teamMailbox.mailboxPath(folderName), session);
                if (enabled) {
                    mailboxManager.applyRightsCommand(
                        teamMailbox.mailboxPath(folderName),
                        MailboxACL.command().key(MailboxACL.ANYONE_KEY).rights(MailboxACL.Right.Post).asAddition(),
                        session);
                } else {
                    mailboxManager.applyRightsCommand(
                        teamMailbox.mailboxPath(folderName),
                        MailboxACL.command().key(MailboxACL.ANYONE_KEY).rights(MailboxACL.Right.Post).asRemoval(),
                        session);
                }
            } catch (MailboxNotFoundException e) {
                throw ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The requested mailbox folder does not exist")
                    .cause(e)
                    .haltError();
            }
            return Responses.returnNoContent(response);
        };
    }

    private boolean extractEnabled(Request request) {
        SubAddressingDTO dto;
        try {
            dto = SUB_ADDRESSING_JSON_EXTRACTOR.parse(request.body());
        } catch (JsonExtractException e) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message("Invalid JSON body: " + e.getMessage())
                .cause(e)
                .haltError();
        }

        if (dto.getEnabled() == null) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message("'enabled' field is mandatory")
                .haltError();
        }
        return dto.getEnabled();
    }

    private TeamMailbox extractExistingTeamMailbox(Request request) {
        TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

        boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
        if (!exists) {
            throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
        }
        return teamMailbox;
    }

    public Route getMailReception(Function<TeamMailbox, Publisher<Boolean>> isEnabled) {
        return (request, response) -> {
            TeamMailbox teamMailbox = extractExistingTeamMailbox(request);

            return Mono.from(isEnabled.apply(teamMailbox))
                .map(MailReceptionResponse::new)
                .block();
        };
    }

    public Route setMailReception(BiFunction<TeamMailbox, Boolean, Publisher<Void>> setEnabled) {
        return (request, response) -> {
            TeamMailbox teamMailbox = extractExistingTeamMailbox(request);
            boolean enabled = extractEnabled(request);

            Mono.from(setEnabled.apply(teamMailbox, enabled))
                .onErrorMap(MailboxNotFoundException.class, e -> ErrorResponder.builder()
                    .statusCode(HttpStatus.NOT_FOUND_404)
                    .type(ErrorResponder.ErrorType.NOT_FOUND)
                    .message("The INBOX of the requested team mailbox does not exist")
                    .cause(e)
                    .haltError())
                .block();
            return Responses.returnNoContent(response);
        };
    }

    public Route getMembers() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));
            return Flux.from(teamMailboxRepository.listMembers(teamMailbox))
                .map(teamMailboxMember -> new TeamMailboxMemberResponse(teamMailboxMember.username(), teamMailboxMember.role().value().toString()))
                .onErrorMap(TeamMailboxNotFoundException.class, e -> teamMailboxNotFoundException(teamMailbox, e))
                .collectList()
                .block();
        };
    }

    public Route addMember() {
        return (request, response) -> {
            Username addUser = extractMemberUser(request);
            TeamMemberRole role = extractRole(request);
            TeamMailbox teamMailbox = extractExistingTeamMailbox(request);
            if (!isMember(addUser, teamMailbox)) {
                assertExistingUser(addUser, teamMailbox, () -> userOfDifferentDomainException(teamMailbox, addUser));
            }
            Mono.from(teamMailboxRepository.addMember(teamMailbox, TeamMailboxMember.of(addUser, role)))
                .onErrorMap(TeamMailboxNotFoundException.class, e -> teamMailboxNotFoundException(teamMailbox, e))
                .onErrorMap(TeamMailboxManagementRoutes::isCausedByDifferentDomain, e -> userOfDifferentDomainException(teamMailbox, addUser))
                .block();
            return Responses.returnNoContent(response);
        };
    }

    private static boolean isCausedByDifferentDomain(Throwable throwable) {
        return Throwables.getCausalChain(throwable).stream()
            .anyMatch(DifferentDomainException.class::isInstance);
    }

    private HaltException userOfDifferentDomainException(TeamMailbox teamMailbox, Username user) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message(user.asString() + " does not belong to the domain of the team mailbox " + teamMailbox.self().asString())
            .haltError();
    }

    public Route deleteMember() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));
            Username removeUser = extractMemberUser(request);
            Mono.from(teamMailboxRepository.removeMember(teamMailbox, removeUser))
                .onErrorMap(TeamMailboxNotFoundException.class, e -> teamMailboxNotFoundException(teamMailbox, e))
                .block();
            return Responses.returnNoContent(response);
        };
    }

    public Route getExtraSenders() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());

            Set<String> systemUsernames = Set.of(teamMailbox.owner().asString(), teamMailbox.admin().asString(), teamMailbox.self().asString());
            Set<String> memberUsernames = Flux.from(teamMailboxRepository.listMembers(teamMailbox))
                .map(member -> member.username().asString())
                .collect(Collectors.toSet())
                .block();

            try {
                MailboxACL acl = mailboxManager.listRights(teamMailbox.mailboxPath(), session);
                return acl.getEntries().entrySet().stream()
                    .filter(e -> !e.getKey().isNegative())
                    .filter(e -> MailboxACL.NameType.user.equals(e.getKey().getNameType()))
                    .filter(e -> !systemUsernames.contains(e.getKey().getName()))
                    .filter(e -> !memberUsernames.contains(e.getKey().getName()))
                    .filter(e -> e.getValue().contains(MailboxACL.Right.Post))
                    .map(e -> e.getKey().getName())
                    .collect(Collectors.toList());
            } catch (MailboxNotFoundException e) {
                return java.util.Collections.emptyList();
            }
        };
    }

    public Route addExtraSender() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            Username senderUser = extractExtraSender(request);
            assertNotProtectedExtraSender(senderUser, teamMailbox);
            assertExistingUser(senderUser, teamMailbox, () -> extraSenderOfDifferentDomainError(teamMailbox).haltError());

            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
            try {
                mailboxManager.applyRightsCommand(
                    teamMailbox.mailboxPath(),
                    MailboxACL.command().forUser(senderUser).rights(MailboxACL.Right.Post).asAddition(),
                    session);
            } catch (DifferentDomainException e) {
                throw extraSenderOfDifferentDomainException(teamMailbox, e);
            }
            return Responses.returnNoContent(response);
        };
    }

    public Route deleteExtraSender() {
        return (request, response) -> {
            TeamMailbox teamMailbox = new TeamMailbox(extractDomain(request), extractName(request));

            boolean exists = Mono.from(teamMailboxRepository.exists(teamMailbox)).map(Boolean.TRUE::equals).block();
            if (!exists) {
                throw teamMailboxNotFoundException(teamMailbox, new TeamMailboxNotFoundException(teamMailbox));
            }

            Username senderUser = extractExtraSender(request);
            assertNotProtectedExtraSender(senderUser, teamMailbox);

            MailboxSession session = mailboxManager.createSystemSession(teamMailbox.admin());
            try {
                mailboxManager.applyRightsCommand(
                    teamMailbox.mailboxPath(),
                    MailboxACL.command().forUser(senderUser).rights(MailboxACL.Right.Post).asRemoval(),
                    session);
            } catch (MailboxNotFoundException e) {
                // Idempotent - treat as success
            }
            return Responses.returnNoContent(response);
        };
    }

    private Username extractExtraSender(Request request) {
        String rawSender = request.params(EXTRA_SENDER_USERNAME_PARAM);
        try {
            Username sender = Username.of(rawSender);
            Preconditions.checkArgument(sender.hasDomainPart(), "missing domain part");
            sender.asMailAddress();
            return sender;
        } catch (IllegalArgumentException | AddressException e) {
            throw ErrorResponder.builder()
                .statusCode(HttpStatus.BAD_REQUEST_400)
                .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
                .message(rawSender + " is not a valid mail address")
                .cause(e)
                .haltError();
        }
    }

    private HaltException extraSenderOfDifferentDomainException(TeamMailbox teamMailbox, DifferentDomainException exception) {
        return extraSenderOfDifferentDomainError(teamMailbox)
            .cause(exception)
            .haltError();
    }

    private ErrorResponder extraSenderOfDifferentDomainError(TeamMailbox teamMailbox) {
        return ErrorResponder.builder()
            .statusCode(HttpStatus.BAD_REQUEST_400)
            .type(ErrorResponder.ErrorType.INVALID_ARGUMENT)
            .message("Extra senders must belong to " + teamMailbox.domain().asString());
    }

}
