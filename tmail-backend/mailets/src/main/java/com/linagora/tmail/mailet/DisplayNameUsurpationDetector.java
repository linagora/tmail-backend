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

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.reactivestreams.Publisher;

/**
 * Tells to which recipients the display name of a sender looks like the one of somebody else: the decision behind the
 * {@link AbstractSuspiciousDisplayName} matchers, so that the way it is taken can be switched.
 */
public interface DisplayNameUsurpationDetector {

    // Where the mail comes from, as its trusted attributes tell
    sealed interface Origin {
        record External() implements Origin {
        }

        record Authenticated(Username user) implements Origin {
        }

        record Internal() implements Origin {
        }
    }

    /**
     * @param displayNameTokens the display name of the From header, tokenized: punctuation, short tokens and stop words
     *                          left out. Empty when all its words are short (eg: "Li Wu").
     * @param displayNameWords the words of the display name, stop words left out. Never empty.
     * @param displayNameRawWords the words of the display name as they are written (eg: "O'Brien"), stop words left out:
     *                            the punctuation splits the display name words, but a name may be stored, and indexed,
     *                            as one word.
     * @param from the address of the From header, if valid
     */
    record Sender(List<String> displayNameTokens, List<String> displayNameWords, List<String> displayNameRawWords,
                  Optional<MailAddress> from, Origin origin) {
        public Optional<Username> fromUser() {
            return from.flatMap(address -> {
                try {
                    return Optional.of(Username.fromMailAddress(address));
                } catch (IllegalArgumentException e) {
                    return Optional.empty();
                }
            });
        }
    }

    /**
     * @return the recipients to whom the sender looks like somebody else
     */
    Publisher<MailAddress> suspiciousRecipients(Sender sender, Collection<MailAddress> recipients);
}
