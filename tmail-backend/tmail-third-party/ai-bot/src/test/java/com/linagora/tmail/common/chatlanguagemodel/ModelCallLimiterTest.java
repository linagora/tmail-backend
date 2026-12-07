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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;

class ModelCallLimiterTest {
    private static final StreamingResponseHandler<AiMessage> IGNORING_HANDLER = new StreamingResponseHandler<>() {
        @Override
        public void onNext(String token) {
        }

        @Override
        public void onError(Throwable error) {
        }
    };

    static class PendingCallsModel implements StreamingChatLanguageModel {
        private final List<StreamingResponseHandler<AiMessage>> callsInFlight = new ArrayList<>();

        @Override
        public void generate(List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
            callsInFlight.add(handler);
        }

        int sentCalls() {
            return callsInFlight.size();
        }

        void complete(int callIndex) {
            callsInFlight.get(callIndex).onComplete(Response.from(AiMessage.from("ok")));
        }

        void fail(int callIndex) {
            callsInFlight.get(callIndex).onError(new RuntimeException("failure"));
        }
    }

    private ModelCallLimiter limiter;
    private PendingCallsModel firstModel;
    private PendingCallsModel secondModel;

    @BeforeEach
    void setUp() {
        limiter = new ModelCallLimiter(2);
        firstModel = new PendingCallsModel();
        secondModel = new PendingCallsModel();
    }

    @Test
    void shouldSendCallsWithinTheLimit() {
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);

        assertThat(firstModel.sentCalls()).isEqualTo(2);
    }

    @Test
    void shouldShareTheLimitAcrossModels() {
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("2", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("3", IGNORING_HANDLER);

        assertThat(firstModel.sentCalls() + secondModel.sentCalls()).isEqualTo(2);
    }

    @Test
    void shouldSendAQueuedCallWhenACallCompletes() {
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("3", IGNORING_HANDLER);

        firstModel.complete(0);

        assertThat(secondModel.sentCalls()).isEqualTo(1);
    }

    @Test
    void shouldSendAQueuedCallWhenACallFails() {
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("3", IGNORING_HANDLER);

        firstModel.fail(1);

        assertThat(secondModel.sentCalls()).isEqualTo(1);
    }

    @Test
    void shouldReleaseThePermitOnlyOnceWhenACallEndsTwice() {
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("3", IGNORING_HANDLER);
        limiter.limit(secondModel).generate("4", IGNORING_HANDLER);

        firstModel.complete(0);
        firstModel.fail(0);

        assertThat(secondModel.sentCalls()).isEqualTo(1);
    }

    @Test
    void shouldReportAndReleaseWhenSendingThrows() {
        AtomicReference<Throwable> reportedError = new AtomicReference<>();
        StreamingChatLanguageModel throwingModel = (messages, handler) -> {
            throw new IllegalStateException("cannot send");
        };

        limiter.limit(throwingModel).generate("1", new StreamingResponseHandler<>() {
            @Override
            public void onNext(String token) {
            }

            @Override
            public void onError(Throwable error) {
                reportedError.set(error);
            }
        });
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("3", IGNORING_HANDLER);

        assertThat(reportedError.get()).isInstanceOf(IllegalStateException.class);
        assertThat(firstModel.sentCalls()).isEqualTo(2);
    }

    @Test
    void shouldRejectANonPositiveLimit() {
        assertThatThrownBy(() -> new ModelCallLimiter(0))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
