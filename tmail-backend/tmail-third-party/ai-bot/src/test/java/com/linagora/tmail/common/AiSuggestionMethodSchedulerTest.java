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

package com.linagora.tmail.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.james.core.Username;
import org.apache.james.mailbox.MailboxSession;
import org.apache.james.mailbox.MailboxSessionUtil;
import org.apache.james.mailbox.MessageIdManager;
import org.apache.james.mailbox.inmemory.InMemoryMessageId;
import org.apache.james.mailbox.model.ByteContent;
import org.apache.james.mailbox.model.FetchGroup;
import org.apache.james.mailbox.model.MessageResult;
import org.apache.james.metrics.tests.RecordingMetricFactory;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.james.jmap.event.ApplyWhenFilter;
import com.linagora.tmail.jmap.aibot.json.AiBotSerializer;
import com.linagora.tmail.jmap.aibot.redationalHelper.AiBotSuggestReplyRequest;
import com.linagora.tmail.jmap.aibot.redationalHelper.AiSuggestionMethod;
import com.linagora.tmail.redactionalhelper.AIRedactionalHelper;

import play.api.libs.json.Json;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

class AiSuggestionMethodSchedulerTest {
    private static final MailboxSession SESSION = MailboxSessionUtil.create(Username.of("alice@domain.tld"));

    @Test
    void suggestShouldParseTheMailOutOfTheSchedulerReadingIt() throws Exception {
        MessageResult message = mock(MessageResult.class);
        when(message.getFullContent()).thenReturn(new ByteContent("Subject: eggs\r\n\r\nHow to cook an egg?".getBytes(StandardCharsets.US_ASCII)));
        MessageIdManager messageIdManager = mock(MessageIdManager.class);
        when(messageIdManager.getMessagesReactive(any(), eq(FetchGroup.FULL_CONTENT), eq(SESSION)))
            .thenReturn(Flux.just(message).publishOn(Schedulers.parallel()));
        AtomicReference<Optional<String>> receivedMail = new AtomicReference<>();
        AtomicReference<String> threadName = new AtomicReference<>();
        AIRedactionalHelper helper = (user, userInput, mailContent) -> {
            receivedMail.set(mailContent);
            threadName.set(Thread.currentThread().getName());
            return Mono.empty();
        };
        AiSuggestionMethod testee = new AiSuggestionMethod(helper, new RecordingMetricFactory(), null, null, messageIdManager,
            new InMemoryMessageId.Factory(), new ApplyWhenFilter.Always());
        AiBotSuggestReplyRequest request = AiBotSerializer.deserializeRequest(Json.parse("""
            {
              "accountId": "29883977c13473ae7cb7678ef767cbfbaffc8a44a6e463d971d23a65c1dc4af6",
              "emailId": "1",
              "userInput": "explain how to cook an egg"
            }""")).get();

        Mono.from(testee.doProcess(null, null, SESSION, request)).block();

        assertThat(receivedMail.get()).contains("How to cook an egg?");
        assertThat(threadName.get()).startsWith("blocking-call-wrapper");
    }
}
