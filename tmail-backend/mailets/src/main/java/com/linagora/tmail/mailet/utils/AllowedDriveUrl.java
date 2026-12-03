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

package com.linagora.tmail.mailet.utils;

import java.net.IDN;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.google.common.base.CharMatcher;

/**
 * An HTTPS origin files may be downloaded from, whose host may contain, in its leftmost DNS label only (and when
 * followed by at least two labels), a
 * <code>%</code> wildcard standing for a non-empty sequence of lowercase letters, digits and dashes (the user specific
 * part of the drive host, for instance <code>https://%-drive.example.com</code>). Same wildcard syntax as the JMAP
 * upload from URL <code>upload.from.url.allowed.sources</code>.
 *
 * <p>Only the scheme, host and port are configured: any path is accepted on a matching origin. URLs carrying user
 * information or a fragment, IP literals and hosts that are not valid DNS names are rejected.</p>
 */
public record AllowedDriveUrl(Pattern hostPattern, int port, String asString) {
    static final int DEFAULT_HTTPS_PORT = 443;
    private static final String HTTPS = "https";
    private static final String WILDCARD = "%";
    // Replaces the wildcard while parsing the pattern as an URI, '%' not being allowed in an URI host
    private static final String WILDCARD_PLACEHOLDER = "drivewildcard0placeholder";
    private static final String WILDCARD_REGEX = "[a-z0-9-]+";
    private static final int MAX_HOST_LENGTH = 253;
    private static final int MAX_LABEL_LENGTH = 63;
    private static final CharMatcher DNS_LABEL_CHARACTERS = CharMatcher.inRange('a', 'z')
        .or(CharMatcher.inRange('0', '9'))
        .or(CharMatcher.is('-'));
    private static final CharMatcher DIGITS = CharMatcher.inRange('0', '9');

    /**
     * A lowercase DNS label, or label pattern.
     */
    private record Label(String value) {
        static List<Label> split(String host) {
            return Arrays.stream(stripTrailingDot(host).toLowerCase(Locale.US).split("\\.", -1))
                .map(Label::new)
                .toList();
        }

        boolean isNumeric() {
            return DIGITS.matchesAllOf(value);
        }

        boolean isValidDnsLabel() {
            return !value.isEmpty()
                && value.length() <= MAX_LABEL_LENGTH
                && DNS_LABEL_CHARACTERS.matchesAllOf(value)
                && !value.startsWith("-")
                && !value.endsWith("-");
        }

        /**
         * @return the regular expression matching this label pattern, when valid
         */
        Optional<String> compile(boolean wildcardAllowed) {
            return switch (CharMatcher.is('%').countIn(value)) {
                case 0 -> Optional.of(this).filter(Label::isValidDnsLabel).map(label -> Pattern.quote(label.value));
                case 1 -> Optional.of(this).filter(any -> wildcardAllowed).flatMap(Label::compileWildcard);
                default -> Optional.empty();
            };
        }

        private Optional<String> compileWildcard() {
            String prefix = value.substring(0, value.indexOf('%'));
            String suffix = value.substring(value.indexOf('%') + 1);
            return Optional.of(Pattern.quote(prefix) + WILDCARD_REGEX + Pattern.quote(suffix))
                .filter(any -> isWildcardPrefix(prefix) && isWildcardSuffix(suffix));
        }

        private static boolean isWildcardPrefix(String prefix) {
            return DNS_LABEL_CHARACTERS.matchesAllOf(prefix) && !prefix.startsWith("-");
        }

        private static boolean isWildcardSuffix(String suffix) {
            return DNS_LABEL_CHARACTERS.matchesAllOf(suffix) && !suffix.endsWith("-");
        }
    }

    public static AllowedDriveUrl parse(String value) {
        String pattern = value.trim();
        return parseOrigin(pattern)
            .flatMap(origin -> compileHostPattern(origin)
                .map(hostPattern -> new AllowedDriveUrl(hostPattern, effectivePort(origin), pattern)))
            .orElseThrow(() -> new IllegalArgumentException(
                "Invalid drive URL pattern, expecting an HTTPS origin like https://%-drive.example.com: " + pattern));
    }

