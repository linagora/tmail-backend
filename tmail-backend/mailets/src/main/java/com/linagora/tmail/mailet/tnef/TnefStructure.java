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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.Set;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSet;

/**
 * Walks a TNEF part the way Apache POI parses it, without allocating. POI allocates each TNEF attribute and each MAPI
 * value at its declared size before reading it, and keeps a MAPI value cut short by the end of its attribute,
 * completed with zeros: a few KB declaring large values would make it hold gigabytes. The walk refuses, as
 * malformed, any attribute or MAPI value declaring more bytes than what is left of its container, and anything
 * else POI would refuse. It also counts what POI does not bound: the attachments, and the objects it builds (TNEF
 * attributes and MAPI values).
 */
final class TnefStructure {
    private enum Level {
        MESSAGE,
        ATTACHMENT
    }

    /**
     * What declares its length in a TNEF part.
     */
    private record Element(String description) {
        static final Element ATTRIBUTE = new Element("TNEF attribute");
        static final Element PROPERTY_NAME = new Element("MAPI property name");
        static final Element VALUE = new Element("MAPI value");
    }

    private record Attribute(Level level, int id) {
        boolean isAttachmentRendering() {
            return id == TNEF_ID_ATTACH_RENDER_DATA;
        }

        boolean holdsMapiProperties() {
            return id == TNEF_ID_MAPI_PROPERTIES || id == TNEF_ID_ATTACHMENT;
        }
    }

    private record MapiType(int code) {
        boolean isNull() {
            return code == MAPI_TYPE_NULL;
        }

        boolean hasVariableLength() {
            return MAPI_VARIABLE_LENGTH_TYPES.contains(code);
        }
    }

    private static final int TNEF_SIGNATURE = 0x223E9F78;
    private static final int TNEF_LEVEL_MESSAGE = 0x01;
    private static final int TNEF_LEVEL_ATTACHMENT = 0x02;
    private static final int TNEF_ID_ATTACH_RENDER_DATA = 0x9002;
    private static final int TNEF_ID_MAPI_PROPERTIES = 0x9003;
    private static final int TNEF_ID_ATTACHMENT = 0x9005;
    private static final int TNEF_GUID_LENGTH = 16;
    private static final int MAPI_MULTIVALUED_FLAG = 0x1000;
    private static final int MAPI_FIRST_NAMED_PROPERTY_ID = 0x8000;
    private static final int MAPI_TYPE_NULL = 0x0001;
    // Fixed length MAPI types, as Apache POI reads them (org.apache.poi.hsmf.datatypes.Types)
    private static final Map<Integer, Integer> MAPI_FIXED_LENGTHS = ImmutableMap.<Integer, Integer>builder()
        .put(MAPI_TYPE_NULL, 0)
        .put(0x0002, 2) // short
        .put(0x0003, 4) // long
        .put(0x0004, 4) // float
        .put(0x0005, 8) // double
        .put(0x0006, 8) // currency
        .put(0x0007, 8) // application time
        .put(0x000A, 4) // error
        .put(0x000B, 2) // boolean
        .put(0x0014, 8) // long long
        .put(0x0040, 8) // time
        .put(0x0048, 16) // class id
        .build();
    // ASCII string, unicode string, binary, directory: a length precedes each value
    private static final Set<Integer> MAPI_VARIABLE_LENGTH_TYPES = ImmutableSet.of(0x001E, 0x001F, 0x0102, 0x000D);

    private final ByteBuffer buffer;
    private int attachments;
    private long elements;

    static TnefStructure walk(byte[] tnef) throws IOException {
        TnefStructure structure = new TnefStructure(ByteBuffer.wrap(tnef).order(ByteOrder.LITTLE_ENDIAN));
        structure.walkAttributes();
        return structure;
    }

    private TnefStructure(ByteBuffer buffer) {
        this.buffer = buffer;
    }

    int attachments() {
        return attachments;
    }

    long elements() {
        return elements;
    }

    private void walkAttributes() throws IOException {
        if (readInt(buffer) != TNEF_SIGNATURE) {
            throw malformed("TNEF signature not found");
        }
        skip(buffer, Short.BYTES); // key
        while (buffer.hasRemaining()) {
            int level = Byte.toUnsignedInt(buffer.get());
            switch (level) {
                case TNEF_LEVEL_MESSAGE -> walkAttribute(Level.MESSAGE);
                case TNEF_LEVEL_ATTACHMENT -> walkAttribute(Level.ATTACHMENT);
                case '\r', '\n' -> {
                    // skipped by POI
                }
                default -> throw malformed("unhandled TNEF level " + level);
            }
        }
    }

