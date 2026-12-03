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

import java.net.URI;
import java.util.Optional;

import reactor.core.publisher.Mono;

public interface CalendarAttachmentDownloader {
    record DownloadedFile(byte[] content, Optional<String> contentType, Optional<String> contentDisposition) {
    }

    class DownloadFailedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public DownloadFailedException(String message) {
            super(message, null, false, false);
        }
    }

    class FileTooLargeException extends DownloadFailedException {
        private static final long serialVersionUID = 1L;

        public FileTooLargeException(long maxSize) {
            super("Remote file exceeds " + maxSize + " bytes");
        }
    }

    /**
     * An HTTP request: a GET, or a POST of a JSON body, optionally authenticated with a bearer token.
     */
    record Request(URI uri, Optional<String> bearerToken, Optional<String> jsonBody) {
        public static Request get(URI uri) {
            return new Request(uri, Optional.empty(), Optional.empty());
        }

        public Request withBearerToken(String token) {
            return new Request(uri, Optional.of(token), jsonBody);
        }

        public Request withJsonBody(String body) {
            return new Request(uri, bearerToken, Optional.of(body));
        }
    }

    /**
     * Downloads the response body, failing with a {@link FileTooLargeException} as soon as it exceeds maxSize bytes,
     * without buffering more. Cancelling the subscription aborts the download.
     */
    Mono<DownloadedFile> download(Request request, long maxSize);

    default Mono<DownloadedFile> download(URI uri, long maxSize) {
        return download(Request.get(uri), maxSize);
    }
}
