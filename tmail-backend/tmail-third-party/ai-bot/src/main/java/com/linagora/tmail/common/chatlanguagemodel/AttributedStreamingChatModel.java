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

import java.util.List;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;

/**
 * A chat model, shared by all the users, that is told for whom and for which feature each call is made.
 */
public interface AttributedStreamingChatModel {
    /**
     * Starts the call and returns at once: the answer comes to the handler, token by token, then
     * {@link StreamingResponseHandler#onComplete} or {@link StreamingResponseHandler#onError}. A failure is always
     * reported to the handler, never thrown.
     */
    void generate(GatewayAttribution attribution, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler);
}
