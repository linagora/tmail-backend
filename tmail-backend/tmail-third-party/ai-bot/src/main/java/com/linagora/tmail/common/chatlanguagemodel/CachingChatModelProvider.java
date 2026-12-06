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

import java.time.Duration;

import jakarta.inject.Inject;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;

import dev.langchain4j.model.chat.StreamingChatLanguageModel;

/**
 * langchain4j 0.36 sets the user and the headers of a request on the model, not on the request:
 * this provider builds one model per call identity and keeps the recently used ones, so that their
 * HTTP clients, and the connections they pool, are reused.
 */
public class CachingChatModelProvider implements ChatModelProvider {
    private static final long MAXIMUM_SIZE = 1000;
    private static final Duration EXPIRE_AFTER_ACCESS = Duration.ofMinutes(10);

    private final LoadingCache<AiCall, StreamingChatLanguageModel> models;

    @Inject
    public CachingChatModelProvider(LlmConfig config, StreamChatLanguageModelFactory factory) {
        this.models = CacheBuilder.newBuilder()
            .maximumSize(MAXIMUM_SIZE)
            .expireAfterAccess(EXPIRE_AFTER_ACCESS)
            .build(CacheLoader.from(call -> factory.createChatLanguageModel(config, call)));
    }

    @Override
    public StreamingChatLanguageModel forCall(AiCall call) {
        return models.getUnchecked(call);
    }
}
