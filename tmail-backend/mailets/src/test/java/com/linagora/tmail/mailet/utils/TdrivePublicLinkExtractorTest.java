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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadFailedException;
import com.linagora.tmail.mailet.utils.TdrivePublicLinkExtractor.PublicLink;

class TdrivePublicLinkExtractorTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final PublicLink LINK = new PublicLink(URI.create("https://alice.example.com/"), "Hf1RZvUBDDH8");

    private static JsonNode json(String value) throws Exception {
        return OBJECT_MAPPER.readTree(value);
    }

    private static String permission(String type, String rules) {
        return "{\"data\":{\"attributes\":{\"type\":\"" + type + "\",\"permissions\":" + rules + "}}}";
    }

    @Test
    void publicLinkShouldTargetTheStackOfTheDrive() {
        assertThat(TdrivePublicLinkExtractor.publicLink(URI.create("https://alice-drive.example.com/public?sharecode=Hf1RZvUBDDH8")))
            .contains(new PublicLink(URI.create("https://alice.example.com/"), "Hf1RZvUBDDH8"));
    }

    @Test
    void publicLinkShouldSupportJwtSharecodes() {
        String jwt = "eyJhbGciOiJIUzUxMiIsInR5cCI6IkpXVCJ9.eyJhdWQiOiJzaGFyZSJ9.a-b_c";

        assertThat(TdrivePublicLinkExtractor.publicLink(URI.create("https://alice-drive.example.com/public?sharecode=" + jwt)))
            .contains(new PublicLink(URI.create("https://alice.example.com/"), jwt));
    }

    @Test
    void archiveLinkShouldAcceptDotsInNames() throws Exception {
        assertThat(TdrivePublicLinkExtractor.archiveLink(LINK, json("{\"links\":{\"related\":\"/files/archive/9677fda14ab7ab7c/Q1...Q2%20%C3%A9t%C3%A9.zip\"}}")))
            .isEqualTo(URI.create("https://alice.example.com/files/archive/9677fda14ab7ab7c/Q1...Q2%20%C3%A9t%C3%A9.zip"));
    }

    @Test
    void publicLinkShouldKeepThePort() {
        assertThat(TdrivePublicLinkExtractor.publicLink(URI.create("https://bob-smith-drive.example.com:8443/public?x=1&sharecode=abc")))
            .contains(new PublicLink(URI.create("https://bob-smith.example.com:8443/"), "abc"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://alice-drive.example.com/files/downloads/token/report.pdf",
        "https://alice-drive.example.com/public",
        "https://alice-drive.example.com/public?code=abc",
        "https://alice-drive.example.com/public?sharecode=",
        "https://alice-drive.example.com/public?sharecode=a%2Fb",
        "https://alice-drive.example.com/public?sharecode=../x",
        "https://alice-drive.example.com/public?sharecode=a&sharecode=b",
        "https://alice-drive.example.com/public/x?sharecode=abc",
        "https://drive.example.com/public?sharecode=abc",
        "https://-drive.example.com/public?sharecode=abc",
        "https://alice.example.com/public?sharecode=abc",
        "https://alice-drive/public?sharecode=abc"
    })
    void publicLinkShouldIgnoreOtherUrls(String url) {
        assertThat(TdrivePublicLinkExtractor.publicLink(URI.create(url))).isEmpty();
    }

    @Test
    void sharedFileIdShouldReturnTheSharedFile() throws Exception {
        assertThat(TdrivePublicLinkExtractor.sharedFileId(json(permission("share",
            "{\"files\":{\"type\":\"io.cozy.files\",\"verbs\":[\"GET\"],\"values\":[\"0196eac1-e776\"]}}"))))
            .isEqualTo("0196eac1-e776");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[\"a\",\"b\"]}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[]}}",
        "{\"files\":{\"type\":\"io.cozy.contacts\",\"values\":[\"a\"]}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[\"a\"]},\"other\":{\"type\":\"io.cozy.files\",\"values\":[\"b\"]}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[\"../../settings\"]}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[\"a?b\"]}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":{\"a\":\"b\"}}}",
        "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[{\"a\":\"b\"}]}}",
        "{}"
    })
    void sharedFileIdShouldRejectUnexpectedPermissions(String rules) {
        assertThatThrownBy(() -> TdrivePublicLinkExtractor.sharedFileId(json(permission("share", rules))))
            .isInstanceOf(DownloadFailedException.class);
    }

    @Test
    void sharedFileIdShouldRejectNonSharePermissions() {
        assertThatThrownBy(() -> TdrivePublicLinkExtractor.sharedFileId(json(permission("app",
            "{\"files\":{\"type\":\"io.cozy.files\",\"values\":[\"a\"]}}"))))
            .isInstanceOf(DownloadFailedException.class);
    }

    @Test
    void archiveLinkShouldResolveOnTheStack() throws Exception {
        assertThat(TdrivePublicLinkExtractor.archiveLink(LINK, json("{\"links\":{\"related\":\"/files/archive/7390821089fb3274/ux-review.zip\"}}")))
            .isEqualTo(URI.create("https://alice.example.com/files/archive/7390821089fb3274/ux-review.zip"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "https://evil.com/files/archive/a.zip",
        "//evil.com/files/archive/a.zip",
        "/files/archive/../../settings",
        "/files/archive/%2e%2e/%2E%2E/settings",
        "/files/archive/a/My Folder.zip",
        "/files/archive/a/b%",
        "/files/download/abc",
        ""
    })
    void archiveLinkShouldRejectLinksOutsideOfTheArchives(String related) {
        assertThatThrownBy(() -> TdrivePublicLinkExtractor.archiveLink(LINK, json("{\"links\":{\"related\":\"" + related + "\"}}")))
            .isInstanceOf(DownloadFailedException.class);
    }
}
