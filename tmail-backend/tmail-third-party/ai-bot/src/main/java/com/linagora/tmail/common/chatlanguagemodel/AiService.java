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

package com.linagora.tmail.common.chatlanguagemodel;

/**
 * The kinds of model call that Mail makes, as the gateway in front of the models tells them apart:
 * the feature that makes the call, and whether a person's action started it.
 */
public enum AiService {
    CLASSIFIER("mail.classifier", Initiator.SYSTEM),
    SUGGESTION("mail.suggestion", Initiator.USER),
    SCRIBE("mail.scribe", Initiator.USER),
    BOT("mail.bot", Initiator.USER);

    public enum Initiator {
        USER("user"),
        SYSTEM("system");

        private final String value;

        Initiator(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }
    }

    private final String serviceDetail;
    private final Initiator initiator;

    AiService(String serviceDetail, Initiator initiator) {
        this.serviceDetail = serviceDetail;
        this.initiator = initiator;
    }

    public String serviceDetail() {
        return serviceDetail;
    }

    public Initiator initiator() {
        return initiator;
    }
}
