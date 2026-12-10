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

package com.linagora.tmail.quota;

import java.time.Duration;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;

import org.apache.james.events.Event;
import org.apache.james.events.EventListener;
import org.apache.james.events.Group;
import org.apache.james.mailbox.events.MailboxEvents.QuotaUsageUpdatedEvent;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Reports the size usage of a mailbox after it changes: James publishes a {@link QuotaUsageUpdatedEvent} for a message
 * added or expunged, and for a folder holding messages deleted. The first change starts a window, and only the freshest
 * usage received until its end is sent, so a burst of changes makes one report. A report that fails is only logged: the
 * next change of the mailbox, or the {@link MailUsageReportTask}, sends its usage again.
 */
public class MailUsageListener implements EventListener.ReactiveGroupEventListener {
    public static class MailUsageListenerGroup extends Group {

    }

    private static final Logger LOGGER = LoggerFactory.getLogger(MailUsageListener.class);
    private static final Group GROUP = new MailUsageListenerGroup();
    private static final int PUBLISH_CONCURRENCY = 16;
    private static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(10);

    private final MailUsageReporter reporter;
    private final MailUsageConfiguration configuration;
    private final Sinks.Many<QuotaUsageUpdatedEvent> changes = Sinks.many().unicast().onBackpressureBuffer();
    private final Scheduler scheduler = Schedulers.newSingle("mail-usage", true);
    private final Sinks.Empty<Void> flushed = Sinks.empty();
    private final Disposable reports;

    @Inject
    public MailUsageListener(MailUsageReporter reporter, MailUsageConfiguration configuration) {
        this.reporter = reporter;
        this.configuration = configuration;
        this.reports = changes.asFlux()
            .publishOn(scheduler)
            .groupBy(QuotaUsageUpdatedEvent::getQuotaRoot)
            .flatMap(this::freshest, Integer.MAX_VALUE)
            .flatMap(this::report, PUBLISH_CONCURRENCY)
            .doFinally(any -> flushed.tryEmitEmpty())
            .subscribe();
    }

    /** Ends the open windows at once, and reports their freshest usage. */
    @PreDestroy
    public void stop() {
        complete();
        flushed.asMono()
            .timeout(FLUSH_TIMEOUT)
            .onErrorResume(error -> {
                LOGGER.warn("Could not report all the pending mail usages before stopping", error);
                return Mono.empty();
            })
            .block();
        reports.dispose();
        scheduler.dispose();
    }

    @Override
    public Group getDefaultGroup() {
        return GROUP;
    }

    @Override
    public boolean isHandling(Event event) {
        return event instanceof QuotaUsageUpdatedEvent;
    }

    @Override
    public Publisher<Void> reactiveEvent(Event event) {
        if (event instanceof QuotaUsageUpdatedEvent quotaEvent && MailUsageReporter.isReported(quotaEvent.getQuotaRoot())) {
            return Mono.defer(() -> emit(quotaEvent));
        }
        return Mono.empty();
    }

    private Mono<Void> emit(QuotaUsageUpdatedEvent event) {
        return switch (tryEmit(event)) {
            case OK -> Mono.empty();
            // The event bus stops after this listener: no window is left to gather the last events
            case FAIL_TERMINATED, FAIL_CANCELLED -> reporter.report(event);
            case Sinks.EmitResult failure -> Mono.error(new Sinks.EmissionException(failure));
        };
    }

    // A sink refuses concurrent emissions
    private synchronized Sinks.EmitResult tryEmit(QuotaUsageUpdatedEvent event) {
        return changes.tryEmitNext(event);
    }

    private synchronized void complete() {
        changes.tryEmitComplete();
    }

    // The window ends on the thread emitting the changes: none can reach a group being closed, and be lost
    private Mono<QuotaUsageUpdatedEvent> freshest(Flux<QuotaUsageUpdatedEvent> changesOfAMailbox) {
        return changesOfAMailbox
            .takeUntilOther(Mono.delay(configuration.window(), scheduler))
            .reduce((current, next) -> next.getInstant().isBefore(current.getInstant()) ? current : next);
    }

    private Mono<Void> report(QuotaUsageUpdatedEvent event) {
        return reporter.report(event)
            .onErrorResume(error -> {
                LOGGER.warn("Could not report the mail usage of {}", event.getQuotaRoot().getValue(), error);
                return Mono.empty();
            });
    }
}
