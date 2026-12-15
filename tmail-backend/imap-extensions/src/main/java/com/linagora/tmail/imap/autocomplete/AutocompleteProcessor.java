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

package com.linagora.tmail.imap.autocomplete;

import java.util.List;
import java.util.Optional;

import org.apache.commons.lang3.StringUtils;
import org.apache.james.imap.api.message.Capability;
import org.apache.james.imap.api.message.response.StatusResponseFactory;
import org.apache.james.imap.api.process.ImapSession;
import org.apache.james.imap.processor.AbstractMailboxProcessor;
import org.apache.james.imap.processor.CapabilityImplementingProcessor;
import org.apache.james.jmap.api.model.AccountId;
import org.apache.james.mailbox.MailboxManager;
import org.apache.james.metrics.api.MetricFactory;
import org.apache.james.util.MDCBuilder;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;
import com.linagora.tmail.james.jmap.contact.EmailAddressContact;
import com.linagora.tmail.james.jmap.contact.EmailAddressContactSearchEngine;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Presentation of {@link EmailAddressContactSearchEngine#autoComplete}, like the JMAP {@code TMailContact/autocomplete} method.
 */
public class AutocompleteProcessor extends AbstractMailboxProcessor<AutocompleteRequest> implements CapabilityImplementingProcessor {
    // Same default as the JMAP TMailContact/autocomplete method
    public static final int LIMIT = 256;

    private final EmailAddressContactSearchEngine searchEngine;

    @Inject
    public AutocompleteProcessor(MailboxManager mailboxManager, StatusResponseFactory factory, MetricFactory metricFactory,
                                 EmailAddressContactSearchEngine searchEngine) {
        super(AutocompleteRequest.class, mailboxManager, factory, metricFactory);
        this.searchEngine = searchEngine;
    }

    @Override
    public List<Capability> getImplementedCapabilities(ImapSession session) {
        return ImmutableList.of(Capability.of(TMailAutocompleteImapPackage.CAPABILITY));
    }

    @Override
    protected Mono<Void> processRequestReactive(AutocompleteRequest request, ImapSession session, Responder responder) {
        AccountId accountId = AccountId.fromUsername(session.getMailboxSession().getUser());
        return Flux.from(searchEngine.autoComplete(accountId, request.getText(), LIMIT))
            .doOnNext(contact -> responder.respond(asResponse(contact)))
            .then(Mono.fromRunnable(() -> okComplete(request, responder)));
    }

    private AutocompleteResponse asResponse(EmailAddressContact contact) {
        return new AutocompleteResponse(
            Optional.of(contact.fields().fullName()).filter(StringUtils::isNotBlank),
            contact.fields().address());
    }

    @Override
    protected MDCBuilder mdc(AutocompleteRequest request) {
        return MDCBuilder.create()
            .addToContext(MDCBuilder.ACTION, TMailAutocompleteImapPackage.CAPABILITY);
    }
}
