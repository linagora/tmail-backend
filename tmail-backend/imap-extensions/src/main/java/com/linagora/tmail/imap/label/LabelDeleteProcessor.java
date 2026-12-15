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

import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.imap.api.display.HumanReadableText;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.util.MDCBuilder;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;
import com.linagora.tmail.imap.TMailExtensionProcessor;
import com.linagora.tmail.james.jmap.label.LabelRepository;
import com.linagora.tmail.james.jmap.model.Label;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Presentation of {@link LabelRepository#deleteLabel}, like the destructions of the JMAP {@code Label/set} method:
 * read-only labels can not be deleted.
 *
 * <p>Unlike JMAP, deleting an unknown label fails, as deleting an unknown mailbox does in IMAP.</p>
 */
public class LabelDeleteProcessor extends TMailExtensionProcessor<LabelRequests.DeleteRequest> {
    private static final HumanReadableText NOT_FOUND = new HumanReadableText("com.linagora.tmail.imap.LABEL_NOT_FOUND",
        "No such label.");
    private static final HumanReadableText READ_ONLY = new HumanReadableText("com.linagora.tmail.imap.LABEL_READ_ONLY",
        "The label is read-only.");

    private final LabelRepository labelRepository;
    private final LabelChangeNotifier labelChangeNotifier;

    @Inject
    public LabelDeleteProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                                LabelRepository labelRepository, LabelChangeNotifier labelChangeNotifier) {
        super(LabelRequests.DeleteRequest.class, mailboxManager, factory, metricFactory, ImmutableList.of());
        this.labelRepository = labelRepository;
        this.labelChangeNotifier = labelChangeNotifier;
    }

    @Override
    protected Mono<Void> processEnabledRequest(LabelRequests.DeleteRequest request, ImapSession session, Responder responder) {
        Username username = session.getMailboxSession().getUser();
        // Branch on the lookup, not on the deletion: it completes empty too.
        return Flux.from(labelRepository.getLabels(username, ImmutableList.of(request.getLabelId())))
            .next()
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .flatMap(label -> label
                .map(found -> delete(username, found, request, responder))
                .orElseGet(() -> Mono.fromRunnable(() -> no(request, responder, NOT_FOUND))));
    }

    private Mono<Void> delete(Username username, Label label, LabelRequests.DeleteRequest request, Responder responder) {
        if (label.readOnly()) {
            no(request, responder, READ_ONLY);
            return Mono.empty();
        }
        return Mono.from(labelRepository.deleteLabel(username, label.id()))
            .then(labelChangeNotifier.destroyed(username, label.id()))
            .then(Mono.fromRunnable(() -> okComplete(request, responder)));
    }

    @Override
    protected MDCBuilder mdc(LabelRequests.DeleteRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailLabelImapPackage.DELETE.getName());
    }
}
