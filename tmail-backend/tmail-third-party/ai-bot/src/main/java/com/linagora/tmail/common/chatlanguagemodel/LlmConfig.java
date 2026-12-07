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

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.james.util.DurationParser;

import com.google.common.base.Preconditions;

public class LlmConfig {
    public static String API_KEY_PARAMETER_NAME = "apiKey";
    public static String MODEL_PARAMETER_NAME = "model";
    public static String BASE_URL_PARAMETER_NAME = "baseURL";
    public static String TIMEOUT_PARAMETER_NAME = "timeout";
    public static String ALLOW_HTTP_BASE_URL_PARAMETER_NAME = "baseURL.allowHttp";
    public static String MAX_CONCURRENT_CALLS_PARAMETER_NAME = "maxConcurrentCalls";
    public static String MODEL_CACHE_SIZE_PARAMETER_NAME = "modelCacheSize";

    public static final LlmModel DEFAULT_LLM_MODEL =
        new LlmModel("gpt-4o-mini");
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    // The per host limit of the HTTP client of the model shared by all the calls before models were built per call identity
    public static final int DEFAULT_MAX_CONCURRENT_CALLS = 5;
    public static final int DEFAULT_MODEL_CACHE_SIZE = 1000;

    private final String apiKey;
    private final URL baseURL;
    private final LlmModel llmModel;
    private final Duration timeout;
    private final int maxConcurrentCalls;
    private final int modelCacheSize;

    public LlmConfig(String apiKey, LlmModel llmModel, URL baseURL, Duration timeout) {
        this(apiKey, llmModel, baseURL, timeout, DEFAULT_MAX_CONCURRENT_CALLS, DEFAULT_MODEL_CACHE_SIZE);
    }

    public LlmConfig(String apiKey, LlmModel llmModel, URL baseURL, Duration timeout, int maxConcurrentCalls, int modelCacheSize) {
        Preconditions.checkNotNull(apiKey);
        Preconditions.checkNotNull(llmModel);
        Preconditions.checkNotNull(baseURL);
        Preconditions.checkNotNull(timeout);
        Preconditions.checkArgument(maxConcurrentCalls > 0, "%s must be strictly positive", MAX_CONCURRENT_CALLS_PARAMETER_NAME);
        Preconditions.checkArgument(modelCacheSize > 0, "%s must be strictly positive", MODEL_CACHE_SIZE_PARAMETER_NAME);

        this.apiKey = apiKey;
        this.baseURL = baseURL;
        this.llmModel = llmModel;
        this.timeout = timeout;
        this.maxConcurrentCalls = maxConcurrentCalls;
        this.modelCacheSize = modelCacheSize;
    }

    public static LlmConfig from(Configuration configuration) throws IllegalArgumentException {
        String apiKeyParam = Optional.ofNullable(configuration.getString(API_KEY_PARAMETER_NAME, null))
            .orElseThrow(() ->  new IllegalArgumentException("No value for " + API_KEY_PARAMETER_NAME + " parameter was provided."));
        LlmModel llmModelParam = Optional.ofNullable(configuration.getString(MODEL_PARAMETER_NAME))
            .map(LlmModel::new)
            .orElse(DEFAULT_LLM_MODEL);
        // No default: a blank value used to send the mail of the users to a third party demo server, over HTTP
        String baseUrlParam = Optional.ofNullable(configuration.getString(BASE_URL_PARAMETER_NAME, null))
            .filter(baseUrlString -> !baseUrlString.isBlank())
            .orElseThrow(() ->  new IllegalArgumentException("No value for " + BASE_URL_PARAMETER_NAME + " parameter was provided."));
        URL baseURL = baseURLStringToURL(baseUrlParam.trim());
        boolean allowHttp = configuration.getBoolean(ALLOW_HTTP_BASE_URL_PARAMETER_NAME, false);
        Preconditions.checkArgument(baseURL.getProtocol().equals("https") || allowHttp,
            "%s must be an https URL: the mail of the users and the API key go to it. Set %s=true to accept http.",
            BASE_URL_PARAMETER_NAME, ALLOW_HTTP_BASE_URL_PARAMETER_NAME);

        Duration timeout = Optional.ofNullable(configuration.getString(TIMEOUT_PARAMETER_NAME, null))
            .map(value -> DurationParser.parse(value, ChronoUnit.SECONDS))
            .orElse(DEFAULT_TIMEOUT);
        int maxConcurrentCalls = configuration.getInt(MAX_CONCURRENT_CALLS_PARAMETER_NAME, DEFAULT_MAX_CONCURRENT_CALLS);
        int modelCacheSize = configuration.getInt(MODEL_CACHE_SIZE_PARAMETER_NAME, DEFAULT_MODEL_CACHE_SIZE);
        Preconditions.checkArgument(maxConcurrentCalls > 0, "%s must be strictly positive", MAX_CONCURRENT_CALLS_PARAMETER_NAME);
        Preconditions.checkArgument(modelCacheSize > 0, "%s must be strictly positive", MODEL_CACHE_SIZE_PARAMETER_NAME);

        try {
            return new LlmConfig(apiKeyParam, llmModelParam, baseURL, timeout, maxConcurrentCalls, modelCacheSize);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static URL baseURLStringToURL(String baseUrlString) {
        try {
            URL url = URI.create(baseUrlString).toURL();
            Preconditions.checkArgument(url.getProtocol().equals("https") || url.getProtocol().equals("http"),
                "Invalid LLM API base URL: http or https expected");
            return url;
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid LLM API base URL", e);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        LlmConfig that = (LlmConfig) o;
        return Objects.equals(apiKey, that.apiKey) &&
            Objects.equals(llmModel, that.llmModel) &&
            Objects.equals(Optional.ofNullable(baseURL).map(URL::toString),
                Optional.ofNullable(that.baseURL).map(URL::toString)) &&
            Objects.equals(timeout, that.timeout) &&
            maxConcurrentCalls == that.maxConcurrentCalls &&
            modelCacheSize == that.modelCacheSize;
    }

    @Override
    public int hashCode() {
        return Objects.hash(apiKey, llmModel,
            Optional.ofNullable(baseURL).map(URL::toString),
            timeout, maxConcurrentCalls, modelCacheSize);
    }

    public String getApiKey() {
        return apiKey;
    }

    public LlmModel getLlmModel() {
        return llmModel;
    }

    public URL getBaseURL() {
        return baseURL;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public int getMaxConcurrentCalls() {
        return maxConcurrentCalls;
    }

    public int getModelCacheSize() {
        return modelCacheSize;
    }
}
