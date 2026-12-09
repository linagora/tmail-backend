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

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.apache.poi.hmef.CompressedRTF;

/**
 * Compressed RTF headers found in the bytes of a TNEF part.
 */
record CompressedRtfHeaders(byte[] tnef) {
    // Compressed RTF header: compressed size, raw size, signature, CRC (little endian 32 bits integers)
    private static final int LZFU_SIGNATURE = 0x75465A4C;
    private static final int MELA_SIGNATURE = 0x414C454D;
    private static final int SIGNATURE_OFFSET = 8;
    private static final int HEADER_END_OFFSET = 8;

    /**
     * Upper bound of the memory Apache POI allocates to decompress the compressed RTF properties of a TNEF part, which
     * it does eagerly upon parsing. POI does not bound their number nor their total size: every compressed RTF header
     * found in the TNEF bytes is accounted for, as the bytes POI decompresses are always stored as is in the TNEF
     * stream ({@link TnefStructure} refused beforehand any value cut short, that POI would complete with
     * zeros). Headers declaring more than the POI per property limit are ignored, as POI refuses to decompress them.
     */
    long declaredSize() {
        ByteBuffer buffer = ByteBuffer.wrap(tnef).order(ByteOrder.LITTLE_ENDIAN);
        long total = 0;
        for (int signatureAt = SIGNATURE_OFFSET; signatureAt + Integer.BYTES <= tnef.length; signatureAt++) {
            total += declaredSizeAtPosition(buffer.position(signatureAt));
        }
        return total;
    }

    private static long declaredSizeAtPosition(ByteBuffer buffer) {
        int signatureAt = buffer.position();
        int signature = buffer.getInt(signatureAt);
        if (signature != LZFU_SIGNATURE && signature != MELA_SIGNATURE) {
            return 0;
        }
        long rawSize = Integer.toUnsignedLong(buffer.getInt(signatureAt - Integer.BYTES));
        if (rawSize > CompressedRTF.getMaxRecordLength()) {
            return 0;
        }
        if (signature == LZFU_SIGNATURE) {
            return rawSize;
        }
        // Uncompressed (MELA) content is copied as is, up to the declared compressed size
        long compressedSize = Integer.toUnsignedLong(buffer.getInt(signatureAt - SIGNATURE_OFFSET));
        return Math.min(compressedSize, Math.max(buffer.limit() - signatureAt - HEADER_END_OFFSET, 0));
    }
}
