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
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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

    public static AllowedDriveUrl parse(String value) {
        String pattern = value.trim();
        if (pattern.toLowerCase(Locale.US).contains(WILDCARD_PLACEHOLDER)) {
            throw invalid(pattern);
        }
        URI uri = parseUri(pattern.replace(WILDCARD, WILDCARD_PLACEHOLDER), pattern);
        boolean onlyOrigin = Optional.ofNullable(uri.getRawPath()).map(path -> path.isEmpty() || path.equals("/")).orElse(true)
            && uri.getRawQuery() == null
            && uri.getRawFragment() == null;
        if (!isHttpsWithHost(uri) || !onlyOrigin) {
            throw invalid(pattern);
        }
        String hostPattern = uri.getHost().replace(WILDCARD_PLACEHOLDER, WILDCARD);
        return new AllowedDriveUrl(compileHostPattern(hostPattern, pattern), effectivePort(uri), pattern);
    }

    private static URI parseUri(String value, String pattern) {
        try {
            return new URI(value);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid drive URL pattern: " + pattern, e);
        }
    }

    private static IllegalArgumentException invalid(String pattern) {
        return new IllegalArgumentException("Invalid drive URL pattern, expecting an HTTPS origin like https://%-drive.example.com: " + pattern);
    }

    private static Pattern compileHostPattern(String hostPattern, String pattern) {
        String[] labels = stripTrailingDot(hostPattern).split("\\.", -1);
        if (labels.length < 2 || isNumeric(labels[labels.length - 1])) {
            throw invalid(pattern);
        }
        // A wildcard needs a registrable domain to stay within: https://%.com is refused
        String firstLabel = compileLabel(labels[0], labels.length > 2, pattern);
        return Pattern.compile(Stream.concat(Stream.of(firstLabel), Arrays.stream(labels).skip(1).map(label -> compileLabel(label, false, pattern)))
            .collect(Collectors.joining("\\.")));
    }

    private static String compileLabel(String label, boolean wildcardAllowed, String pattern) {
        String lowerCaseLabel = label.toLowerCase(Locale.US);
        int wildcards = CharMatcher.is('%').countIn(lowerCaseLabel);
        if (wildcards == 0 && isValidDnsLabel(lowerCaseLabel)) {
            return Pattern.quote(lowerCaseLabel);
        }
        if (wildcards == 1 && wildcardAllowed) {
            String prefix = lowerCaseLabel.substring(0, lowerCaseLabel.indexOf('%'));
            String suffix = lowerCaseLabel.substring(lowerCaseLabel.indexOf('%') + 1);
            if (DNS_LABEL_CHARACTERS.matchesAllOf(prefix) && DNS_LABEL_CHARACTERS.matchesAllOf(suffix)
                && !prefix.startsWith("-") && !suffix.endsWith("-")) {
                return Pattern.quote(prefix) + WILDCARD_REGEX + Pattern.quote(suffix);
            }
        }
        throw invalid(pattern);
    }

    /**
     * @return the normalized URL (lowercase scheme and host, no trailing dot nor default port) when it is an HTTPS URL
     * on an origin matching this pattern: two spellings of a given URL are normalized to equal URIs
     */
    public Optional<URI> match(URI uri) {
        if (isHttpsWithHost(uri) && uri.getRawFragment() == null && effectivePort(uri) == port) {
            return normalizeHost(uri.getHost())
                .filter(host -> hostPattern.matcher(host).matches())
                .map(host -> normalize(uri, host));
        }
        return Optional.empty();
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
            String normalized = IDN.toASCII(stripTrailingDot(host), IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.US);
            String[] labels = normalized.split("\\.", -1);
            if (normalized.length() <= MAX_HOST_LENGTH
                && Arrays.stream(labels).allMatch(AllowedDriveUrl::isValidDnsLabel)
                && !isNumeric(labels[labels.length - 1])) {
                return Optional.of(normalized);
            }
            return Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String stripTrailingDot(String host) {
        if (host.endsWith(".")) {
            return host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static boolean isNumeric(String label) {
        return CharMatcher.inRange('0', '9').matchesAllOf(label);
    }

    private static boolean isValidDnsLabel(String label) {
        return !label.isEmpty()
            && label.length() <= MAX_LABEL_LENGTH
            && DNS_LABEL_CHARACTERS.matchesAllOf(label)
            && !label.startsWith("-")
            && !label.endsWith("-");
    }
}
