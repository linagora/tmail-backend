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

package com.linagora.tmail.redactionalhelper;

import java.io.IOException;
import java.util.Optional;

import org.apache.james.core.Username;

import dev.ai4j.openai4j.OpenAiHttpException;
import reactor.core.publisher.Mono;

public interface AIRedactionalHelper {
    /**
     * @param user the user the suggestion is made for: the model call is attributed to them
     */
    Mono<String> suggestContent(Username user, String userInput, Optional<String> mailContent) throws OpenAiHttpException, IOException;
}
