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
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;

class ModelCallLimiterTest {
    private static final Duration MAX_IDLE_DURATION = Duration.ofSeconds(30);
    private static final Duration SHORT_MAX_IDLE_DURATION = Duration.ofMillis(200);
    private static final StreamingResponseHandler<AiMessage> IGNORING_HANDLER = new StreamingResponseHandler<>() {
        @Override
        public void onNext(String token) {
        }

        @Override
        public void onError(Throwable error) {
        }
    };

    static class PendingCallsModel implements StreamingChatLanguageModel {
        private final List<StreamingResponseHandler<AiMessage>> callsInFlight = new CopyOnWriteArrayList<>();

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

        void stream(int callIndex, String token) {
            callsInFlight.get(callIndex).onNext(token);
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
        limiter = new ModelCallLimiter(2, MAX_IDLE_DURATION);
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
        assertThatThrownBy(() -> new ModelCallLimiter(0, MAX_IDLE_DURATION))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectANonPositiveMaxIdleDuration() {
        assertThatThrownBy(() -> new ModelCallLimiter(2, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldFailAndReleaseACallThatNeverEnds() {
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, SHORT_MAX_IDLE_DURATION);
        RecordingHandler neverEndingCall = new RecordingHandler();

        shortLimiter.limit(firstModel).generate("1", neverEndingCall);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(neverEndingCall.errors()).singleElement().isInstanceOf(TimeoutException.class));
        shortLimiter.limit(secondModel).generate("2", IGNORING_HANDLER);
        awaitSentCalls(secondModel, 1);
    }

    @Test
    void shouldIgnoreTheCallbacksOfACallThatTimedOut() {
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, SHORT_MAX_IDLE_DURATION);
        RecordingHandler timedOutCall = new RecordingHandler();
        shortLimiter.limit(firstModel).generate("1", timedOutCall);
        await().atMost(Duration.ofSeconds(5)).until(() -> !timedOutCall.errors().isEmpty());

        firstModel.complete(0);
        shortLimiter.limit(secondModel).generate("2", IGNORING_HANDLER);
        shortLimiter.limit(secondModel).generate("3", IGNORING_HANDLER);

        awaitSentCalls(secondModel, 1);
        assertThat(timedOutCall.completions()).isZero();
        assertThat(timedOutCall.errors()).hasSize(1);
        assertThat(secondModel.sentCalls()).isEqualTo(1);
    }

    @Test
    void shouldNotSendNorReleaseForAQueuedCallThatTimedOut() {
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, SHORT_MAX_IDLE_DURATION);
        CountDownLatch queuedCallTimedOut = new CountDownLatch(1);
        RecordingHandler queuedCall = new RecordingHandler(queuedCallTimedOut::countDown);
        RecordingHandler callInFlight = new RecordingHandler(() -> awaitQuietly(queuedCallTimedOut));
        shortLimiter.limit(firstModel).generate("1", callInFlight);
        shortLimiter.limit(secondModel).generate("2", queuedCall);
        await().atMost(Duration.ofSeconds(10)).until(() -> !callInFlight.errors().isEmpty());

        shortLimiter.limit(firstModel).generate("3", IGNORING_HANDLER);
        shortLimiter.limit(firstModel).generate("4", IGNORING_HANDLER);

        awaitSentCalls(firstModel, 2);
        assertThat(queuedCall.errors()).singleElement().isInstanceOf(TimeoutException.class);
        assertThat(secondModel.sentCalls()).isZero();
        assertThat(firstModel.sentCalls()).isEqualTo(2);
    }

    @Test
    void shouldCountTheMaxIdleDurationOfASentCallFromItsSending() {
        Duration maxIdleDuration = Duration.ofSeconds(1);
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, maxIdleDuration);
        RecordingHandler longQueuedCall = new RecordingHandler();
        shortLimiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        shortLimiter.limit(secondModel).generate("2", longQueuedCall);
        await().pollDelay(maxIdleDuration.multipliedBy(6).dividedBy(10)).until(() -> true);

