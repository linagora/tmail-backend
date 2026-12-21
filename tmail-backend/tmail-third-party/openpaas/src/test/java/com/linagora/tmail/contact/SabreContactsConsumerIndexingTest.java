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

package com.linagora.tmail.contact;

import static com.linagora.tmail.contact.SabreContactMessage.MAX_INDEXED_ADDRESSES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.james.backends.rabbitmq.ReactorRabbitMQChannelPool;
import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.jmap.api.model.AccountId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.linagora.tmail.api.OpenPaasRestClient;
import com.linagora.tmail.james.jmap.contact.ContactFields;
import com.linagora.tmail.james.jmap.contact.EmailAddressContactSearchEngine;
import com.linagora.tmail.james.jmap.contact.InMemoryEmailAddressContactSearchEngine;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class SabreContactsConsumerIndexingTest {
    private static final AccountId ACCOUNT_ID = AccountId.fromString("bob@domain.tld");
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final String UID = "3ffe56cc";

    private EmailAddressContactSearchEngine searchEngine;
    private SabreContactsConsumer testee;

    @BeforeEach
    void setUp() {
        searchEngine = spy(new InMemoryEmailAddressContactSearchEngine());
        testee = new SabreContactsConsumer(mock(ReactorRabbitMQChannelPool.class), searchEngine, mock(OpenPaasRestClient.class));
    }

    @AfterEach
    void tearDown() {
        testee.close();
    }

    @Test
    void addShouldIndexAllTheAddressesOfACardAtTheLimit() {
        add(addresses(0, MAX_INDEXED_ADDRESSES));

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
    }

    @Test
    void addShouldOnlyIndexTheFirstAddressesOfACardAboveTheLimit() {
        add(addresses(0, 10_000));

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
        verify(searchEngine, times(MAX_INDEXED_ADDRESSES)).index(any(AccountId.class), any(ContactFields.class), anyString());
    }

    @Test
    void addShouldNotCountAnAddressListedSeveralTimes() {
        List<String> addresses = IntStream.range(0, MAX_INDEXED_ADDRESSES)
            .boxed()
            .flatMap(i -> List.of(address(i), address(i).toUpperCase()).stream())
            .toList();

        add(addresses);

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
    }

    @Test
    void updateShouldIndexTheFirstAddressesWhenTheCardExceedsTheLimit() {
        add(addresses(0, 2));

        update(addresses(0, 2), addresses(0, 10_000));

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
    }

    @Test
    void updateShouldRemoveTheDroppedAddressesWhenTheCardNoLongerExceedsTheLimit() {
        add(addresses(0, 10_000));

        update(addresses(0, 10_000), addresses(MAX_INDEXED_ADDRESSES - 1, MAX_INDEXED_ADDRESSES + 1));

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(MAX_INDEXED_ADDRESSES - 1, MAX_INDEXED_ADDRESSES + 1));
    }

    @Test
    void updateShouldRemoveTheAddressesIndexedBeyondTheLimit() {
        index(addresses(0, 1_000));

        update(addresses(0, 1_000), addresses(0, 1_000));

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
    }

    @Test
    void updateShouldRemoveTheAddressesIndexedBeyondTheLimitWithoutThePreviousCard() {
        index(addresses(0, 1_000));

        testee.handleUpdateContact(ACCOUNT_ID, message(addresses(0, 1), Optional.empty()).update()).block();

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, 1));
    }

    @Test
    void updateShouldNotWriteWhenTheAddressesOfACardAboveTheLimitDoNotChange() {
        add(addresses(0, 10_000));
        clearInvocations(searchEngine);

        update(addresses(0, 10_000), addresses(0, 10_000));

        verify(searchEngine, never()).index(any(AccountId.class), any(ContactFields.class), anyString());
        verify(searchEngine, never()).update(any(AccountId.class), any(ContactFields.class), anyString());
        verify(searchEngine, never()).delete(any(AccountId.class), any(MailAddress.class), anyString());
    }

    @Test
    void updateShouldNotIndexTwiceAnAddressWhenItsSpellingChanges() throws Exception {
        index(List.of("Alice@domain.tld"));

        testee.handleUpdateContact(ACCOUNT_ID, message(List.of("alice@domain.tld"), Optional.empty()).update()).block();

        verify(searchEngine).update(ACCOUNT_ID, ContactFields.of(new MailAddress("Alice@domain.tld"), "Name"), UID);
        assertThat(indexed()).containsExactly("Alice@domain.tld");
    }

    @Test
    void updateShouldNotRemoveAnUnchangedAddressWrittenInAnotherForm() {
        List<String> addresses = List.of("alice@xn--bcher-kva.example");
        SabreContactMessage message = message(addresses, Optional.of(addresses));

        assertThat(message.update().removedAddresses()).isEmpty();
    }

    @Test
    void deleteShouldRemoveAllTheAddressesOfACardIndexedBeyondTheLimit() {
        index(addresses(0, 1_000));

        testee.handleDeleteContact(ACCOUNT_ID, message(addresses(0, 1_000), Optional.empty()).deletion()).block();

        assertThat(indexed()).isEmpty();
    }

    @Test
    void updateShouldKeepAnAddressWrittenInItsComposedForm() {
        add(List.of("ren\u00e9@domain.tld"));

        update(List.of("rene\u0301@domain.tld"), List.of("ren\u00e9@domain.tld"));

        assertThat(indexed()).containsExactly("ren\u00e9@domain.tld");
    }

    @Test
    void updateShouldKeepAnAddressWrittenInItsDecomposedForm() {
        add(List.of("ren\u00e9@domain.tld"));

        update(List.of("ren\u00e9@domain.tld"), List.of("rene\u0301@domain.tld"));

        assertThat(indexed()).containsExactly("ren\u00e9@domain.tld");
        verify(searchEngine, never()).delete(any(AccountId.class), any(MailAddress.class), anyString());
    }

    @Test
    void updateShouldNotRemoveTheAddressesThatWereNotIndexed() {
        add(addresses(0, 10_000));

        update(addresses(0, 10_000), addresses(0, 1));

        assertThat(indexed()).containsExactlyElementsOf(addresses(0, 1));
        verify(searchEngine, atMost(MAX_INDEXED_ADDRESSES)).delete(any(AccountId.class), any(MailAddress.class), anyString());
    }

    @Test
    void deleteShouldNotRemoveTheAddressesThatWereNotIndexed() {
        add(addresses(0, 10_000));

        testee.handleDeleteContact(ACCOUNT_ID, message(addresses(0, 10_000), Optional.empty()).deletion()).block();

        assertThat(indexed()).isEmpty();
        verify(searchEngine, times(MAX_INDEXED_ADDRESSES)).delete(any(AccountId.class), any(MailAddress.class), anyString());
    }

    @Test
    void deleteShouldKeepTheAddressesOfAnotherCardWithTheSameUid() {
        index(addresses(0, 3));

        testee.handleDeleteContact(ACCOUNT_ID, message(addresses(2, 4), Optional.empty()).deletion()).block();

        assertThat(indexed()).containsExactlyInAnyOrderElementsOf(addresses(0, 2));
    }

    @Test
    void deleteShouldRemoveAnAddressIndexedWithAnotherSpelling() {
        index(List.of("Alice@domain.tld"));

        testee.handleDeleteContact(ACCOUNT_ID, message(List.of("alice@domain.tld"), Optional.empty()).deletion()).block();

        assertThat(indexed()).isEmpty();
    }

    @Test
    void deleteShouldIgnoreTheInvalidAddresses() {
        index(addresses(0, 1));

        testee.handleDeleteContact(ACCOUNT_ID, message(List.of("invalid", address(0)), Optional.empty()).deletion()).block();

        assertThat(indexed()).isEmpty();
    }

    @Test
    void addShouldOnlyIndexTheFirstAddressesOfADomainCardAboveTheLimit() {
        testee.handleAddDomainContact(DOMAIN, message(addresses(0, 10_000), Optional.empty()).addition()).block();

        assertThat(indexedInDomain()).containsExactlyInAnyOrderElementsOf(addresses(0, MAX_INDEXED_ADDRESSES));
    }

    @Test
    void updateShouldRemoveAllTheAddressesDroppedFromADomainCardOnly() {
        indexInDomain(addresses(0, 1_000));
        indexInDomain(List.of("other@domain.tld"));

        testee.handleUpdateDomainContact(DOMAIN, message(addresses(0, 200), Optional.of(addresses(0, 1_000))).update()).block();

        assertThat(indexedInDomain())
            .hasSize(201)
            .containsAll(addresses(0, 200))
            .contains("other@domain.tld");
    }

    @Test
    void deleteShouldRemoveAllTheAddressesOfADomainCardOnly() {
        indexInDomain(addresses(0, 1_000));
        indexInDomain(List.of("other@domain.tld"));

        testee.handleDeleteDomainContact(DOMAIN, message(addresses(0, 1_000), Optional.empty()).deletion()).block();

        assertThat(indexedInDomain()).containsExactly("other@domain.tld");
    }

    private void add(List<String> addresses) {
        testee.handleAddContact(ACCOUNT_ID, message(addresses, Optional.empty()).addition()).block();
    }

    private void update(List<String> previousAddresses, List<String> addresses) {
        testee.handleUpdateContact(ACCOUNT_ID, message(addresses, Optional.of(previousAddresses)).update()).block();
    }

    // Indexes the addresses without limit
    private void index(List<String> addresses) {
        Flux.fromIterable(addresses)
            .concatMap(address -> Mono.fromCallable(() -> ContactFields.of(new MailAddress(address), "Old Name")))
            .concatMap(fields -> searchEngine.index(ACCOUNT_ID, fields, UID))
            .blockLast();
    }

    private void indexInDomain(List<String> addresses) {
        Flux.fromIterable(addresses)
            .concatMap(address -> Mono.fromCallable(() -> ContactFields.of(new MailAddress(address), "Old Name")))
            .concatMap(fields -> searchEngine.index(DOMAIN, fields))
            .blockLast();
    }

    @Test
    void aNegativeMaximumOfIndexedAddressesShouldBeRefused() {
        assertThatThrownBy(() -> SabreContactMessage.maxIndexedAddresses(-1))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aMaximumOfZeroIndexedAddressesShouldBeKept() {
        assertThat(SabreContactMessage.maxIndexedAddresses(0)).isZero();
    }

    @Test
    void aPositiveMaximumOfIndexedAddressesShouldBeKept() {
        assertThat(SabreContactMessage.maxIndexedAddresses(10)).isEqualTo(10);
    }

    private List<String> indexed() {
        return Flux.from(searchEngine.list(ACCOUNT_ID, UID))
            .map(contact -> contact.fields().address().asString())
            .collectList()
            .block();
    }

    private List<String> indexedInDomain() {
        return Flux.from(searchEngine.list(DOMAIN))
            .map(contact -> contact.fields().address().asString())
            .collectList()
            .block();
    }

    private static List<String> addresses(int from, int to) {
        return IntStream.range(from, to)
            .mapToObj(SabreContactsConsumerIndexingTest::address)
            .toList();
    }

    private static String address(int i) {
        return "user" + i + "@domain.tld";
    }

    private static SabreContactMessage message(List<String> addresses, Optional<List<String>> previousAddresses) {
        Map<String, String> message = new HashMap<>();
        message.put("path", "addressbooks/67e26ebbecd9f300255a9f80/contacts/" + UID + ".vcf");
        message.put("owner", "principals/users/67e26ebbecd9f300255a9f80");
        message.put("carddata", card(addresses));
        previousAddresses.ifPresent(previous -> message.put("oldcarddata", card(previous)));
        return SabreContactMessage.parseAMQPMessage(new ObjectMapper().valueToTree(message).toString()).orElseThrow();
    }

    private static String card(List<String> addresses) {
        return addresses.stream()
            .map(address -> "EMAIL:" + address + "\r\n")
            .collect(Collectors.joining("", "BEGIN:VCARD\r\nVERSION:4.0\r\nUID:" + UID + "\r\nFN:Name\r\n", "END:VCARD\r\n"));
    }
}
