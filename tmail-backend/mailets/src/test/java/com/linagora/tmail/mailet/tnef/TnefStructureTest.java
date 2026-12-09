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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.apache.poi.hmef.HMEFMessage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.mailet.UnwrapTnefTest.TnefBuilder;

class TnefStructureTest {
    private static final short MAPI_TYPE_SHORT = 0x0002;
    private static final short MAPI_TYPE_LONG = 0x0003;
    private static final short MAPI_TYPE_UNICODE_STRING = 0x001F;
    private static final int MAPI_MULTIVALUED_FLAG = 0x1000;

    private static byte[] tnefBytes;

    @BeforeAll
    static void loadFixture() throws IOException {
        try (InputStream inputStream = TnefStructureTest.class.getClassLoader().getResourceAsStream("tnef/quick-winmail.dat")) {
            tnefBytes = inputStream.readAllBytes();
        }
    }

    @Test
    void tnefWithAnAttributeCutShortShouldBeRefusedByTheStructureWalk() {
        byte[] tnef = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x223E9F78) // TNEF signature
            .putShort((short) 0x0001) // key
            .put((byte) 0x02) // attachment level
            .putShort((short) 0x800F) // attAttachData
            .putShort((short) 0x0006) // byte type
            .putInt(14 * 1024 * 1024) // length
            .put((byte) 'a')
            .array();

        assertThatThrownBy(() -> TnefStructure.walk(tnef))
            .hasMessage("Malformed TNEF part: TNEF attribute declares 14680064 bytes, only 1 left");
    }

    @Test
    void structureWalkShouldCountLikePoi() throws Exception {
        HMEFMessage fixture = new HMEFMessage(new ByteArrayInputStream(tnefBytes));

        TnefStructure structure = TnefStructure.walk(tnefBytes);

        assertThat(structure.attachments()).isEqualTo(fixture.getAttachments().size());
        assertThat(structure.elements()).isEqualTo(fixture.getMessageAttributes().size()
            + fixture.getMessageMAPIAttributes().size()
            + fixture.getAttachments().stream()
                .mapToLong(attachment -> attachment.getAttributes().size() + attachment.getMAPIAttributes().size())
                .sum());
    }

    @Test
    void structureWalkShouldFollowNamedMultiValuedAndPaddedPropertiesLikePoi() throws Exception {
        byte[] name = "Name\0".getBytes(StandardCharsets.UTF_16LE); // 10 bytes, padded to 12
        byte[] mapiProperties = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(3) // property count
            // named property, with a custom name, multi-valued short: 2 values padded to 4 bytes each
            .putShort((short) (MAPI_MULTIVALUED_FLAG | MAPI_TYPE_SHORT))
            .putShort((short) 0x8001)
            .put(new byte[16]) // guid
            .putInt(1) // custom name
            .putInt(name.length)
            .put(name)
            .put(new byte[2]) // padding
            .putInt(2) // value count
            .putShort((short) 1).put(new byte[2])
            .putShort((short) 2).put(new byte[2])
            // named property based on a standard one, single long
            .putShort(MAPI_TYPE_LONG)
            .putShort((short) 0x8002)
            .put(new byte[16]) // guid
            .putInt(0) // standard property
            .putInt(0x0E08)
            .putInt(42)
            // unicode string of 3 bytes, padded to 4
            .putShort(MAPI_TYPE_UNICODE_STRING)
            .putShort((short) 0x3001)
            .putInt(1) // value count
            .putInt(3)
            .put(new byte[] {'a', 0, 0}).put((byte) 0)
            .array();
        byte[] tnef = new TnefBuilder()
            .mapiProperties(Arrays.copyOf(mapiProperties, 104))
            .build();

        HMEFMessage parsed = new HMEFMessage(new ByteArrayInputStream(tnef));
        TnefStructure structure = TnefStructure.walk(tnef);

        assertThat(parsed.getMessageMAPIAttributes()).hasSize(4);
        assertThat(structure.elements()).isEqualTo(1 + 4);
        assertThat(structure.attachments()).isZero();
    }
}
