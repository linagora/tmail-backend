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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadFailedException;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.FileTooLargeException;

import reactor.core.Exceptions;

class HttpCalendarAttachmentDownloaderTest {
    private static final byte[] CONTENT = "%PDF-1.4 content".getBytes(StandardCharsets.UTF_8);
    private static final long MAX_SIZE = 1024;

    @RegisterExtension
    static WireMockExtension server = WireMockExtension.newInstance()
        .options(wireMockConfig().dynamicPort())
        .build();

    private final HttpCalendarAttachmentDownloader testee = new HttpCalendarAttachmentDownloader(Duration.ofSeconds(5), Duration.ofSeconds(2));

    private URI uri(String path) {
        return URI.create(server.baseUrl() + path);
    }

    private DownloadedFile download(String path, long maxSize) throws Exception {
        try {
            return testee.download(uri(path), maxSize).block();
        } catch (RuntimeException e) {
            throw (Exception) Exceptions.unwrap(e);
        }
    }

    @Test
    void shouldDownloadFile() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "application/pdf")
            .withHeader("Content-Disposition", "attachment; filename=\"report.pdf\"")
            .withBody(CONTENT)));

        DownloadedFile file = download("/file.pdf", MAX_SIZE);

        assertThat(file.content()).isEqualTo(CONTENT);
        assertThat(file.contentType()).contains("application/pdf");
        assertThat(file.contentDisposition()).contains("attachment; filename=\"report.pdf\"");
    }

    @Test
    void shouldDownloadFileOfExactlyMaxSize() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        assertThat(download("/file.pdf", CONTENT.length).content()).isEqualTo(CONTENT);
    }

    @Test
    void shouldRequestIdentityEncodingWithoutCredentials() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        download("/file.pdf", MAX_SIZE);

        server.verify(getRequestedFor(urlEqualTo("/file.pdf"))
            .withHeader("Accept-Encoding", equalTo("identity"))
            .withoutHeader("Authorization")
            .withoutHeader("Cookie"));
    }

    @Test
    void shouldSendBearerTokens() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        testee.download(CalendarAttachmentDownloader.Request.get(uri("/file.pdf")).withBearerToken("Hf1RZvUBDDH8"), MAX_SIZE).block();

        server.verify(getRequestedFor(urlEqualTo("/file.pdf"))
            .withHeader("Authorization", equalTo("Bearer Hf1RZvUBDDH8")));
    }

    @Test
    void shouldPostJsonBodies() throws Exception {
        server.stubFor(post("/files/archive").willReturn(aResponse().withStatus(200).withBody("{}")));

        DownloadedFile file = testee.download(CalendarAttachmentDownloader.Request.get(uri("/files/archive"))
            .withBearerToken("Hf1RZvUBDDH8")
            .withJsonBody("{\"a\":\"é\"}"), MAX_SIZE).block();

        assertThat(file.content()).isEqualTo("{}".getBytes(StandardCharsets.UTF_8));
        server.verify(postRequestedFor(urlEqualTo("/files/archive"))
            .withHeader("Authorization", equalTo("Bearer Hf1RZvUBDDH8"))
            .withHeader("Content-Type", equalTo("application/vnd.api+json"))
            .withRequestBody(equalTo("{\"a\":\"é\"}")));
    }

    @Test
    void shouldNotFollowRedirects() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(302).withHeader("Location", server.baseUrl() + "/other.pdf")));
        server.stubFor(get("/other.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(DownloadFailedException.class)
            .hasMessageContaining("302");
        server.verify(0, getRequestedFor(urlEqualTo("/other.pdf")));
    }

    @Test
    void shouldFailOnErrorStatus() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(404).withBody("not found")));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(DownloadFailedException.class)
            .hasMessageContaining("404");
    }

    @Test
    void shouldFailOnTooLargeContentLength() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        assertThatThrownBy(() -> download("/file.pdf", CONTENT.length - 1))
            .isInstanceOf(FileTooLargeException.class);
    }

    @Test
    void shouldFailOnTooLargeChunkedBody() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200)
            .withBody(new byte[100_000])
            .withChunkedDribbleDelay(5, 50)));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(FileTooLargeException.class);
    }

    @Test
    void shouldFailOnContentEncoding() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200)
            .withHeader("Content-Encoding", "gzip")
            .withBody(CONTENT)));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(DownloadFailedException.class)
            .hasMessageContaining("Content-Encoding");
    }

    @Test
    void shouldAcceptIdentityContentEncoding() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200)
            .withHeader("Content-Encoding", "identity")
            .withBody(CONTENT)));

        assertThat(download("/file.pdf", MAX_SIZE).content()).isEqualTo(CONTENT);
    }

    @Test
    void shouldTimeOutSlowDownloads() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200)
            .withBody(new byte[100])
            .withChunkedDribbleDelay(10, 5000)));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(TimeoutException.class);
    }

    @Test
    void shouldTimeOutSlowResponses() {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200)
            .withBody(CONTENT)
            .withFixedDelay(5000)));

        assertThatThrownBy(() -> download("/file.pdf", MAX_SIZE))
            .isInstanceOf(TimeoutException.class);
    }

    @Test
    void missingHeadersShouldBeEmpty() throws Exception {
        server.stubFor(get("/file.pdf").willReturn(aResponse().withStatus(200).withBody(CONTENT)));

        DownloadedFile file = download("/file.pdf", MAX_SIZE);

        assertThat(file.contentType()).isEqualTo(Optional.empty());
        assertThat(file.contentDisposition()).isEqualTo(Optional.empty());
    }
}
