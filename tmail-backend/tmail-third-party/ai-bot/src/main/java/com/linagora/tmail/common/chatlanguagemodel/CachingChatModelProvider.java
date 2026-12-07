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
 * langchain4j 0.36 sets the user and the headers of a request on the model, not on the request, and builds an HTTP
 * client per model without allowing to share one: this provider builds one model per call identity and keeps the
 * recently used ones, so that a user calling the model repeatedly reuses its connections.
 *
 * <p>The per host request limit of each HTTP client only bounds the calls of one identity: all the models share a
 * {@link ModelCallLimiter} bounding the calls in flight on the node.</p>
 */
public class CachingChatModelProvider implements ChatModelProvider {
    private static final Duration EXPIRE_AFTER_ACCESS = Duration.ofMinutes(10);
    private static final int MAX_IDLE_DURATION_TIMEOUT_FACTOR = 3;

    private final LoadingCache<AiCall, StreamingChatLanguageModel> models;

    @Inject
    public CachingChatModelProvider(LlmConfig config, StreamChatLanguageModelFactory factory) {
        ModelCallLimiter limiter = new ModelCallLimiter(config.getMaxConcurrentCalls(), maxIdleDuration(config));
        this.models = CacheBuilder.newBuilder()
            .maximumSize(config.getModelCacheSize())
            .expireAfterAccess(EXPIRE_AFTER_ACCESS)
            .build(CacheLoader.from(call -> limiter.limit(factory.createChatLanguageModel(config, call))));
    }

    /**
     * The HTTP client fails a call in flight receiving no data for {@code timeout}: exceeding it guarantees that a sent
     * call timed out by the limiter no longer has a request in flight when its permit is returned, while a streamed
     * answer is not bounded as long as tokens keep coming.
     */
    private static Duration maxIdleDuration(LlmConfig config) {
        return config.getTimeout().multipliedBy(MAX_IDLE_DURATION_TIMEOUT_FACTOR);
    }

    @Override
    public StreamingChatLanguageModel forCall(AiCall call) {
        return models.getUnchecked(call);
    }
}
