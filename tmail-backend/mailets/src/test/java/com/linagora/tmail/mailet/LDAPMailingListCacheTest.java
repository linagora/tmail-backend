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

package com.linagora.tmail.mailet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.james.core.MailAddress;
import org.junit.jupiter.api.Test;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.collect.ImmutableList;

class LDAPMailingListCacheTest {
    private static final String DN = "uid=bob,ou=people,dc=james,dc=org";

    @Test
    void anEntryReadMoreOftenThanItsDurationShouldStillExpire() {
        AtomicLong now = new AtomicLong();
        AtomicInteger lookups = new AtomicInteger();
        Ticker ticker = new Ticker() {
            @Override
            public long read() {
                return now.get();
            }
        };
        CacheLoader<String, List<MailAddress>> lookup = CacheLoader.from(dn -> {
            lookups.incrementAndGet();
            return ImmutableList.of();
        });
        LoadingCache<String, List<MailAddress>> cache = LDAPMailingList.userMailCache(10, Duration.ofHours(1), ticker, lookup);

        cache.getUnchecked(DN);
        now.addAndGet(Duration.ofMinutes(40).toNanos());
        cache.getUnchecked(DN);
        assertThat(lookups.get()).isEqualTo(1);

        now.addAndGet(Duration.ofMinutes(40).toNanos());
        cache.getUnchecked(DN);
        assertThat(lookups.get()).isEqualTo(2);
    }
}