    private static Optional<URI> parseOrigin(String pattern) {
        if (pattern.toLowerCase(Locale.US).contains(WILDCARD_PLACEHOLDER)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new URI(pattern.replace(WILDCARD, WILDCARD_PLACEHOLDER)))
                .filter(AllowedDriveUrl::isHttpsOrigin);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private static boolean isHttpsOrigin(URI uri) {
        return isHttpsWithHost(uri)
            && Optional.ofNullable(uri.getRawPath()).map(path -> path.isEmpty() || path.equals("/")).orElse(true)
            && uri.getRawQuery() == null
            && uri.getRawFragment() == null;
    }

    private static Optional<Pattern> compileHostPattern(URI origin) {
        List<Label> labels = Label.split(origin.getHost().replace(WILDCARD_PLACEHOLDER, WILDCARD));
        if (labels.size() < 2 || labels.getLast().isNumeric()) {
            return Optional.empty();
        }
        // A wildcard needs a registrable domain to stay within: https://%.com is refused
        boolean wildcardAllowed = labels.size() > 2;
        List<Optional<String>> regexes = IntStream.range(0, labels.size())
            .mapToObj(index -> labels.get(index).compile(index == 0 && wildcardAllowed))
            .toList();
        if (regexes.stream().anyMatch(Optional::isEmpty)) {
            return Optional.empty();
        }
        return Optional.of(Pattern.compile(regexes.stream()
            .map(Optional::orElseThrow)
            .collect(Collectors.joining("\\."))));
    }

    /**
     * @return the normalized URL (lowercase scheme and host, no trailing dot nor default port) when it is an HTTPS URL
     * on an origin matching this pattern: two spellings of a given URL are normalized to equal URIs
     */
    public Optional<URI> match(URI uri) {
        return Optional.of(uri)
            .filter(this::isOnAllowedPort)
            .flatMap(any -> normalizeHost(uri.getHost()))
            .filter(host -> hostPattern.matcher(host).matches())
            .map(host -> normalize(uri, host));
    }

    private boolean isOnAllowedPort(URI uri) {
        return isHttpsWithHost(uri)
            && uri.getRawFragment() == null
            && effectivePort(uri) == port;
    }

    private static URI normalize(URI uri, String normalizedHost) {
        String port = effectivePort(uri) == DEFAULT_HTTPS_PORT ? "" : ":" + uri.getPort();
        String path = Optional.ofNullable(uri.getRawPath()).filter(rawPath -> !rawPath.isEmpty()).orElse("/");
        String query = Optional.ofNullable(uri.getRawQuery()).map(rawQuery -> "?" + rawQuery).orElse("");
        // Raw components of a parsed URI: valid as they are
        return URI.create(HTTPS + "://" + normalizedHost + port + path + query);
    }

    private static boolean isHttpsWithHost(URI uri) {
        return uri.isAbsolute()
            && !uri.isOpaque()
            && HTTPS.equalsIgnoreCase(uri.getScheme())
            && uri.getRawUserInfo() == null
            // Unset for registry based authorities, which the HTTP client refuses
            && uri.getHost() != null
            && uri.getPort() <= 65535;
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() < 0) {
            return DEFAULT_HTTPS_PORT;
        }
        return uri.getPort();
    }

    /**
     * ASCII lowercase form of the host, when made of valid DNS labels and not ending with a numeric label (IP literals
     * are thus rejected, top level domains being never numeric).
     */
    static Optional<String> normalizeHost(String host) {
        try {
            return Optional.of(IDN.toASCII(stripTrailingDot(host), IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.US))
                .filter(AllowedDriveUrl::isValidHost);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static boolean isValidHost(String host) {
        List<Label> labels = Label.split(host);
        return host.length() <= MAX_HOST_LENGTH
            && labels.stream().allMatch(Label::isValidDnsLabel)
            && !labels.getLast().isNumeric();
    }

    private static String stripTrailingDot(String host) {
        if (host.endsWith(".")) {
            return host.substring(0, host.length() - 1);
        }
        return host;
    }
}
