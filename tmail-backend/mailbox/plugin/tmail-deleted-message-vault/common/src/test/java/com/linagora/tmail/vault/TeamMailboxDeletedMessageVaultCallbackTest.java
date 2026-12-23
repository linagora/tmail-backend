/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                  *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.vault;

import static org.apache.james.vault.DeletedMessageFixture.CONTENT;
import static org.apache.james.vault.DeletedMessageFixture.NOW;
import static org.apache.james.vault.search.Query.ALL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;

import org.apache.james.blob.memory.MemoryBlobStoreDAO;
import org.apache.james.core.Domain;
import org.apache.james.core.MaybeSender;
import org.apache.james.core.Username;
import org.apache.james.mailbox.inmemory.InMemoryId;
import org.apache.james.mailbox.inmemory.InMemoryMessageId;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.apache.james.user.api.UsersRepository;
import org.apache.james.vault.DeletedMessage;
import org.apache.james.vault.VaultConfiguration;
import org.apache.james.vault.memory.metadata.MemoryDeletedMessageMetadataVault;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.team.TeamMailbox;
import com.linagora.tmail.vault.blob.BucketNameGenerator;
import com.linagora.tmail.vault.blob.TmailBlobStoreDeletedMessageVault;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import scala.jdk.javaapi.OptionConverters;

class TeamMailboxDeletedMessageVaultCallbackTest {
    private static final Domain DOMAIN = Domain.of("domain.tld");
    private static final TeamMailbox SALES = teamMailbox("sales");
    private static final TeamMailbox SALES_EMEA = teamMailbox("sales-emea");
    private static final TeamMailbox MARKETING = teamMailbox("marketing");

    private static TeamMailbox teamMailbox(String name) {
        return OptionConverters.toJava(TeamMailbox.fromJava(DOMAIN, name)).orElseThrow();
    }

    private MemoryDeletedMessageMetadataVault metadataVault;
    private TmailBlobStoreDeletedMessageVault vault;
    private TeamMailboxDeletedMessageVaultCallback testee;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW.toInstant(), ZoneOffset.UTC);
        metadataVault = spy(new MemoryDeletedMessageMetadataVault());
        vault = new TmailBlobStoreDeletedMessageVault(new RecordingMetricFactory(), metadataVault, new MemoryBlobStoreDAO(),
            new BucketNameGenerator(clock), clock, VaultConfiguration.ENABLED_DEFAULT, mock(UsersRepository.class));
        testee = new TeamMailboxDeletedMessageVaultCallback(metadataVault);
    }

    @Test
    void renameShouldLeaveNothingUnderTheFormerAddress() {
        append(SALES, 1);
        append(SALES, 2);

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(SALES)).isEmpty();
        assertThat(Mono.from(vault.loadMimeMessage(SALES.self(), InMemoryMessageId.of(1))).blockOptional()).isEmpty();
    }

    @Test
    void renameShouldMoveTheEntriesUnderTheNewAddress() {
        append(SALES, 1);
        append(SALES, 2);

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(SALES_EMEA))
            .containsExactlyInAnyOrder(deletedMessage(SALES_EMEA.self(), 1), deletedMessage(SALES_EMEA.self(), 2));
        assertThat(Mono.from(vault.loadMimeMessage(SALES_EMEA.self(), InMemoryMessageId.of(1))).block())
            .hasBinaryContent(CONTENT);
    }

    @SuppressWarnings("deprecation")
    @Test
    void renameShouldMoveTheEntriesOfTheMonthlyBuckets() {
        Mono.from(vault.appendV1(deletedMessage(SALES.self(), 1), new ByteArrayInputStream(CONTENT))).block();

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(SALES)).isEmpty();
        assertThat(Mono.from(vault.loadMimeMessage(SALES_EMEA.self(), InMemoryMessageId.of(1))).block())
            .hasBinaryContent(CONTENT);
    }

    @Test
    void renameShouldNotMoveTheEntriesOfOtherTeamMailboxes() {
        append(MARKETING, 1);

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(MARKETING)).containsOnly(deletedMessage(MARKETING.self(), 1));
        assertThat(search(SALES_EMEA)).isEmpty();
    }

    @Test
    void renameShouldRemoveTheFormerEntryWhenTheNewAddressAlreadyHoldsTheMessage() {
        append(SALES, 1);
        append(SALES_EMEA, 1);

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(SALES)).isEmpty();
        assertThat(search(SALES_EMEA)).containsOnly(deletedMessage(SALES_EMEA.self(), 1));
    }

    @Test
    void renameShouldMoveTheOtherEntriesWhenOneFails() {
        append(SALES, 1);
        append(SALES, 2);
        doReturn(Mono.error(new RuntimeException("Simulated failure")))
            .when(metadataVault).retrieveStorageInformation(any(), eq(InMemoryMessageId.of(1)));

        Mono.from(testee.teamMailboxRenamed(SALES, SALES_EMEA)).block();

        assertThat(search(SALES)).containsOnly(deletedMessage(SALES.self(), 1));
        assertThat(search(SALES_EMEA)).containsOnly(deletedMessage(SALES_EMEA.self(), 2));
    }

    private void append(TeamMailbox teamMailbox, long messageId) {
        Mono.from(vault.append(deletedMessage(teamMailbox.self(), messageId), new ByteArrayInputStream(CONTENT))).block();
    }

    private List<DeletedMessage> search(TeamMailbox teamMailbox) {
        return Flux.from(vault.search(teamMailbox.self(), ALL)).collectList().block();
    }

    private DeletedMessage deletedMessage(Username owner, long messageId) {
        return DeletedMessage.builder()
            .messageId(InMemoryMessageId.of(messageId))
            .originMailboxes(InMemoryId.of(1))
            .user(owner)
            .deliveryDate(NOW)
            .deletionDate(NOW)
            .sender(MaybeSender.nullSender())
            .recipients()
            .hasAttachment(false)
            .size(CONTENT.length)
            .subject("subject")
            .build();
    }
}
