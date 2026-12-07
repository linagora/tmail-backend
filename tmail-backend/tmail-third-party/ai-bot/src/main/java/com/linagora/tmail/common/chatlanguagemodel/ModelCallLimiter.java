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
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.common.base.Preconditions;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;

/**
 * Bounds the model calls in flight across all the models it limits: each model has its own HTTP client, hence its own
 * per host request limit, so the limit of the node has to be shared by the models.
 *
 * <p>A call beyond the limit is queued, without blocking the caller, and is sent once a call in flight completes
 * or fails.</p>
 */
public class ModelCallLimiter {
    private final Semaphore availablePermits;
    private final Queue<Runnable> pendingCalls;

    public ModelCallLimiter(int maxConcurrentCalls) {
        Preconditions.checkArgument(maxConcurrentCalls > 0, "'maxConcurrentCalls' must be strictly positive");
        this.availablePermits = new Semaphore(maxConcurrentCalls);
        this.pendingCalls = new ConcurrentLinkedQueue<>();
    }

    public StreamingChatLanguageModel limit(StreamingChatLanguageModel model) {
        return new LimitedModel(model);
    }

    private void submit(Runnable call) {
        pendingCalls.add(call);
        drain();
    }

    private void release() {
        availablePermits.release();
        drain();
    }

    private void drain() {
        while (!pendingCalls.isEmpty() && availablePermits.tryAcquire()) {
            Optional.ofNullable(pendingCalls.poll())
                .ifPresentOrElse(Runnable::run, availablePermits::release);
        }
    }

    private class LimitedModel implements StreamingChatLanguageModel {
        private final StreamingChatLanguageModel delegate;

        LimitedModel(StreamingChatLanguageModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public void generate(List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
            submit(() -> send(messages, new ReleasingHandler(handler)));
        }

        private void send(List<ChatMessage> messages, ReleasingHandler handler) {
            try {
                delegate.generate(messages, handler);
            } catch (RuntimeException e) {
                handler.onError(e);
            }
        }
    }

    private class ReleasingHandler implements StreamingResponseHandler<AiMessage> {
        private final StreamingResponseHandler<AiMessage> delegate;
        private final AtomicBoolean released;

        ReleasingHandler(StreamingResponseHandler<AiMessage> delegate) {
            this.delegate = delegate;
            this.released = new AtomicBoolean(false);
        }

        @Override
        public void onNext(String token) {
            delegate.onNext(token);
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            try {
                delegate.onComplete(response);
            } finally {
                releaseOnce();
            }
        }

        @Override
        public void onError(Throwable error) {
            try {
                delegate.onError(error);
            } finally {
                releaseOnce();
            }
        }

        private void releaseOnce() {
            if (released.compareAndSet(false, true)) {
                release();
            }
        }
    }
}
