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
 *******************************************************************/

package com.linagora.tmail.saas.rabbitmq.subscription;

import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_RECEIVED_PER_DAYS_UNLIMITED;
import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_RECEIVED_PER_HOURS_UNLIMITED;
import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_RECEIVED_PER_MINUTE_UNLIMITED;
import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_SENT_PER_DAYS_UNLIMITED;
import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_SENT_PER_HOURS_UNLIMITED;
import static com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition.MAILS_SENT_PER_MINUTE_UNLIMITED;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.james.backends.rabbitmq.RabbitMQExtension;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.core.quota.QuotaSizeLimit;
import org.apache.james.mailbox.exception.MailboxException;
import org.apache.james.mailbox.quota.MaxQuotaManager;
import org.apache.james.mailbox.quota.UserQuotaRootResolver;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.rate.limiter.api.RateLimitingRepository;
import com.linagora.tmail.rate.limiter.api.model.RateLimitingDefinition;
import com.linagora.tmail.saas.api.SaaSAccountRepository;
import com.linagora.tmail.saas.filter.SaaSRagEnabled;
import com.linagora.tmail.saas.filter.SaaSScribeEnabled;
import com.linagora.tmail.saas.model.SaaSAccount;

import reactor.core.publisher.Mono;
import reactor.rabbitmq.OutboundMessage;

public interface SaaSSubscriptionConsumerContract {
    Username ALICE = Username.of("alice@james.org");
    Username BOB = Username.of("bob@james.org");
    RateLimitingDefinition RATE_LIMITING_1 = RateLimitingDefinition.builder()
        .mailsSentPerMinute(10L)
        .mailsSentPerHours(100L)
        .mailsSentPerDays(1000L)
        .mailsReceivedPerMinute(20L)
        .mailsReceivedPerHours(200L)
        .mailsReceivedPerDays(2000L)
        .build();
    RateLimitingDefinition UNLIMITED = RateLimitingDefinition.builder()
        .mailsSentPerMinute(MAILS_SENT_PER_MINUTE_UNLIMITED)
        .mailsSentPerHours(MAILS_SENT_PER_HOURS_UNLIMITED)
        .mailsSentPerDays(MAILS_SENT_PER_DAYS_UNLIMITED)
        .mailsReceivedPerMinute(MAILS_RECEIVED_PER_MINUTE_UNLIMITED)
        .mailsReceivedPerHours(MAILS_RECEIVED_PER_HOURS_UNLIMITED)
        .mailsReceivedPerDays(MAILS_RECEIVED_PER_DAYS_UNLIMITED)
        .build();

    ConditionFactory await = Awaitility.with()
        .pollInterval(Duration.ofMillis(500))
        .and()
        .with()
        .pollDelay(Duration.ofMillis(500))
        .await()
        .atMost(10, TimeUnit.SECONDS);

    @RegisterExtension
    RabbitMQExtension rabbitMQExtension = RabbitMQExtension.singletonRabbitMQ()
        .isolationPolicy(RabbitMQExtension.IsolationPolicy.WEAK);

    SaaSSubscriptionConsumer testee();
    SaaSAccountRepository saasAccountRepository();
    MaxQuotaManager maxQuotaManager();
    UserQuotaRootResolver userQuotaRootResolver();
    RateLimitingRepository rateLimitingRepository();

    @AfterEach
    default void tearDown() {
        testee().close();
    }

