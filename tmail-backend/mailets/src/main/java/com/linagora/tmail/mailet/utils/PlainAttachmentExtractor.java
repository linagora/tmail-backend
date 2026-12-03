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

import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;

import reactor.core.publisher.Mono;

/**
 * The URL is the file: it is downloaded as is.
 */
public record PlainAttachmentExtractor(CalendarAttachmentDownloader downloader) implements AttachmentExtractor {
    @Override
    public Mono<DownloadedFile> extract(URI uri, long maxSize) {
        return downloader.download(uri, maxSize);
    }
}
