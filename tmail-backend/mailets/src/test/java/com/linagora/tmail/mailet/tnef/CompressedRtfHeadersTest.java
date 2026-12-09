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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import org.apache.poi.hmef.HMEFMessage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CompressedRtfHeadersTest {
    private static byte[] tnefBytes;

    @BeforeAll
    static void loadFixture() throws IOException {
        try (InputStream inputStream = CompressedRtfHeadersTest.class.getClassLoader().getResourceAsStream("tnef/quick-winmail.dat")) {
            tnefBytes = inputStream.readAllBytes();
        }
    }

    @Test
    void declaredRtfSizeShouldAccountForTheRtfBodyOfTheFixture() throws Exception {
        int rtfBodyLength = new HMEFMessage(new ByteArrayInputStream(tnefBytes)).getBody().length();

        assertThat(new CompressedRtfHeaders(tnefBytes).declaredSize()).isEqualTo(rtfBodyLength);
    }
}
