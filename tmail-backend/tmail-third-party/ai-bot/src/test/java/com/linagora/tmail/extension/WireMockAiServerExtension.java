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

package com.linagora.tmail.extension;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.configureFor;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.LlmModel;
import com.linagora.tmail.scribe.ScribeConfiguration;
import org.apache.james.GuiceModuleTestExtension;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.google.common.collect.ImmutableMap;
import com.google.inject.AbstractModule;
import com.google.inject.Module;
import com.google.inject.Provides;
import com.google.inject.Singleton;
import com.linagora.tmail.rag.configuration.RagConfig;

public class WireMockAiServerExtension extends WireMockExtension implements GuiceModuleTestExtension {
    public static final String MODEL = "test-model";
    public static final String API_KEY = "fake-key";

    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final String RAG_INDEXER_ENDPOINT = "/indexer/partition/.*/file/.*";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public WireMockAiServerExtension(Builder builder) {
        super(builder);
    }

    public WireMockAiServerExtension() {
        this(WireMockExtension.extensionOptions()
            .options(wireMockConfig().dynamicPort()));
    }

    public URL getBaseUrl() {
        try {
            return URI.create(baseUrl()).toURL();
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * The chat model API as the gateway or OpenAI serve it: the base URL carries the {@code /v1} prefix.
     */
    public LlmConfig llmConfig(Duration timeout) {
        try {
            return new LlmConfig(API_KEY, new LlmModel(MODEL), URI.create(baseUrl() + "/v1").toURL(), timeout);
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public Module getModule() {
        return new AbstractModule() {
            @Provides
            @Singleton
            public LlmConfig llmConfig() {
                return WireMockAiServerExtension.this.llmConfig(LlmConfig.DEFAULT_TIMEOUT);
            }

            @Provides
            @Singleton
            public RagConfig ragConfig() {
                return new RagConfig("fake-token", true, Optional.of(getBaseUrl()), "{localPart}.twake.{domainName}");
            }

            @Provides
            @Singleton
            public ScribeConfiguration scribeConfiguration() {
                return new ScribeConfiguration("fake-token", Optional.of(getBaseUrl()), true);
            }
        };
    }

    @Override
    protected void onBeforeEach(WireMockRuntimeInfo wireMockRuntimeInfo) {
        super.onBeforeEach(wireMockRuntimeInfo);

        configureFor("localhost", this.getPort());
    }

    public void setChatCompletionResponse(int status, String resultBody) {
        stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(resultBody)));
    }

    /**
     * What the gateway answers to a chat completion whose user has used up a quota: the status 429, the seconds to wait in
     * {@code Retry-After}, and the window and the instant it resets, in the error and in its message.
     */
    public static ResponseDefinitionBuilder quotaRefusal(String window, String resetsAt, long retryAfterSeconds) {
        return aResponse()
            .withStatus(429)
            .withHeader("Retry-After", String.valueOf(retryAfterSeconds))
            .withHeader("Content-Type", "application/json")
            .withBody("""
                {"error":{"message":"AI usage limit reached: %1$s window. It resets at %2$s.","type":"ai_quota_exceeded","param":null,"code":"429","provider_specific_fields":{"window":"%1$s","resets_at":"%2$s"}}}"""
                .formatted(window, resetsAt));
    }

    public void setQuotaRefusalResponse(String window, String resetsAt, long retryAfterSeconds) {
        stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(quotaRefusal(window, resetsAt, retryAfterSeconds)));
    }

    /**
     * The answer the model streams: one event per token, then the finish reason, the usage and the end marker.
     * The keys of the events are always written in the same order, so that the bytes of the answer do not change from
     * a run to the other.
     */
    public static ResponseDefinitionBuilder streamingChatCompletion(String... tokens) {
        StringBuilder body = new StringBuilder();
        body.append(event(chunk(ImmutableMap.of("role", "assistant", "content", ""), null)));
        for (String token : tokens) {
            body.append(event(chunk(ImmutableMap.of("content", token), null)));
        }
        body.append(event(chunk(ImmutableMap.of(), "stop")));
        body.append(event(ImmutableMap.of(
            "id", "chatcmpl-test",
            "object", "chat.completion.chunk",
            "model", MODEL,
            "choices", new Object[0],
            "usage", ImmutableMap.of("prompt_tokens", 10, "completion_tokens", 5, "total_tokens", 15))));
        body.append("data: [DONE]\n\n");

        return aResponse()
            .withStatus(200)
            .withHeader("Content-Type", "text/event-stream")
            .withBody(body.toString());
    }

    public void setStreamingChatCompletionResponse(String... tokens) {
        stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(streamingChatCompletion(tokens)));
    }

    private static Map<String, Object> chunk(Map<String, Object> delta, String finishReason) {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finishReason);
        return ImmutableMap.of(
            "id", "chatcmpl-test",
            "object", "chat.completion.chunk",
            "model", MODEL,
            "choices", new Object[]{choice});
    }

    private static String event(Map<String, Object> data) {
        try {
            return "data: " + MAPPER.writeValueAsString(data) + "\n\n";
        } catch (JsonProcessingException e) {
            throw new RuntimeException(e);
        }
    }

    public void setRagIndexerPostResponse(int status, String resultBody) {
        stubFor(post(urlPathMatching(RAG_INDEXER_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(status)
                .withBody(resultBody)));
    }

    public void setRagIndexerPutResponse(int status, String resultBody) {
        stubFor(put(urlPathMatching(RAG_INDEXER_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(status)
                .withBody(resultBody)));
    }

    public void setRagIndexerDeleteResponse(int status, String resultBody) {
        stubFor(delete(urlPathMatching(RAG_INDEXER_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(status)
                .withBody(resultBody)));
    }
}
