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
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.google.common.base.Preconditions;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.scheduler.Schedulers;

/**
 * Bounds the model calls in flight across all the models it limits: each model has its own HTTP client, hence its own
 * per host request limit, so the limit of the node has to be shared by the models.
 *
 * <p>A call beyond the limit is queued, without blocking the caller, and is sent once a call in flight completes
 * or fails.</p>
 *
 * <p>A call waiting in the queue for the maximum idle duration, or sent and receiving no token for the maximum idle
 * duration, fails with a {@link TimeoutException}: a stream closed without terminal callback can not hold a permit
 * forever, while a call streaming its answer can last as long as tokens keep coming. The maximum idle duration must
 * exceed the time the HTTP client waits for data, so that a permit is not returned while its request may still be in
 * flight. A callback received after the end of a call is ignored.</p>
 */
public class ModelCallLimiter {
    private enum CallState {
        QUEUED,
        SENT,
        ENDED
    }

    private final Semaphore availablePermits;
    private final Queue<LimitedCall> pendingCalls;
    private final AtomicInteger drainRequests;
    private final Duration maxIdleDuration;

    public ModelCallLimiter(int maxConcurrentCalls, Duration maxIdleDuration) {
        Preconditions.checkArgument(maxConcurrentCalls > 0, "'maxConcurrentCalls' must be strictly positive");
        Preconditions.checkArgument(maxIdleDuration.isPositive(), "'maxIdleDuration' must be strictly positive");
        this.availablePermits = new Semaphore(maxConcurrentCalls);
        this.pendingCalls = new ConcurrentLinkedQueue<>();
        this.drainRequests = new AtomicInteger();
        this.maxIdleDuration = maxIdleDuration;
    }

    public StreamingChatLanguageModel limit(StreamingChatLanguageModel model) {
        return (messages, handler) -> submit(new LimitedCall(model, messages, handler));
    }

    private void submit(LimitedCall call) {
        pendingCalls.add(call);
        call.startWatchdog();
        drain();
    }

    private void release() {
        availablePermits.release();
        drain();
    }

    /**
     * Not reentrant: a call ending while the queue is drained, for instance by failing synchronously, only requests
     * another pass of the active drain, so that the stack does not grow with the number of queued calls.
     */
    private void drain() {
        if (drainRequests.getAndIncrement() == 0) {
            drainWhileRequested();
        }
    }

    private void drainWhileRequested() {
        int handledRequests = 1;
        do {
            sendPendingCallsWithinLimit();
            handledRequests = drainRequests.addAndGet(-handledRequests);
        } while (handledRequests != 0);
    }

    private void sendPendingCallsWithinLimit() {
        while (!pendingCalls.isEmpty() && availablePermits.tryAcquire()) {
            Optional.ofNullable(pendingCalls.poll())
                .filter(LimitedCall::markSent)
                .ifPresentOrElse(LimitedCall::send, availablePermits::release);
        }
    }

    private class LimitedCall implements StreamingResponseHandler<AiMessage> {
        private final StreamingChatLanguageModel model;
        private final List<ChatMessage> messages;
        private final StreamingResponseHandler<AiMessage> handler;
        private final AtomicReference<CallState> state;
        private final Disposable.Swap watchdog;
        private final AtomicLong lastActivityNanos;

        LimitedCall(StreamingChatLanguageModel model, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
            this.model = model;
            this.messages = messages;
            this.handler = handler;
            this.state = new AtomicReference<>(CallState.QUEUED);
            this.watchdog = Disposables.swap();
            this.lastActivityNanos = new AtomicLong();
        }

        void startWatchdog() {
            recordActivity();
            scheduleWatchdog(maxIdleDuration);
        }

        private void recordActivity() {
            lastActivityNanos.set(System.nanoTime());
        }

        /**
         * The holder of the check is installed before the check is scheduled: a check running before its installation
         * installs its successor after its own holder, and a late installation can not replace that successor. A check
         * attached to a holder already replaced is disposed at once.
         */
        private void scheduleWatchdog(Duration delay) {
            Disposable.Swap scheduledCheck = Disposables.swap();
            watchdog.update(scheduledCheck);
            scheduledCheck.update(Schedulers.boundedElastic()
                .schedule(this::checkActivity, delay.toNanos(), TimeUnit.NANOSECONDS));
        }

        /**
         * A token only records the activity, the watchdog re-arms itself for the remaining idle time: a call does not
         * schedule a task per token.
         */
        private void checkActivity() {
            Duration remainingIdleDuration = maxIdleDuration.minusNanos(System.nanoTime() - lastActivityNanos.get());
            if (remainingIdleDuration.isPositive()) {
                scheduleWatchdog(remainingIdleDuration);
            } else {
                timeOut();
            }
        }

        boolean markSent() {
            return state.compareAndSet(CallState.QUEUED, CallState.SENT);
        }

        /**
         * Restarts the watchdog from the sending, then sends unless the call ended meanwhile: the request runs only
         * while its call holds the permit.
         */
        void send() {
            startWatchdog();
            if (state.get() != CallState.SENT) {
                return;
            }
            try {
                model.generate(messages, this);
            } catch (Throwable e) {
                onError(e);
            }
        }

        @Override
        public void onNext(String token) {
            if (state.get() != CallState.ENDED) {
                recordActivity();
                handler.onNext(token);
            }
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            end(() -> handler.onComplete(response));
        }

        @Override
        public void onError(Throwable error) {
            end(() -> handler.onError(error));
        }

        private void timeOut() {
            onError(new TimeoutException("The model call received nothing within " + maxIdleDuration));
        }

        private void end(Runnable notification) {
            CallState previousState = state.getAndSet(CallState.ENDED);
            if (previousState != CallState.ENDED) {
                watchdog.dispose();
                notifyThenRelease(notification, previousState);
            }
        }

        private void notifyThenRelease(Runnable notification, CallState previousState) {
            try {
                notification.run();
            } finally {
                if (previousState == CallState.SENT) {
                    release();
                } else {
                    pendingCalls.remove(this);
                }
            }
        }
    }
}
