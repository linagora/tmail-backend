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

package com.linagora.tmail.imap.settings;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import jakarta.inject.Named;

import org.apache.james.core.Username;
import org.apache.james.events.Event;
import org.apache.james.events.EventBus;
import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.jmap.InjectionKeys;
import org.apache.james.jmap.api.model.State;
import org.apache.james.jmap.api.model.TypeName;
import org.apache.james.jmap.change.AccountIdRegistrationKey;
import org.apache.james.jmap.change.StateChangeEvent;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.util.MDCBuilder;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Sets;
import com.google.inject.Inject;
import com.linagora.tmail.imap.TMailExtensionProcessor;
import com.linagora.tmail.james.jmap.settings.JmapSettingsKey;
import com.linagora.tmail.james.jmap.settings.JmapSettingsPatch;
import com.linagora.tmail.james.jmap.settings.JmapSettingsPatch$;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsValue;
import com.linagora.tmail.james.jmap.settings.ReadOnlyPropertyProviderAggregator;
import com.linagora.tmail.james.jmap.settings.SettingsStateUpdate;
import com.linagora.tmail.james.jmap.settings.SettingsTypeName$;

import reactor.core.publisher.Mono;

/**
 * Presentation of {@link JmapSettingsRepository#updatePartial}, like the JMAP {@code Settings/set} method: only the
 * owner of the account changes its settings, read-only settings can not be changed, and JMAP clients are notified of the
 * change.
 */
public class SettingsSetProcessor extends TMailExtensionProcessor<SettingsRequests.SetRequest> {
    private static final HumanReadableText DELEGATED = new HumanReadableText("com.linagora.tmail.imap.SETTINGS_OWNER_ONLY",
        "Only the owner of the account can change its settings.");

    private final JmapSettingsRepository settingsRepository;
    private final ReadOnlyPropertyProviderAggregator readOnlyProperties;
    private final EventBus jmapEventBus;

    @Inject
    public SettingsSetProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                                JmapSettingsRepository settingsRepository, ReadOnlyPropertyProviderAggregator readOnlyProperties,
                                @Named(InjectionKeys.JMAP) EventBus jmapEventBus) {
        super(SettingsRequests.SetRequest.class, mailboxManager, factory, metricFactory, ImmutableList.of());
        this.settingsRepository = settingsRepository;
        this.readOnlyProperties = readOnlyProperties;
        this.jmapEventBus = jmapEventBus;
    }

    @Override
    protected Mono<Void> processEnabledRequest(SettingsRequests.SetRequest request, ImapSession session, Responder responder) {
        MailboxSession mailboxSession = session.getMailboxSession();
        if (isDelegated(mailboxSession)) {
            no(request, responder, DELEGATED);
            return Mono.empty();
        }
        Sets.SetView<JmapSettingsKey> readOnlyKeys = Sets.intersection(request.getChanges().keySet(),
            ImmutableSet.copyOf(readOnlyProperties.readOnlySettings()));
        if (!readOnlyKeys.isEmpty()) {
            no(request, responder, new HumanReadableText("com.linagora.tmail.imap.SETTINGS_READ_ONLY",
                "Cannot modify read-only settings: " + readOnlyKeys.stream().map(JmapSettingsKey::asString).sorted().collect(Collectors.joining(", "))));
            return Mono.empty();
        }

        Username username = mailboxSession.getUser();
        return Mono.from(settingsRepository.updatePartial(username, asPatch(request)))
            .flatMap(stateUpdate -> notifyJmapClients(username, stateUpdate))
            .then(Mono.fromRunnable(() -> {
                request.getChanges().forEach((key, value) ->
                    responder.respond(new SettingResponse(key.asString(), value.map(JmapSettingsValue::value), false)));
                okComplete(request, responder);
            }))
            .onErrorResume(IllegalArgumentException.class, e -> {
                // eg too many settings
                no(request, responder, new HumanReadableText("com.linagora.tmail.imap.SETTINGS_INVALID", e.getMessage()));
                return Mono.empty();
            })
            .then();
    }

    private JmapSettingsPatch asPatch(SettingsRequests.SetRequest request) {
        return request.getChanges().entrySet().stream()
            .map(this::asPatch)
            .reduce(JmapSettingsPatch::merge)
            .orElseThrow(() -> new IllegalStateException("A set request has at least one change"));
    }

    private JmapSettingsPatch asPatch(Map.Entry<JmapSettingsKey, Optional<JmapSettingsValue>> change) {
        return change.getValue()
            .map(value -> JmapSettingsPatch$.MODULE$.toUpsert(change.getKey(), value.value()))
            .orElseGet(() -> JmapSettingsPatch$.MODULE$.toRemove(change.getKey()));
    }

    private Mono<Void> notifyJmapClients(Username username, SettingsStateUpdate stateUpdate) {
        if (stateUpdate.oldState().equals(stateUpdate.newState())) {
            return Mono.empty();
        }
        scala.collection.immutable.Map<TypeName, State> changes = scala.collection.immutable.Map$.MODULE$
            .<TypeName, State>empty()
            .updated(SettingsTypeName$.MODULE$, stateUpdate.newState());
        return Mono.from(jmapEventBus.dispatch(new StateChangeEvent(Event.EventId.random(), username, changes),
            AccountIdRegistrationKey.of(username)));
    }

    @Override
    protected MDCBuilder mdc(SettingsRequests.SetRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailSettingsImapPackage.SET.getName());
    }
}
