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

package com.linagora.tmail.james.jmap.firebase;

import static com.linagora.tmail.james.jmap.model.FirebaseSubscription.EXPIRES_TIME_MAX_DAY;
import static com.linagora.tmail.james.jmap.model.FirebaseSubscription.MAX_ACTIVE_SUBSCRIPTIONS;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import org.reactivestreams.Publisher;

import com.linagora.tmail.james.jmap.model.FirebaseSubscription;
import com.linagora.tmail.james.jmap.model.FirebaseSubscriptionExpiredTime;
import com.linagora.tmail.james.jmap.model.FirebaseSubscriptionId;
import com.linagora.tmail.james.jmap.model.TooManyFirebaseSubscriptionsException;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.Option;

public class FirebaseSubscriptionHelper {
    public static boolean isInThePast(Option<FirebaseSubscriptionExpiredTime> expire, Clock clock) {
        return expire.map(value -> isInThePast(value, clock)).getOrElse(() -> false);
    }

    public static boolean isInThePast(FirebaseSubscriptionExpiredTime expire, Clock clock) {
        return expire.isBefore(ZonedDateTime.now(clock));
    }

    public static FirebaseSubscriptionExpiredTime evaluateExpiresTime(Optional<ZonedDateTime> inputTime, Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime maxExpiresTime = now.plusDays(EXPIRES_TIME_MAX_DAY());
        return FirebaseSubscriptionExpiredTime.apply(inputTime.filter(input -> input.isBefore(maxExpiresTime))
            .orElse(maxExpiresTime));
    }

    /**
     * Fails when the user has the maximum of active subscriptions. Deletes the expired ones when, with them, it is reached:
     * they are otherwise kept, as they can be extended.
     *
     * Best effort: subscriptions saved concurrently may slightly exceed the limit.
     */
    public static Mono<Void> makeRoomForSubscription(Publisher<FirebaseSubscription> presentSubscriptions, Clock clock,
                                                     Function<FirebaseSubscriptionId, Publisher<Void>> delete) {
        return Flux.from(presentSubscriptions)
            .collectList()
            .filter(subscriptions -> subscriptions.size() >= MAX_ACTIVE_SUBSCRIPTIONS())
            .flatMap(subscriptions -> {
                List<FirebaseSubscription> expired = subscriptions.stream()
                    .filter(subscription -> !isNotOutdatedSubscription(subscription, clock))
                    .toList();
                if (subscriptions.size() - expired.size() >= MAX_ACTIVE_SUBSCRIPTIONS()) {
                    return Mono.error(new TooManyFirebaseSubscriptionsException(MAX_ACTIVE_SUBSCRIPTIONS()));
                }
                return Flux.fromIterable(expired)
                    .concatMap(subscription -> delete.apply(subscription.id()))
                    .then();
            });
    }

    public static boolean isNotOutdatedSubscription(FirebaseSubscription subscription, Clock clock) {
        return subscription.expires().isAfter(ZonedDateTime.now(clock));
    }
}