    @Test
    default void shouldRegisterSaasAccountDetails() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": true,
                "features": {
                    "mail": {
                        "storageQuota": 123,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.isPaying()).isTrue();
            assertThat(saaSAccount.canUpgrade()).isTrue();
            assertThat(saaSAccount.features()).isEmpty();
        });
    }

    @Test
    default void shouldEnableScribeWhenAiFeatureAnnouncesIt() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "ai": {
                        "scribe": true
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block().features())
            .containsOnly(SaaSScribeEnabled.FEATURE));
    }

    @Test
    default void shouldEnableRagWhenAiFeatureAnnouncesIt() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "ai": {
                        "scribe": true,
                        "rag": true
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block().features())
            .containsOnly(SaaSScribeEnabled.FEATURE, SaaSRagEnabled.FEATURE));
    }

    @Test
    default void shouldStoreEveryEnabledAiFeature() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "ai": {
                        "scribe": true,
                        "summary": true,
                        "translation": false
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block().features())
            .containsOnly("ai.scribe", "ai.summary"));
    }

    @Test
    default void shouldDisableScribeWhenAiFeatureIsGone() {
        Mono.from(saasAccountRepository().upsertSaasAccount(ALICE, new SaaSAccount(false, true, Set.of(SaaSScribeEnabled.FEATURE)))).block();

        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": false,
                "canUpgrade": true,
                "features": {}
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount.isPaying()).isFalse();
            assertThat(saaSAccount.features()).isEmpty();
        });
    }

    @Test
    default void shouldHonorCanUpgradeFalseEvenWhenUserDoesNotExistInJamesYet() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": false,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 123,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.canUpgrade()).isFalse();
        });
    }

    @Test
    default void shouldSetStorageQuotaWhenUserHasNoPlanYet() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": true,
                "features": {
                    "mail": {
                        "storageQuota": 1234,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE)))
            .isEqualTo(Optional.of(QuotaSizeLimit.size(1234))));
    }

    @Test
    default void shouldSetRateLimitingWhenUserHasNoPlanYet() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": true,
                "features": {
                    "mail": {
                        "storageQuota": 1234,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            RateLimitingDefinition rateLimitingDefinition = Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block();
            assertThat(rateLimitingDefinition).isEqualTo(RATE_LIMITING_1);
        });
    }

    @Test
    default void shouldSupportSetUnlimitedStorageQuota() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": true,
                "features": {
                    "mail": {
                        "storageQuota": -1,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE)))
            .isEqualTo(Optional.of(QuotaSizeLimit.unlimited())));
    }

    @Test
    default void shouldSupportSetUnlimitedRateLimiting() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": true,
                "features": {
                    "mail": {
                        "storageQuota": 1000,
                        "mailsSentPerMinute": -1,
                        "mailsSentPerHour": -1,
                        "mailsSentPerDay": -1,
                        "mailsReceivedPerMinute": -1,
                        "mailsReceivedPerHour": -1,
                        "mailsReceivedPerDay": -1
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            RateLimitingDefinition rateLimitingDefinition = Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block();
            assertThat(rateLimitingDefinition).isEqualTo(UNLIMITED);
        });
    }

    @Test
    default void shouldUpdateCanUpgradeWhenNewSubscriptionUpdate() {
        Mono.from(saasAccountRepository().upsertSaasAccount(ALICE,
            new SaaSAccount(true, true))).block();

        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.canUpgrade()).isFalse();
        });
    }

    @Test
    default void shouldUpdateStorageQuotaWhenNewSubscriptionUpdate() throws MailboxException {
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(ALICE), QuotaSizeLimit.size(1234));

        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE)))
            .isEqualTo(Optional.of(QuotaSizeLimit.size(12334534))));
    }

    @Test
    default void shouldUpdateRateLimitingWhenNewSubscriptionUpdate() {
        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 1,
                        "mailsSentPerHour": 1,
                        "mailsSentPerDay": 1,
                        "mailsReceivedPerMinute": 2,
                        "mailsReceivedPerHour": 2,
                        "mailsReceivedPerDay": 2
                    }
                }
            }
            """, ALICE.asString()));

        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString()));

        await.untilAsserted(() -> {
            RateLimitingDefinition rateLimitingDefinition = Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block();
            assertThat(rateLimitingDefinition).isEqualTo(RATE_LIMITING_1);
        });
    }

    @Test
    default void shouldNotEffectOtherUserSubscription() throws MailboxException {
        Mono.from(saasAccountRepository().upsertSaasAccount(ALICE,
            new SaaSAccount(true, true))).block();
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(ALICE), QuotaSizeLimit.size(1234));

        // Update Bob subscription should not effect Alice subscription
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, BOB.asString());
        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.isPaying()).isTrue();
            assertThat(saaSAccount.canUpgrade()).isTrue();
            assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE)))
                .isEqualTo(Optional.of(QuotaSizeLimit.size(1234)));
        });
    }

    @Test
    default void shouldBeIdempotent() {
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 1234,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());

        publishAmqpSaaSSubscriptionMessage(validMessage);
        publishAmqpSaaSSubscriptionMessage(validMessage);

        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.canUpgrade()).isFalse();
            assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE)))
                .isEqualTo(Optional.of(QuotaSizeLimit.size(1234)));
            RateLimitingDefinition rateLimitingDefinition = Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block();
            assertThat(rateLimitingDefinition).isEqualTo(RATE_LIMITING_1);
        });
    }

    @Test
    default void invalidAmqpMessageShouldNotCrashConsumer() {
        String invalidMessage = "{ invalid json }";
        publishAmqpSaaSSubscriptionMessage(invalidMessage);

        // Publish a valid message after invalid one to ensure consumer is still alive
        String validMessage = String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString());
        publishAmqpSaaSSubscriptionMessage(validMessage);
        await.untilAsserted(() -> {
            SaaSAccount saaSAccount = Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block();
            assertThat(saaSAccount).isNotNull();
            assertThat(saaSAccount.canUpgrade()).isFalse();
        });
    }

    private void publishAmqpSaaSSubscriptionMessage(String message) {
        publish(SaaSSubscriptionRabbitMQConfiguration.TWP_SAAS_SUBSCRIPTION_ROUTING_KEY_DEFAULT, message);
    }

    private void publishOverrideRemoved(Username username) {
        publish(SaaSSubscriptionRabbitMQConfiguration.TWP_SAAS_SUBSCRIPTION_OVERRIDE_REMOVED_ROUTING_KEY_DEFAULT,
            String.format("""
                {
                    "twakeId": "alice",
                    "internalEmail": "%s",
                    "domain": "james.org"
                }
                """, username.asString()));
    }

    private void publish(String routingKey, String message) {
        rabbitMQExtension.getSender()
            .send(Mono.just(new OutboundMessage(
                SaaSSubscriptionRabbitMQConfiguration.TWP_SAAS_SUBSCRIPTION_EXCHANGE_DEFAULT,
                routingKey,
                message.getBytes(UTF_8))))
            .block();
    }

    @Test
    default void overrideRemovedShouldDropTheUserStorageQuotaAndRateLimits() throws MailboxException {
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(ALICE), QuotaSizeLimit.size(1234));
        Mono.from(rateLimitingRepository().setRateLimiting(ALICE, RATE_LIMITING_1)).block();

        publishOverrideRemoved(ALICE);

        await.untilAsserted(() -> {
            assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE))).isEmpty();
            assertThat(Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block())
                .isEqualTo(RateLimitingDefinition.EMPTY_RATE_LIMIT);
        });
    }

    @Test
    default void overrideRemovedShouldBringBackTheDomainSaaSAccount() {
        SaaSAccount domainAccount = new SaaSAccount(true, false, Set.of(SaaSRagEnabled.FEATURE));
        Mono.from(saasAccountRepository().upsertSaasAccount(Domain.of("james.org"), domainAccount)).block();
        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "ai": {
                        "scribe": true
                    }
                }
            }
            """, ALICE.asString()));
        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block())
            .isEqualTo(new SaaSAccount(false, true, Set.of(SaaSScribeEnabled.FEATURE))));

        publishOverrideRemoved(ALICE);

        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(ALICE)).block())
            .isEqualTo(domainAccount));
    }

    @Test
    default void overrideRemovedShouldKeepOtherUsersLimits() throws MailboxException {
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(BOB), QuotaSizeLimit.size(1234));
        Mono.from(rateLimitingRepository().setRateLimiting(BOB, RATE_LIMITING_1)).block();
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(ALICE), QuotaSizeLimit.size(1234));

        publishOverrideRemoved(ALICE);

        await.untilAsserted(() -> assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE))).isEmpty());
        assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(BOB)))
            .contains(QuotaSizeLimit.size(1234));
        assertThat(Mono.from(rateLimitingRepository().getRateLimiting(BOB)).block()).isEqualTo(RATE_LIMITING_1);
    }

    @Test
    default void redeliveredOverrideRemovedShouldChangeNothing() throws MailboxException {
        maxQuotaManager().setMaxStorage(userQuotaRootResolver().forUser(ALICE), QuotaSizeLimit.size(1234));

        publishOverrideRemoved(ALICE);
        publishOverrideRemoved(ALICE);
        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {}
            }
            """, BOB.asString()));

        await.untilAsserted(() -> assertThat(Mono.from(saasAccountRepository().getSaaSAccount(BOB)).block()).isNotNull());
        assertThat(maxQuotaManager().getMaxStorage(userQuotaRootResolver().forUser(ALICE))).isEmpty();
        assertThat(Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block())
            .isEqualTo(RateLimitingDefinition.EMPTY_RATE_LIMIT);
    }

    @Test
    default void shouldSetRecipientsSentRateLimiting() {
        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000,
                        "recipientsSentPerMinute": 30,
                        "recipientsSentPerHour": 300,
                        "recipientsSentPerDay": 3000
                    }
                }
            }
            """, ALICE.asString()));

        await.untilAsserted(() -> assertThat(Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block())
            .isEqualTo(RateLimitingDefinition.builder()
                .mailsSentPerMinute(10L)
                .mailsSentPerHours(100L)
                .mailsSentPerDays(1000L)
                .mailsReceivedPerMinute(20L)
                .mailsReceivedPerHours(200L)
                .mailsReceivedPerDays(2000L)
                .recipientsSentPerMinute(30L)
                .recipientsSentPerHours(300L)
                .recipientsSentPerDays(3000L)
                .build()));
    }

    @Test
    default void subscriptionUpdateWithoutRecipientsSentRateLimitingShouldPreserveThem() {
        Mono.from(rateLimitingRepository().setRateLimiting(ALICE, RateLimitingDefinition.builder()
            .mailsSentPerMinute(1L)
            .recipientsSentPerMinute(30L)
            .recipientsSentPerHours(300L)
            .recipientsSentPerDays(3000L)
            .build())).block();

        publishAmqpSaaSSubscriptionMessage(String.format("""
            {
                "internalEmail": "%s",
                "isPaying": true,
                "canUpgrade": false,
                "features": {
                    "mail": {
                        "storageQuota": 12334534,
                        "mailsSentPerMinute": 10,
                        "mailsSentPerHour": 100,
                        "mailsSentPerDay": 1000,
                        "mailsReceivedPerMinute": 20,
                        "mailsReceivedPerHour": 200,
                        "mailsReceivedPerDay": 2000
                    }
                }
            }
            """, ALICE.asString()));

        await.untilAsserted(() -> assertThat(Mono.from(rateLimitingRepository().getRateLimiting(ALICE)).block())
            .isEqualTo(RateLimitingDefinition.builder()
                .mailsSentPerMinute(10L)
                .mailsSentPerHours(100L)
                .mailsSentPerDays(1000L)
                .mailsReceivedPerMinute(20L)
                .mailsReceivedPerHours(200L)
                .mailsReceivedPerDays(2000L)
                .recipientsSentPerMinute(30L)
                .recipientsSentPerHours(300L)
                .recipientsSentPerDays(3000L)
                .build()));
    }
}