    private void walkAttribute(Level level) throws IOException {
        Attribute attribute = new Attribute(level, readUnsignedShort(buffer));
        skip(buffer, Short.BYTES); // type
        int length = readLength(buffer, Element.ATTRIBUTE);
        ByteBuffer data = buffer.slice(buffer.position(), length).order(ByteOrder.LITTLE_ENDIAN);
        skip(buffer, length);
        skip(buffer, Short.BYTES); // checksum
        elements++;
        if (startsAttachment(attribute)) {
            attachments++;
        }
        if (attribute.holdsMapiProperties()) {
            walkMapiProperties(data);
        }
    }

    /**
     * Like POI: a new attachment starts with each attachment rendering attribute, or with the first attachment attribute.
     */
    private boolean startsAttachment(Attribute attribute) {
        if (attribute.level() != Level.ATTACHMENT) {
            return false;
        }
        return attachments == 0 || attribute.isAttachmentRendering();
    }

    private void walkMapiProperties(ByteBuffer data) throws IOException {
        int count = readInt(data);
        for (int i = 0; i < count; i++) {
            walkMapiProperty(data);
        }
    }

    private void walkMapiProperty(ByteBuffer data) throws IOException {
        int typeAndFlag = readUnsignedShort(data);
        int id = readUnsignedShort(data);
        boolean multiValued = (typeAndFlag & MAPI_MULTIVALUED_FLAG) != 0;
        MapiType type = new MapiType(typeAndFlag & ~MAPI_MULTIVALUED_FLAG);
        if (id >= MAPI_FIRST_NAMED_PROPERTY_ID) {
            walkPropertyName(data);
        }
        int values = 1;
        if (multiValued || type.hasVariableLength()) {
            values = readInt(data);
        }
        if (type.isNull() && values > 1) {
            throw malformed("multi-valued null MAPI property");
        }
        for (int i = 0; i < values; i++) {
            walkMapiValue(data, type);
        }
    }

    private void walkPropertyName(ByteBuffer data) throws IOException {
        skip(data, TNEF_GUID_LENGTH);
        int kind = readInt(data);
        if (kind == 0) {
            skip(data, Integer.BYTES); // id of a standard property
        } else {
            skipPadded(data, readLength(data, Element.PROPERTY_NAME));
        }
    }

    private void walkMapiValue(ByteBuffer data, MapiType type) throws IOException {
        Integer fixedLength = MAPI_FIXED_LENGTHS.get(type.code());
        if (fixedLength != null) {
            skipPadded(data, fixedLength);
        } else if (type.hasVariableLength()) {
            skipPadded(data, readLength(data, Element.VALUE));
        } else {
            throw malformed("unknown MAPI type " + type.code());
        }
        elements++;
    }

    /**
     * A length that the remaining bytes of its container hold.
     */
    private static int readLength(ByteBuffer data, Element element) throws IOException {
        int length = readInt(data);
        if (length < 0 || length > data.remaining()) {
            throw malformed(element.description() + " declares " + Integer.toUnsignedString(length) + " bytes, only " + data.remaining() + " left");
        }
        return length;
    }

    private static int readInt(ByteBuffer data) throws IOException {
        require(data, Integer.BYTES);
        return data.getInt();
    }

    private static int readUnsignedShort(ByteBuffer data) throws IOException {
        require(data, Short.BYTES);
        return Short.toUnsignedInt(data.getShort());
    }

    // MAPI values and names are padded to 4 bytes
    private static void skipPadded(ByteBuffer data, int length) throws IOException {
        skip(data, length);
        skip(data, (Integer.BYTES - length % Integer.BYTES) % Integer.BYTES);
    }

    private static void skip(ByteBuffer data, int length) throws IOException {
        require(data, length);
        data.position(data.position() + length);
    }

    private static void require(ByteBuffer data, int length) throws IOException {
        if (data.remaining() < length) {
            throw malformed("truncated TNEF part");
        }
    }

    private static IOException malformed(String reason) {
        return new IOException("Malformed TNEF part: " + reason);
    }
}