        firstModel.complete(0);

        assertThat(secondModel.sentCalls()).isEqualTo(1);
        await().during(maxIdleDuration.multipliedBy(6).dividedBy(10))
            .atMost(maxIdleDuration)
            .until(() -> longQueuedCall.errors().isEmpty());
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(longQueuedCall.errors()).singleElement().isInstanceOf(TimeoutException.class));
    }

    @Test
    void shouldNotTimeOutACallStreamingTokensBeyondTheMaxIdleDuration() {
        Duration maxIdleDuration = Duration.ofMillis(500);
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, maxIdleDuration);
        RecordingHandler streamingCall = new RecordingHandler();
        shortLimiter.limit(firstModel).generate("1", streamingCall);

        IntStream.range(0, 10).forEach(i -> {
            await().pollDelay(maxIdleDuration.dividedBy(5)).until(() -> true);
            firstModel.stream(0, "token");
        });
        firstModel.complete(0);

        assertThat(streamingCall.errors()).isEmpty();
        assertThat(streamingCall.completions()).isEqualTo(1);
    }

    @Test
    void shouldTimeOutAStreamingCallReceivingNoMoreTokens() {
        Duration maxIdleDuration = Duration.ofMillis(500);
        ModelCallLimiter shortLimiter = new ModelCallLimiter(1, maxIdleDuration);
        RecordingHandler stalledCall = new RecordingHandler();
        shortLimiter.limit(firstModel).generate("1", stalledCall);

        firstModel.stream(0, "token");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
            assertThat(stalledCall.errors()).singleElement().isInstanceOf(TimeoutException.class));
        shortLimiter.limit(secondModel).generate("2", IGNORING_HANDLER);
        awaitSentCalls(secondModel, 1);
    }

    private static void awaitSentCalls(PendingCallsModel model, int expectedSentCalls) {
        await().atMost(Duration.ofSeconds(5)).until(() -> model.sentCalls() == expectedSentCalls);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void shouldNotOverflowTheStackWhenManyQueuedCallsFailSynchronously() {
        AtomicInteger reportedErrors = new AtomicInteger();
        StreamingChatLanguageModel throwingModel = (messages, handler) -> {
            throw new IllegalStateException("cannot send");
        };
        limiter.limit(firstModel).generate("1", IGNORING_HANDLER);
        limiter.limit(firstModel).generate("2", IGNORING_HANDLER);
        int queuedCalls = 100_000;
        IntStream.range(0, queuedCalls)
            .forEach(i -> limiter.limit(throwingModel).generate("queued", countingErrors(reportedErrors)));

        firstModel.complete(0);
        limiter.limit(secondModel).generate("3", IGNORING_HANDLER);

        assertThat(reportedErrors.get()).isEqualTo(queuedCalls);
        assertThat(secondModel.sentCalls()).isEqualTo(1);
    }

    private static StreamingResponseHandler<AiMessage> countingErrors(AtomicInteger reportedErrors) {
        return new StreamingResponseHandler<>() {
            @Override
            public void onNext(String token) {
            }

            @Override
            public void onError(Throwable error) {
                reportedErrors.incrementAndGet();
            }
        };
    }

    static class RecordingHandler implements StreamingResponseHandler<AiMessage> {
        private final List<Throwable> errors = new CopyOnWriteArrayList<>();
        private final AtomicInteger completions = new AtomicInteger();
        private final Runnable onErrorAction;

        RecordingHandler() {
            this(() -> { });
        }

        RecordingHandler(Runnable onErrorAction) {
            this.onErrorAction = onErrorAction;
        }

        @Override
        public void onNext(String token) {
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            completions.incrementAndGet();
        }

        @Override
        public void onError(Throwable error) {
            errors.add(error);
            onErrorAction.run();
        }

        List<Throwable> errors() {
            return errors;
        }

        int completions() {
            return completions.get();
        }
    }
}
