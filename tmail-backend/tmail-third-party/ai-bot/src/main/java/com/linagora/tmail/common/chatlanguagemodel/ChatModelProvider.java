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

import dev.langchain4j.model.chat.StreamingChatLanguageModel;

/**
 * Gives the chat model to use for a given call: every request it sends names the user it is counted against,
 * and says which kind of call it is.
 */
@FunctionalInterface
public interface ChatModelProvider {
    static ChatModelProvider of(StreamingChatLanguageModel model) {
        return call -> model;
    }

    StreamingChatLanguageModel forCall(AiCall call);
}
