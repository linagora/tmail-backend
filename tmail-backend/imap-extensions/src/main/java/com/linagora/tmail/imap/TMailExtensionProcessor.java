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

import java.util.List;

import org.apache.james.imap.api.ImapMessage;
import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.api.message.Capability;
import org.apache.james.imap.api.message.request.ImapRequest;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.processor.AbstractMailboxProcessor;
import org.apache.james.imap.processor.EnableProcessor;
import org.apache.james.imap.processor.PermitEnableCapabilityProcessor;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;

import com.google.common.collect.ImmutableList;

import reactor.core.publisher.Mono;

/**
 * Base of the processors of the Twake Mail IMAP extensions: their commands are only accepted once the client ran
 * {@code ENABLE X-TMAIL}, so that clients not aware of them never get their responses.
 */
public abstract class TMailExtensionProcessor<R extends ImapRequest> extends AbstractMailboxProcessor<R> implements PermitEnableCapabilityProcessor {
    public static final Capability X_TMAIL = Capability.of("X-TMAIL");
    private static final HumanReadableText NOT_ENABLED = new HumanReadableText("com.linagora.tmail.imap.X_TMAIL_NOT_ENABLED",
        "X-TMAIL must be enabled first: ENABLE X-TMAIL");

    private final ImmutableList<Capability> capabilities;

    protected TMailExtensionProcessor(Class<R> acceptableClass, MailboxManager mailboxManager, StatusResponseFactory factory,
                                      MetricFactory metricFactory, List<Capability> extensionCapabilities) {
        super(acceptableClass, mailboxManager, factory, metricFactory);
        this.capabilities = ImmutableList.<Capability>builder()
            .add(X_TMAIL)
            .addAll(extensionCapabilities)
            .build();
    }

    @Override
    public List<Capability> getImplementedCapabilities(ImapSession session) {
        return capabilities;
    }

    @Override
    public List<Capability> getPermitEnableCapabilities(ImapSession session) {
        return ImmutableList.of(X_TMAIL);
    }

    @Override
    public Mono<Void> enable(ImapMessage message, Responder responder, ImapSession session, Capability capability) {
        // EnableProcessor records X-TMAIL in the session
        return Mono.empty();
    }

    @Override
    protected final Mono<Void> processRequestReactive(R request, ImapSession session, Responder responder) {
        if (!EnableProcessor.getEnabledCapabilities(session).contains(X_TMAIL)) {
            taggedBad(request, responder, NOT_ENABLED);
            return Mono.empty();
        }
        return processEnabledRequest(request, session, responder);
    }

    protected abstract Mono<Void> processEnabledRequest(R request, ImapSession session, Responder responder);
}
