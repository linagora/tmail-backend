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

package com.linagora.tmail.mailet.tnef;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AttachmentNameTest {
    @Test
    void shouldGuessOfficeTypes() {
        assertThat(new AttachmentName("report.DOCX").guessContentType())
            .isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    @Test
    void shouldFallbackToOctetStreamForUnknownExtension() {
        assertThat(new AttachmentName("file.unknownext").guessContentType()).isEqualTo("application/octet-stream");
    }

    @Test
    void shouldFallbackToOctetStreamWithoutExtension() {
        assertThat(new AttachmentName("README").guessContentType()).isEqualTo("application/octet-stream");
    }
}
