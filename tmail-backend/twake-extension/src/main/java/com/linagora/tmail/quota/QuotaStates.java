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

import java.util.Locale;
import java.util.Optional;

import jakarta.inject.Inject;
import jakarta.mail.internet.AddressException;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.ReadOnlyAnnotationPredicate;
import org.apache.james.mailbox.SessionProvider;
import org.apache.james.mailbox.model.MailboxAnnotation;
import org.apache.james.mailbox.model.MailboxAnnotationKey;
import org.apache.james.mailbox.model.MailboxConstants;
import org.apache.james.mailbox.model.MailboxPath;
import org.apache.james.mailbox.model.QuotaRoot;
import org.apache.james.mailbox.store.MailboxSessionMapperFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.ImmutableSet;
import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.team.TeamMailboxNameSpace;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

/**
 * The Twake Quota pool and member states of each user and team mailbox, stored as annotations of the user's INBOX and
 * of the team mailbox root. Clients can read them, only TMail writes them, through the
 * {@link org.apache.james.mailbox.store.mail.AnnotationMapper}, as the mailbox manager refuses read only keys.
 */
public class QuotaStates {
    public enum Level {
        OK, WARNING, CRITICAL, EXCEEDED;

        static Optional<Level> parse(String value) {
            return switch (value) {
                case "ok" -> Optional.of(OK);
                case "warning" -> Optional.of(WARNING);
                case "critical" -> Optional.of(CRITICAL);
                case "exceeded" -> Optional.of(EXCEEDED);
                default -> Optional.empty();
            };
        }

        String asString() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public record State(Level level, long version) {
        public boolean isExceeded() {
            return level == Level.EXCEEDED;
        }
    }

    private record StoredState(@JsonProperty("level") String level, @JsonProperty("version") long version) {
    }

    private record Target(Username owner, MailboxPath path) {
        static Target of(TeamMailbox teamMailbox) {
            return new Target(teamMailbox.owner(), teamMailbox.mailboxPath());
        }

        static Target of(Username user) {
            return new Target(user, MailboxPath.inbox(user));
        }
    }

    public static final String PREFIX = "/shared/vendor/twake/quota/";
    public static final MailboxAnnotationKey POOL = new MailboxAnnotationKey(PREFIX + "pool");
    public static final MailboxAnnotationKey MEMBER = new MailboxAnnotationKey(PREFIX + "member");
    public static final ImmutableSet<MailboxAnnotationKey> KEYS = ImmutableSet.of(POOL, MEMBER);
    public static final ReadOnlyAnnotationPredicate READ_ONLY = key -> key.asString().startsWith(PREFIX);

    private static final Logger LOGGER = LoggerFactory.getLogger(QuotaStates.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    // Not the MailboxManager: it needs the QuotaManager, that needs this
    private final SessionProvider sessionProvider;
    private final MailboxSessionMapperFactory mapperFactory;

    @Inject
    public QuotaStates(SessionProvider sessionProvider, MailboxSessionMapperFactory mapperFactory) {
        this.sessionProvider = sessionProvider;
        this.mapperFactory = mapperFactory;
    }

    public Mono<Void> applyPool(Username user, State state) {
        return apply(Target.of(user), POOL, state);
    }

    public Mono<Void> applyPool(TeamMailbox teamMailbox, State state) {
        return apply(Target.of(teamMailbox), POOL, state);
    }

    public Mono<Void> applyMember(Username member, State state) {
        return apply(Target.of(member), MEMBER, state);
    }

    public Mono<Boolean> isExceeded(QuotaRoot quotaRoot) {
        return Mono.fromCallable(() -> target(quotaRoot))
            .flatMap(Mono::justOrEmpty)
            .flatMap(target -> {
                MailboxSession session = sessionProvider.createSystemSession(target.owner());
                return mapperFactory.getMailboxMapper(session).findMailboxByPath(target.path())
                    .flatMapMany(mailbox -> mapperFactory.getAnnotationMapper(session).getAnnotationsByKeysReactive(mailbox.getMailboxId(), KEYS))
                    .flatMap(annotation -> Mono.justOrEmpty(parse(annotation)))
                    .any(State::isExceeded);
            })
            .defaultIfEmpty(false);
    }

    /** A mailbox that does not exist yet gets the next state, a newer one replaces the stored one. */
    private Mono<Void> apply(Target target, MailboxAnnotationKey key, State state) {
        MailboxSession session = sessionProvider.createSystemSession(target.owner());
        var annotationMapper = mapperFactory.getAnnotationMapper(session);
        return mapperFactory.getMailboxMapper(session).findMailboxByPath(target.path())
            .flatMap(mailbox -> Flux.from(annotationMapper.getAnnotationsByKeysReactive(mailbox.getMailboxId(), ImmutableSet.of(key)))
                .next()
                .flatMap(annotation -> Mono.justOrEmpty(parse(annotation)))
                .filter(stored -> stored.version() >= state.version())
                .hasElement()
                .flatMap(isStale -> {
                    if (isStale) {
                        return Mono.empty();
                    }
                    return Mono.from(annotationMapper.insertAnnotationReactive(mailbox.getMailboxId(),
                        MailboxAnnotation.newInstance(key, serialize(state))));
                }))
            .then();
    }

    private static Optional<Target> target(QuotaRoot quotaRoot) {
        String value = quotaRoot.getValue();
        int separator = value.indexOf('&');
        if (separator < 0 || quotaRoot.getDomain().isEmpty()) {
            return Optional.empty();
        }
        String namespace = value.substring(0, separator);
        String name = value.substring(separator + 1);
        if (namespace.equals(MailboxConstants.USER_NAMESPACE)) {
            return Optional.of(Target.of(Username.of(name)));
        }
        if (namespace.equals(TeamMailboxNameSpace.TEAM_MAILBOX_NAMESPACE())) {
            try {
                return OptionConverters.toJava(TeamMailbox.asTeamMailbox(new MailAddress(name))).map(Target::of);
            } catch (AddressException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static Optional<State> parse(MailboxAnnotation annotation) {
        return annotation.getValue().flatMap(value -> {
            try {
                StoredState stored = OBJECT_MAPPER.readValue(value, StoredState.class);
                return Optional.ofNullable(stored.level())
                    .flatMap(Level::parse)
                    .map(level -> new State(level, stored.version()));
            } catch (JsonProcessingException e) {
                LOGGER.warn("Ignoring the invalid {} annotation: {}", annotation.getKey().asString(), value);
                return Optional.empty();
            }
        });
    }

    private static String serialize(State state) {
        try {
            return OBJECT_MAPPER.writeValueAsString(new StoredState(state.level().asString(), state.version()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
