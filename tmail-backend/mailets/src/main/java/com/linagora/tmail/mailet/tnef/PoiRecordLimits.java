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

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import org.apache.poi.hmef.CompressedRTF;
import org.apache.poi.hmef.attribute.MAPIAttribute;
import org.apache.poi.hmef.attribute.MAPIRtfAttribute;
import org.apache.poi.hmef.attribute.TNEFAttribute;

/**
 * Apache POI record limits are JVM-wide static settings: the TNEF and MAPI attribute limits are only ever raised
 * (highest maxTnefSize wins), the compressed RTF limits are only ever lowered (smallest maxRtfSize wins).
 */
public record PoiRecordLimits(int maxTnefSize, int maxRtfSize) {
    public void adjust() {
        synchronized (PoiRecordLimits.class) {
            raiseLimit(MAPIAttribute::getMaxRecordLength, MAPIAttribute::setMaxRecordLength);
            raiseLimit(TNEFAttribute::getMaxRecordLength, TNEFAttribute::setMaxRecordLength);
            lowerLimit(MAPIRtfAttribute::getMaxRecordLength, MAPIRtfAttribute::setMaxRecordLength);
            lowerLimit(CompressedRTF::getMaxRecordLength, CompressedRTF::setMaxRecordLength);
        }
    }

    private void raiseLimit(IntSupplier getter, IntConsumer setter) {
        if (getter.getAsInt() < maxTnefSize) {
            setter.accept(maxTnefSize);
        }
    }

    private void lowerLimit(IntSupplier getter, IntConsumer setter) {
        if (getter.getAsInt() > maxRtfSize) {
            setter.accept(maxRtfSize);
        }
    }
}
