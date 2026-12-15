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

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.james.core.Username;
import org.apache.james.imap.api.message.Capability;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.processor.AbstractMailboxProcessor;
import org.apache.james.imap.processor.CapabilityImplementingProcessor;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.util.MDCBuilder;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;
import com.google.inject.Inject;
import com.linagora.tmail.james.jmap.settings.JmapSettingsKey;
import com.linagora.tmail.james.jmap.settings.JmapSettingsRepository;
import com.linagora.tmail.james.jmap.settings.JmapSettingsValue;
import com.linagora.tmail.james.jmap.settings.ReadOnlyPropertyProviderAggregator;

import reactor.core.publisher.Mono;
import scala.jdk.javaapi.CollectionConverters;

/**
 * Presentation of the settings, like the JMAP {@code Settings/get} method: the values of the read-only settings
 * (eg resolved from the LDAP) take precedence over the ones the user stored.
 */
public class SettingsGetProcessor extends AbstractMailboxProcessor<SettingsRequests.GetRequest> implements CapabilityImplementingProcessor {
    private final JmapSettingsRepository settingsRepository;
    private final ReadOnlyPropertyProviderAggregator readOnlyProperties;

    @Inject
    public SettingsGetProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                                JmapSettingsRepository settingsRepository, ReadOnlyPropertyProviderAggregator readOnlyProperties) {
        super(SettingsRequests.GetRequest.class, mailboxManager, factory, metricFactory);
        this.settingsRepository = settingsRepository;
        this.readOnlyProperties = readOnlyProperties;
    }

    @Override
    public List<Capability> getImplementedCapabilities(ImapSession session) {
        return ImmutableList.of(Capability.of(TMailSettingsImapPackage.CAPABILITY));
    }

    @Override
    protected Mono<Void> processRequestReactive(SettingsRequests.GetRequest request, ImapSession session, Responder responder) {
        Username username = session.getMailboxSession().getUser();
        Set<JmapSettingsKey> readOnlyKeys = ImmutableSet.copyOf(readOnlyProperties.readOnlySettings());

        return Mono.from(settingsRepository.get(username))
            .map(settings -> CollectionConverters.asJava(settings.settings()))
            .defaultIfEmpty(ImmutableMap.of())
            .zipWith(readOnlyProperties.resolveSettings(username))
            .doOnNext(userAndReadOnlySettings -> merge(userAndReadOnlySettings.getT1(), userAndReadOnlySettings.getT2())
                .entrySet()
                .stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().asString()))
                .forEach(entry -> responder.respond(new SettingResponse(entry.getKey().asString(),
                    Optional.of(entry.getValue().value()),
                    readOnlyKeys.contains(entry.getKey())))))
            .then(Mono.fromRunnable(() -> okComplete(request, responder)));
    }

    private Map<JmapSettingsKey, JmapSettingsValue> merge(Map<JmapSettingsKey, JmapSettingsValue> userSettings,
                                                           Map<JmapSettingsKey, JmapSettingsValue> readOnlySettings) {
        return ImmutableMap.<JmapSettingsKey, JmapSettingsValue>builder()
            .putAll(userSettings)
            .putAll(readOnlySettings)
            .buildKeepingLast();
    }

    @Override
    protected MDCBuilder mdc(SettingsRequests.GetRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailSettingsImapPackage.GET.getName());
    }
}
