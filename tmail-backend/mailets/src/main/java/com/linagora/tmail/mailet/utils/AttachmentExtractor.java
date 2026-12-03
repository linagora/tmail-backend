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
 * Turns the URL of an <code>ATTACH</code> property, already validated against the allowed drive origins, into the
 * file it references.
 */
public interface AttachmentExtractor {
    /**
     * Downloads the file referenced by the URL, failing with a
     * {@link CalendarAttachmentDownloader.FileTooLargeException} when it exceeds maxSize bytes.
     */
    Mono<DownloadedFile> extract(URI uri, long maxSize);
}
