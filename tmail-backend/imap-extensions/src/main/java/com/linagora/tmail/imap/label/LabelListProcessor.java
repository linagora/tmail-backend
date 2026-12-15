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

package com.linagora.tmail.imap.label;

import java.util.List;

import org.apache.james.imap.api.message.Capability;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.processor.AbstractMailboxProcessor;
import org.apache.james.imap.processor.CapabilityImplementingProcessor;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.util.MDCBuilder;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;
import com.linagora.tmail.james.jmap.label.LabelRepository;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Presentation of {@link LabelRepository#listLabels}, like the JMAP {@code Label/get} method.
 */
public class LabelListProcessor extends AbstractMailboxProcessor<LabelRequests.ListRequest> implements CapabilityImplementingProcessor {
    private final LabelRepository labelRepository;

    @Inject
    public LabelListProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                              LabelRepository labelRepository) {
        super(LabelRequests.ListRequest.class, mailboxManager, factory, metricFactory);
        this.labelRepository = labelRepository;
    }

    @Override
    public List<Capability> getImplementedCapabilities(ImapSession session) {
        return ImmutableList.of(Capability.of(TMailLabelImapPackage.CAPABILITY));
    }

    @Override
    protected Mono<Void> processRequestReactive(LabelRequests.ListRequest request, ImapSession session, Responder responder) {
        return Flux.from(labelRepository.listLabels(session.getMailboxSession().getUser()))
            .doOnNext(label -> responder.respond(new LabelResponse(label)))
            .then(Mono.fromRunnable(() -> okComplete(request, responder)));
    }

    @Override
    protected MDCBuilder mdc(LabelRequests.ListRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailLabelImapPackage.LIST.getName());
    }
}
