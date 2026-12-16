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

package com.linagora.tmail.mailet;

import java.text.Normalizer;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.apache.commons.lang3.StringUtils;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.jmap.api.model.AccountId;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.linagora.tmail.james.jmap.contact.EmailAddressContact;
import com.linagora.tmail.james.jmap.contact.EmailAddressContactSearchEngine;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Flags, for each recipient, a display name that one of its contacts bears under another address, as the contact
 * autocompletion of Twake Mail tells: the contacts of its domain and its personal ones.
 *
 * <p>A contact bears the display name when its name holds every token of it, accents and case ignored.</p>
 *
 * <p>One autocompletion per recipient. The addresses that vouch for the sender are its From address, and the
 * authenticated user. When a contact of the domain of the recipient (an address of that domain) bears the display name, only the contacts of the domain are considered, and the From
 * address of an external mail no longer vouches: a personal contact, collected from a mail of the attacker, can not
 * vouch for it, and an external mail can not take the name of a user of the domain.</p>
 *
 * <p>A name unknown to the recipient is not flagged. Each recipient learns only about its own contacts.</p>
 */
public class ContactDisplayNameUsurpationDetector implements DisplayNameUsurpationDetector {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContactDisplayNameUsurpationDetector.class);
    // The contacts autocompleted for the longest token, before keeping the ones bearing the display name
    @VisibleForTesting
    static final int MAX_CANDIDATES = 256;

    private final EmailAddressContactSearchEngine contactSearchEngine;

    public ContactDisplayNameUsurpationDetector(EmailAddressContactSearchEngine contactSearchEngine) {
        this.contactSearchEngine = contactSearchEngine;
    }

    @Override
    public Publisher<MailAddress> suspiciousRecipients(Sender sender, Collection<MailAddress> recipients) {
        // A name of short words only (eg: "Li Wu") has no token: its words are looked for
        List<String> tokens = sender.displayNameTokens().isEmpty() ? sender.displayNameWords() : sender.displayNameTokens();
        List<String> lookalikes = tokens.stream()
            .map(Homoglyphs::asciiLookalike)
            .collect(ImmutableList.toImmutableList());
        // "Jоhn Doe", its "о" being cyrillic, displays as "John Doe": it is looked for as it is written, and as it displays
        ImmutableSet<ImmutableSet<String>> displayNames = ImmutableSet.of(normalizedTokens(tokens), normalizedTokens(lookalikes));
        String searched = tokens.stream()
            .max(Comparator.comparingInt(String::length))
            .orElseThrow();
        ImmutableSet<String> searches = ImmutableSet.of(searched, Homoglyphs.asciiLookalike(searched));
        return Flux.fromIterable(recipients)
            .filterWhen(recipient -> isSuspiciousTo(recipient, sender, displayNames, searches));
    }

    private Mono<Boolean> isSuspiciousTo(MailAddress recipient, Sender sender, ImmutableSet<ImmutableSet<String>> displayNames,
                                         ImmutableSet<String> searches) {
        return Mono.justOrEmpty(asUsername(recipient))
            .flatMapMany(user -> Flux.fromIterable(searches)
                .concatMap(searched -> Flux.from(contactSearchEngine.autoComplete(AccountId.fromUsername(user), searched, MAX_CANDIDATES))
                    .collect(ImmutableList.toImmutableList())))
            .collect(ImmutableList.toImmutableList())
            .flatMap(searchResults -> {
                List<EmailAddressContact> namesakes = searchResults.stream()
                    .flatMap(List::stream)
                    .filter(contact -> displayNames.stream().anyMatch(displayName -> bears(contact, displayName)))
                    .distinct()
                    .collect(ImmutableList.toImmutableList());
                if (namesakes.isEmpty()) {
                    // Candidates may have been left out: a namesake is not proven absent
                    return Mono.just(searchResults.stream().anyMatch(candidates -> candidates.size() >= MAX_CANDIDATES));
                }
                return Mono.just(!vouchedFor(sender, namesakes, domainContacts(recipient, namesakes)));
            })
            .defaultIfEmpty(false)
            .onErrorResume(e -> {
                // The contacts of the recipient are unknown: nothing tells the display name is the one of a contact
                LOGGER.warn("Failed searching the contacts of {} for suspicious display name", recipient.asString(), e);
                return Mono.just(false);
            });
    }

    // The contacts of the domain are its users: their address is in the domain of the recipient
    private static List<EmailAddressContact> domainContacts(MailAddress recipient, List<EmailAddressContact> namesakes) {
        return namesakes.stream()
            .filter(contact -> contact.fields().address().getDomain().equals(recipient.getDomain()))
            .collect(ImmutableList.toImmutableList());
    }

    private static boolean vouchedFor(Sender sender, List<EmailAddressContact> namesakes, List<EmailAddressContact> domainNamesakes) {
        ImmutableSet<String> vouchingAddresses = vouchingAddresses(sender, !domainNamesakes.isEmpty());
        List<EmailAddressContact> trusted = domainNamesakes.isEmpty() ? namesakes : domainNamesakes;
        return trusted.stream()
            .anyMatch(contact -> vouchingAddresses.contains(normalizeAddress(contact.fields().address())));
    }

    // The From address of an external mail does not vouch for a user of the domain of the recipient
    private static ImmutableSet<String> vouchingAddresses(Sender sender, boolean domainContact) {
        ImmutableSet.Builder<String> addresses = ImmutableSet.builder();
        if (!(domainContact && sender.origin() instanceof Origin.External)) {
            sender.from().map(ContactDisplayNameUsurpationDetector::normalizeAddress).ifPresent(addresses::add);
        }
        if (sender.origin() instanceof Origin.Authenticated authenticated) {
            addresses.add(authenticated.user().asString().toLowerCase(Locale.ROOT));
        }
        return addresses.build();
    }

    private static boolean bears(EmailAddressContact contact, ImmutableSet<String> displayName) {
        return normalizedTokens(new AbstractSuspiciousDisplayName.DisplayName(contact.fields().fullName()).words().toList())
            .containsAll(displayName);
    }

    private static ImmutableSet<String> normalizedTokens(List<String> tokens) {
        return tokens.stream()
            .map(token -> StringUtils.stripAccents(Normalizer.normalize(token, Normalizer.Form.NFC)).toLowerCase(Locale.ROOT))
            .collect(ImmutableSet.toImmutableSet());
    }

    private static String normalizeAddress(MailAddress address) {
        return address.asString().toLowerCase(Locale.ROOT);
    }

    private static Optional<Username> asUsername(MailAddress address) {
        try {
            return Optional.of(Username.fromMailAddress(address));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
