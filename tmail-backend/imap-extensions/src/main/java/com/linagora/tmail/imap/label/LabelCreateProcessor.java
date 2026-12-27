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
import com.linagora.tmail.james.jmap.model.LabelCreationRequest;
import com.linagora.tmail.james.jmap.model.LabelId;
import com.linagora.tmail.james.jmap.model.TooManyLabelsException;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

/**
 * Presentation of {@link LabelRepository#addLabel}, like the creations of the JMAP {@code Label/set} method.
 *
 * <p>Unlike JMAP, the client may choose the keyword of the label: the one of a tag it already uses (eg a Thunderbird tag).
 * The repository offers no conditional insert: two concurrent creations of the same keyword both succeed, the last one wins.</p>
 */
public class LabelCreateProcessor extends TMailExtensionProcessor<LabelRequests.CreateRequest> {
    private static final HumanReadableText ALREADY_EXISTS = new HumanReadableText("com.linagora.tmail.imap.LABEL_ALREADY_EXISTS",
        "A label already exists for this keyword.");

    private final LabelRepository labelRepository;
    private final LabelChangeNotifier labelChangeNotifier;

    @Inject
    public LabelCreateProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                                LabelRepository labelRepository, LabelChangeNotifier labelChangeNotifier) {
        super(LabelRequests.CreateRequest.class, mailboxManager, factory, metricFactory, ImmutableList.of());
        this.labelRepository = labelRepository;
        this.labelChangeNotifier = labelChangeNotifier;
    }

    @Override
    protected Mono<Void> processEnabledRequest(LabelRequests.CreateRequest request, ImapSession session, Responder responder) {
        Username username = session.getMailboxSession().getUser();
        return request.getKeyword()
            .map(keyword -> createWithKeyword(username, request, keyword, responder))
            .orElseGet(() -> Mono.from(labelRepository.addLabel(username, new LabelCreationRequest(request.getDisplayName(),
                    OptionConverters.toScala(request.getColor()), OptionConverters.toScala(request.getDescription()), false)))
                .flatMap(label -> labelChangeNotifier.created(username, label.id())
                    .then(Mono.fromRunnable(() -> respondCreated(request, label, responder))))
                .then())
            .onErrorResume(TooManyLabelsException.class, e -> {
                no(request, responder, new HumanReadableText("com.linagora.tmail.imap.TOO_MANY_LABELS", e.getMessage()));
                return Mono.empty();
            });
    }

    private Mono<Void> createWithKeyword(Username username, LabelRequests.CreateRequest request, String keyword, Responder responder) {
        LabelId labelId = LabelId.fromKeyword(keyword);
        Label label = new Label(labelId, request.getDisplayName(), keyword,
            OptionConverters.toScala(request.getColor()), OptionConverters.toScala(request.getDescription()), false);

        return Flux.from(labelRepository.getLabels(username, ImmutableList.of(labelId)))
            .hasElements()
            .flatMap(exists -> {
                if (exists) {
                    no(request, responder, ALREADY_EXISTS);
                    return Mono.empty();
                }
                return Mono.from(labelRepository.addLabel(username, label))
                    .then(labelChangeNotifier.created(username, labelId))
                    .then(Mono.fromRunnable(() -> respondCreated(request, label, responder)));
            });
    }

    private void respondCreated(LabelRequests.CreateRequest request, Label label, Responder responder) {
        responder.respond(new LabelResponse(label));
        okComplete(request, responder);
    }

    @Override
    protected MDCBuilder mdc(LabelRequests.CreateRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailLabelImapPackage.CREATE.getName());
    }
}
