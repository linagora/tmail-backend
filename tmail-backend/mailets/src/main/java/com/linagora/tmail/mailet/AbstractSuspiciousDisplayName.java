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
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.mime4j.dom.address.AddressList;
import org.apache.james.mime4j.dom.address.Mailbox;
import org.apache.james.mime4j.field.address.LenientAddressParser;
import org.apache.mailet.AttributeName;
import org.apache.mailet.AttributeUtils;
import org.apache.mailet.Mail;
import org.apache.mailet.base.GenericMatcher;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Splitter;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.lang.UProperty;
import com.linagora.tmail.mailet.DisplayNameUsurpationDetector.Origin;
import com.linagora.tmail.mailet.DisplayNameUsurpationDetector.Sender;

import reactor.core.publisher.Flux;

/**
 * Matches the recipients to whom the display name of the From header looks like the one of somebody else, as a
 * {@link DisplayNameUsurpationDetector} tells.
 *
 * <p>The display name is tokenized: punctuation stripped, tokens shorter than 3 characters and stop words left out.
 * The stop words are given by the {@code stopWords} parameter of the condition, a comma separated list
 * (default: Mr, Mme, Mrs, Ms, Dr, M, Me, Prof).</p>
 *
 * <p>A display name of more than {@value #MAX_DISPLAY_NAME_LENGTH} characters or {@value #MAX_DISPLAY_NAME_WORDS} words
 * is suspicious to every recipient, without search.</p>
 *
 * <p>The origin of the mail is read from its trusted attributes: authenticated (SMTP AUTH, JMAP), internal (sent by a
 * mailet from an address of a local domain, relayed for an authorized network) or external. A mail sent by a mailet from
 * a remote address (eg: a mail from outside, forwarded) is external.</p>
 *
 * <p>Condition: {@code [<base>][?<parameter>=<value>[&...]]}, the base and the other parameters being the ones of the
 * detector.</p>
 */
