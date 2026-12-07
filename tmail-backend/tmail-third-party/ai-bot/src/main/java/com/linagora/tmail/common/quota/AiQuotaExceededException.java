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

package com.linagora.tmail.common.quota;

import dev.ai4j.openai4j.OpenAiHttpException;

/**
 * The AI gateway refused a model call because the user it is counted against used up a quota. It is an
 * {@link OpenAiHttpException}, like any other error answered by the gateway, so that callers not aware of quotas
 * keep handling it as before.
 */
public class AiQuotaExceededException extends OpenAiHttpException {
    public static final int TOO_MANY_REQUESTS = 429;

    private final QuotaRefusal refusal;

    public AiQuotaExceededException(QuotaRefusal refusal, String gatewayAnswer) {
        super(TOO_MANY_REQUESTS, gatewayAnswer);
        this.refusal = refusal;
    }

    public QuotaRefusal refusal() {
        return refusal;
    }
}
