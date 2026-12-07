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

package com.linagora.tmail.saas.api;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.saas.model.SaaSAccount;

import reactor.core.publisher.Mono;

public interface SaaSAccountRepositoryContract {

    SaaSAccount SAAS_ACCOUNT = new SaaSAccount(false, true);
    SaaSAccount SAAS_ACCOUNT_2 = new SaaSAccount(true, true);

    SaaSAccountRepository testee();

    Username BOB = Username.of("bob@domain.tld");
    Username ALICE = Username.of("alice@domain.tld");
    Domain DOMAIN_TLD = Domain.of("domain.tld");

    @Test
    default void unknownDomainShouldHaveNoMailDnsStatus() {
        assertThat(Mono.from(testee().getMailDnsConfigurationValidated(DOMAIN_TLD)).blockOptional()).isEmpty();
    }

    @Test
    default void mailDnsStatusShouldBeUpdatedIndependentlyOfSubscription() {
        Mono.from(testee().setMailDnsConfigurationValidated(DOMAIN_TLD, false)).block();
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();
        assertThat(Mono.from(testee().getMailDnsConfigurationValidated(DOMAIN_TLD)).block()).isFalse();
        Mono.from(testee().setMailDnsConfigurationValidated(DOMAIN_TLD, true)).block();
        assertThat(Mono.from(testee().getMailDnsConfigurationValidated(DOMAIN_TLD)).block()).isTrue();
        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block()).isEqualTo(SAAS_ACCOUNT);
        Mono.from(testee().setMailDnsConfigurationValidated(DOMAIN_TLD, false)).block();
        assertThat(Mono.from(testee().getMailDnsConfigurationValidated(DOMAIN_TLD)).block()).isFalse();
    }

    @Test
    default void upsertSaasAccountShouldSucceed() {
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT);
    }

    @Test
    default void getSaaSAccountShouldReturnDefaultValue() {
        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }

    @Test
    default void upsertSaasAccountShouldOverridePreviousPlan() {
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT)).block();
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT_2)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT_2);
    }

    @Test
    default void deleteSaaSAccountShouldSucceed() {
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT)).block();
        Mono.from(testee().deleteSaaSAccount(BOB)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }

    @Test
    default void setSaaSAccountAfterDeleteSaaSAccountShouldSucceed() {
        // This test simulates a scenario where the user record exists but has no saas account yet.
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT)).block();
        Mono.from(testee().deleteSaaSAccount(BOB)).block();

        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT_2)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT_2);
    }

    @Test
    default void deleteSaaSAccountShouldBeIdempotent() {
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT)).block();

        Mono.from(testee().deleteSaaSAccount(BOB)).block();
        Mono.from(testee().deleteSaaSAccount(BOB)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }

    @Test
    default void getSaaSAccountForDomainShouldReturnEmptyWhenNotSet() {
        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block()).isNull();
    }

    @Test
    default void upsertSaasAccountForDomainShouldSucceed() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block())
            .isEqualTo(SAAS_ACCOUNT);
    }

    @Test
    default void upsertSaasAccountForDomainShouldOverridePreviousValue() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT_2)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block())
            .isEqualTo(SAAS_ACCOUNT_2);
    }

    @Test
    default void deleteSaaSAccountForDomainShouldClearAccount() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();
        Mono.from(testee().deleteSaaSAccount(DOMAIN_TLD)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block()).isNull();
    }

    @Test
    default void deleteSaaSAccountForDomainShouldBeIdempotent() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();

        Mono.from(testee().deleteSaaSAccount(DOMAIN_TLD)).block();
        Mono.from(testee().deleteSaaSAccount(DOMAIN_TLD)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block()).isNull();
    }

    @Test
    default void getSaaSAccountForUsernameShouldFallbackToDomainWhenNoUserValue() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT);
    }

    @Test
    default void getSaaSAccountForUsernameShouldPreferUserValueOverDomain() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT_2)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT_2);
    }

    @Test
    default void getSaaSAccountForUsernameShouldFallbackToDomainAfterUserDelete() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, SAAS_ACCOUNT)).block();
        Mono.from(testee().upsertSaasAccount(BOB, SAAS_ACCOUNT_2)).block();
        Mono.from(testee().deleteSaaSAccount(BOB)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SAAS_ACCOUNT);
    }

    @Test
    default void getSaaSAccountForUsernameShouldReturnDefaultWhenNoUserNoDomain() {
        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }

    @Test
    default void upsertSaasAccountShouldStoreFeatures() {
        SaaSAccount account = new SaaSAccount(false, true, Set.of("ai.scribe", "any.feature"));
        Mono.from(testee().upsertSaasAccount(BOB, account)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(account);
    }

    @Test
    default void upsertSaasAccountShouldReplaceFeatures() {
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of("ai.scribe", "any.feature")))).block();
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of("other.feature")))).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block().features())
            .containsOnly("other.feature");
    }

    @Test
    default void upsertSaasAccountShouldRemoveAllFeatures() {
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of("ai.scribe")))).block();
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of()))).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(new SaaSAccount(false, true, Set.of()));
    }

    @Test
    default void upsertDomainSaasAccountShouldStoreFeatures() {
        SaaSAccount account = new SaaSAccount(false, true, Set.of("ai.scribe", "any.feature"));
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, account)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block())
            .isEqualTo(account);
    }

    @Test
    default void upsertDomainSaasAccountShouldReplaceFeatures() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, Set.of("ai.scribe", "any.feature")))).block();
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, Set.of("other.feature")))).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block().features())
            .containsOnly("other.feature");
    }

    @Test
    default void getSaaSAccountForUsernameShouldInheritDomainFeatures() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, Set.of("ai.scribe")))).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block().features())
            .containsOnly("ai.scribe");
    }

    @Test
    default void deleteSaaSAccountShouldClearFeatures() {
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, Set.of("ai.scribe")))).block();
        Mono.from(testee().deleteSaaSAccount(BOB)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }

    @Test
    default void deleteDomainSaaSAccountShouldClearFeatures() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, Set.of("ai.scribe")))).block();
        Mono.from(testee().deleteSaaSAccount(DOMAIN_TLD)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }
}