public abstract class AbstractSuspiciousDisplayName extends GenericMatcher {
    private static final AttributeName SMTP_IS_AUTH_NETWORK = AttributeName.of("org.apache.james.SMTPIsAuthNetwork");
    private static final ImmutableSet<String> DEFAULT_STOP_WORDS =
        ImmutableSet.of("mr", "mme", "mrs", "ms", "dr", "m", "me", "prof");
    private static final Pattern PUNCTUATION = Pattern.compile("[()\\[\\]{}.,<>:;\"']");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^[()\\[\\]{}.,<>:;\"']+|[()\\[\\]{}.,<>:;\"']+$");
    // The bidirectional overrides display the letters in another order than written. Embeddings and isolates (eg:
    // around an arabic or hebrew name) do not reverse the letters: they are dropped as format characters
    private static final Pattern BIDI_OVERRIDES = Pattern.compile("[\\x{202D}\\x{202E}]");
    // Characters displaying as a space separate words: the white spaces (eg: non breaking), the hangul fillers, the
    // braille blank
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}\\x{115F}\\x{1160}\\x{3164}\\x{FFA0}\\x{2800}]+");

    // A display name beyond either is suspicious: it is no one's name, and searching it would be costly
    @VisibleForTesting
    static final int MAX_DISPLAY_NAME_LENGTH = 128;
    @VisibleForTesting
    static final int MAX_DISPLAY_NAME_WORDS = 16;

    private ImmutableSet<String> stopWords;
    private DisplayNameUsurpationDetector detector;

    /**
     * The condition of the matcher: {@code base?name=value&name=value}, each part optional
     */
    protected record MatcherCondition(Optional<String> base, String queryString) {
        static MatcherCondition parse(Optional<String> condition) {
            String trimmed = condition.map(String::trim).orElse("");
            int queryStart = trimmed.indexOf('?');
            boolean hasQuery = queryStart != -1;
            String base = (hasQuery ? trimmed.substring(0, queryStart) : trimmed).trim();
            String queryString = hasQuery ? trimmed.substring(queryStart + 1) : "";
            return new MatcherCondition(Optional.of(base).filter(value -> !value.isEmpty()), queryString);
        }

        Optional<String> parameter(String name) {
            String prefix = name.toLowerCase(Locale.ROOT) + "=";
            return Splitter.on('&').trimResults().omitEmptyStrings()
                .splitToStream(queryString)
                .filter(pair -> pair.toLowerCase(Locale.ROOT).startsWith(prefix))
                .findFirst()
                .map(pair -> pair.substring(prefix.length()).trim())
                .filter(value -> !value.isBlank());
        }
    }

    /**
     * A display name, as a mail client displays it
     */
    record DisplayName(String value) {
        // Displayed in another order than written: "\u202EeoD nhoJ" displays as "John Doe"
        boolean reordersItsText() {
            return BIDI_OVERRIDES.matcher(value).find();
        }

        boolean isOversized() {
            return value.length() > MAX_DISPLAY_NAME_LENGTH
                || words().count() > MAX_DISPLAY_NAME_WORDS;
        }

        /**
         * The words of the name, as a mail client displays them: punctuation and invisible characters left out
         */
        Stream<String> words() {
            return SPACES.splitAsStream(PUNCTUATION.matcher(visible()).replaceAll(" "))
                .filter(word -> !word.isEmpty());
        }

        /**
         * The words of the name as they are written, but for their leading and trailing punctuation (eg: "O'Brien" from
         * "(O'Brien)")
         */
        Stream<String> rawWords() {
            return SPACES.splitAsStream(visible())
                .map(word -> EDGE_PUNCTUATION.matcher(word).replaceAll(""))
                .filter(word -> !word.isEmpty());
        }

        // Characters displaying as nothing are dropped (the default ignorable code points of Unicode and the format
        // characters: zero width space, variation selectors, combining grapheme joiner, interlinear annotations...),
        // but the ones displaying as a space
        private String visible() {
            StringBuilder visible = new StringBuilder();
            value.codePoints()
                .filter(DisplayName::isVisible)
                .forEach(visible::appendCodePoint);
            return visible.toString();
        }

        private static boolean isVisible(int codePoint) {
            boolean displaysAsASpace = SPACES.matcher(Character.toString(codePoint)).matches();
            boolean displaysAsNothing = UCharacter.hasBinaryProperty(codePoint, UProperty.DEFAULT_IGNORABLE_CODE_POINT)
                || Character.getType(codePoint) == Character.FORMAT;
            return displaysAsASpace || !displaysAsNothing;
        }
    }

    @Override
    public void init() throws MessagingException {
        MatcherCondition condition = MatcherCondition.parse(Optional.ofNullable(getCondition()));

        stopWords = condition.parameter("stopWords")
            .map(csv -> Splitter.on(',').trimResults().omitEmptyStrings()
                .splitToStream(csv)
                .map(word -> word.toLowerCase(Locale.ROOT))
                .collect(ImmutableSet.toImmutableSet()))
            .orElse(DEFAULT_STOP_WORDS);
        detector = createDetector(condition);
    }

    protected abstract DisplayNameUsurpationDetector createDetector(MatcherCondition condition) throws MessagingException;

    @Override
    public Collection<MailAddress> match(Mail mail) throws MessagingException {
        return switch (extractFrom(mail)) {
            case From.None none -> ImmutableList.of();
            // Several From headers, or several addresses: which one a client displays is unknown
            case From.Ambiguous ambiguous -> mail.getRecipients();
            // A group, or text that is not an address: a client may display it as the name of the sender, the matcher
            // sees no display name (eg: "Jean Dupont": x@evil.com; or "Jean Dupont" x@evil.com)
            case From.NotAMailbox notAMailbox -> mail.getRecipients();
            case From.One one -> match(mail, one.mailbox());
        };
    }

    private Collection<MailAddress> match(Mail mail, Mailbox mailbox) {
        Optional<Mailbox> from = Optional.of(mailbox);
        Optional<DisplayName> displayName = from
            .map(Mailbox::getName)
            .filter(name -> name != null && !name.isBlank())
            .map(DisplayName::new);
        if (displayName.filter(name -> name.isOversized() || name.reordersItsText()).isPresent()) {
            return mail.getRecipients();
        }
        List<String> significantWords = displayName
            .map(this::significantWords)
            .orElse(ImmutableList.of());
        if (significantWords.isEmpty()) {
            return ImmutableList.of();
        }
        List<String> tokens = significantWords.stream()
            .filter(word -> word.codePointCount(0, word.length()) >= 3)
            .collect(ImmutableList.toImmutableList());
        List<String> rawWords = displayName.stream()
            .flatMap(DisplayName::rawWords)
            .filter(this::isSignificant)
            .collect(ImmutableList.toImmutableList());
        Optional<MailAddress> fromAddress = from.flatMap(AbstractSuspiciousDisplayName::asMailAddress);
        Sender sender = new Sender(tokens, significantWords, rawWords, fromAddress, origin(mail, fromAddress));
        return Flux.from(detector.suspiciousRecipients(sender, mail.getRecipients()))
            .collect(ImmutableList.toImmutableList())
            .block();
    }

    private sealed interface From {
        record None() implements From {
        }

        record One(Mailbox mailbox) implements From {
        }

        record Ambiguous() implements From {
        }

        record NotAMailbox() implements From {
        }
    }

    private From extractFrom(Mail mail) throws MessagingException {
        String[] fromHeaders = mail.getMessage().getHeader("From");
        if (fromHeaders == null || fromHeaders.length == 0) {
            return new From.None();
        }
        if (fromHeaders.length > 1) {
            return new From.Ambiguous();
        }
        AddressList addresses = LenientAddressParser.DEFAULT.parseAddressList(fromHeaders[0]);
        return switch (addresses.size()) {
            // A From header holding no address: no mailbox
            case 0 -> new From.NotAMailbox();
            case 1 -> switch (addresses.getFirst()) {
                case Mailbox mailbox when asMailAddress(mailbox).isPresent() -> new From.One(mailbox);
                default -> new From.NotAMailbox();
            };
            default -> new From.Ambiguous();
        };
    }

    private static Optional<MailAddress> asMailAddress(Mailbox mailbox) {
        try {
            return Optional.of(new MailAddress(mailbox.getAddress()));
        } catch (AddressException e) {
            return Optional.empty();
        }
    }

    private List<String> significantWords(DisplayName displayName) {
        return displayName.words()
            .filter(this::isSignificant)
            .collect(ImmutableList.toImmutableList());
    }

    private boolean isSignificant(String word) {
        return !stopWords.contains(word.toLowerCase(Locale.ROOT));
    }

    private Origin origin(Mail mail, Optional<MailAddress> from) {
        Optional<Username> authenticatedUser = Stream.of(Mail.SMTP_AUTH_USER, Mail.JMAP_AUTH_USER)
            .flatMap(name -> AttributeUtils.getValueAndCastFromMail(mail, name, String.class).stream())
            .flatMap(value -> parseUsername(value).stream())
            .findFirst();
        if (authenticatedUser.isPresent()) {
            return new Origin.Authenticated(authenticatedUser.get());
        }
        boolean authorizedNetwork = AttributeUtils.getValueAndCastFromMail(mail, SMTP_IS_AUTH_NETWORK, Boolean.class).orElse(false);
        if (authorizedNetwork || isSentByMailetFromALocalAddress(mail, from)) {
            return new Origin.Internal();
        }
        return new Origin.External();
    }

    // A mail sent by a mailet from a remote address is a mail from outside, forwarded or redirected: its From address
    // was never checked
    private boolean isSentByMailetFromALocalAddress(Mail mail, Optional<MailAddress> from) {
        boolean sentByMailet = mail.getAttribute(Mail.SENT_BY_MAILET_ATTRIBUTE.getName()).isPresent();
        boolean localFrom = from.map(MailAddress::getDomain)
            .filter(getMailetContext()::isLocalServer)
            .isPresent();
        return sentByMailet && localFrom;
    }

    private static Optional<Username> parseUsername(String value) {
        try {
            return Optional.of(Username.of(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
