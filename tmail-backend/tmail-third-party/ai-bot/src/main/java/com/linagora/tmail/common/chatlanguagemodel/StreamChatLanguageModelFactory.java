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

import com.linagora.tmail.common.quota.GatewayRefusals;

import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;

public class StreamChatLanguageModelFactory {
    public StreamingChatLanguageModel createChatLanguageModel(LlmConfig config) {
        return GatewayRefusals.recognizingRefusals(baseBuilder(config).build());
    }

    public StreamingChatLanguageModel createChatLanguageModel(LlmConfig config, AiCall call) {
        return GatewayRefusals.recognizingRefusals(baseBuilder(config)
            .user(call.customerId())
            .customHeaders(call.headers())
            .build());
    }

    private OpenAiStreamingChatModel.OpenAiStreamingChatModelBuilder baseBuilder(LlmConfig config) {
        return OpenAiStreamingChatModel.builder()
            .apiKey(config.getApiKey())
            .modelName(config.getLlmModel().modelName())
            .baseUrl(config.getBaseURL().toString())
            .timeout(config.getTimeout());
    }
}
