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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AllowedDriveUrlTest {
    private static final AllowedDriveUrl USER_DRIVES = AllowedDriveUrl.parse("https://%-drive.example.com");

    private static boolean matches(AllowedDriveUrl allowedUrl, String url) {
        return allowedUrl.match(URI.create(url)).isPresent();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://alice-drive.example.com/public?sharecode=abc",
        "https://ALICE-Drive.Example.COM/files/downloads/token/report.pdf",
        "https://alice-drive.example.com./file.pdf",
        "https://alice-drive.example.com:443/file.pdf",
        "https://bob-smith-drive.example.com/file.pdf",
        "https://alice-drive.example.com"
    })
    void shouldMatchUserDrives(String url) {
        assertThat(matches(USER_DRIVES, url)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://alice-drive.example.com/file.pdf",
        "ftp://alice-drive.example.com/file.pdf",
        "https://-drive.example.com/file.pdf",
        "https://alice.evil-drive.example.com/file.pdf",
        "https://alice-drive.example.com.evil.com/file.pdf",
        "https://alice-drive.example.com:8443/file.pdf",
        "https://user@alice-drive.example.com/file.pdf",
        "https://alice-drive.example.com@evil.com/file.pdf",
        "https://alice-driveXexample.com/file.pdf",
        "https://alice_x-drive.example.com/file.pdf",
        "https://10.0.0.1/file.pdf",
        "https://[::1]/file.pdf",
        "https://example.com/file.pdf",
        "https:alice-drive.example.com/file.pdf",
        "//alice-drive.example.com/file.pdf"
    })
    void shouldRejectOtherUrls(String url) {
        assertThat(matches(USER_DRIVES, url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://drive.example.com/file.pdf",
        "https://drive.example.com:443/file.pdf"
    })
    void patternsWithoutWildcardShouldMatchTheirHost(String url) {
        assertThat(matches(AllowedDriveUrl.parse("https://drive.example.com"), url)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://sub.drive.example.com/file.pdf",
        "https://drive.example.com:8443/file.pdf"
    })
    void patternsWithoutWildcardShouldNotMatchOtherHosts(String url) {
        assertThat(matches(AllowedDriveUrl.parse("https://drive.example.com"), url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://drive.example.com:8443/file.pdf"
    })
    void patternsShouldSupportExplicitPorts(String url) {
        assertThat(matches(AllowedDriveUrl.parse("https://drive.example.com:8443/"), url)).isTrue();
    }

    @Test
    void wildcardsMayBeFollowedByHexadecimalCharacters() {
        assertThat(matches(AllowedDriveUrl.parse("https://%de-drive.example.com"), "https://alicede-drive.example.com/file.pdf")).isTrue();
    }

    @Test
    void matchShouldNormalizeUrls() {
        assertThat(USER_DRIVES.match(URI.create("HTTPS://ALICE-Drive.example.com.:443/Files/A%20b.pdf?x=Y")))
            .contains(URI.create("https://alice-drive.example.com/Files/A%20b.pdf?x=Y"));
    }

    @Test
    void matchShouldDropFragments() {
        assertThat(USER_DRIVES.match(URI.create("https://alice-drive.example.com/public?sharecode=yXeRHXAWS4PW#/")))
            .contains(URI.create("https://alice-drive.example.com/public?sharecode=yXeRHXAWS4PW"));
    }

    @Test
    void matchShouldKeepNonDefaultPorts() {
        assertThat(AllowedDriveUrl.parse("https://drive.example.com:8443").match(URI.create("https://drive.example.com:8443")))
            .contains(URI.create("https://drive.example.com:8443/"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "%-drive.example.com",
        "http://%-drive.example.com",
        "https://%-drive.example.com/files",
        "https://%-drive.example.com?token=a",
        "https://%-drive.example.com#a",
        "https://user@%-drive.example.com",
        "https://%%-drive.example.com",
        "https://%-%drive.example.com",
        "https://%",
        "https://%.%",
        "https://-%.example.com",
        "https://%-.example.com",
        "https://a..example.com",
        "https://dr_ive.example.com",
        "https://%.com",
        "https://192.168.1.5",
        "https://%.0.0.1",
        "https://drivewildcard0placeholder.example.com",
        "https://drive.%.com",
        "https://drive.example.%"
    })
    void shouldRejectInvalidPatterns(String pattern) {
        assertThatThrownBy(() -> AllowedDriveUrl.parse(pattern))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
