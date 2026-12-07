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
    default void upsertSaasAccountShouldStoreScribe() {
        SaaSAccount scribeAccount = new SaaSAccount(false, true, true);
        Mono.from(testee().upsertSaasAccount(BOB, scribeAccount)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(scribeAccount);
    }

    @Test
    default void upsertSaasAccountShouldDisableScribe() {
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, true))).block();
        Mono.from(testee().upsertSaasAccount(BOB, new SaaSAccount(false, true, false))).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block().scribe())
            .isFalse();
    }

    @Test
    default void upsertDomainSaasAccountShouldStoreScribe() {
        SaaSAccount scribeAccount = new SaaSAccount(false, true, true);
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, scribeAccount)).block();

        assertThat(Mono.from(testee().getSaaSAccount(DOMAIN_TLD)).block())
            .isEqualTo(scribeAccount);
    }

    @Test
    default void getSaaSAccountForUsernameShouldInheritDomainScribe() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, true))).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block().scribe())
            .isTrue();
    }

    @Test
    default void deleteDomainSaaSAccountShouldClearScribe() {
        Mono.from(testee().upsertSaasAccount(DOMAIN_TLD, new SaaSAccount(false, true, true))).block();
        Mono.from(testee().deleteSaaSAccount(DOMAIN_TLD)).block();

        assertThat(Mono.from(testee().getSaaSAccount(BOB)).block())
            .isEqualTo(SaaSAccount.DEFAULT);
    }
}
