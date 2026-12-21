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

package com.linagora.tmail.aibotreplier;

import static com.linagora.tmail.common.chatlanguagemodel.LlmConfig.DEFAULT_TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;

import org.apache.james.core.MailAddress;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.server.core.MailImpl;
import org.apache.mailet.Mail;
import org.apache.mailet.MailetContext;
import org.apache.mailet.base.MailAddressFixture;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import com.linagora.tmail.common.chatlanguagemodel.ChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.LlmModel;

import dev.langchain4j.model.chat.StreamingChatLanguageModel;

class AIBotMailetInterruptionTest {
    @AfterEach
    void clearInterruption() {
        Thread.interrupted();
    }

    @Test
    void serviceShouldKeepTheThreadInterruptedWhenInterruptedWaitingForTheModel() throws Exception {
        LlmConfig llmConfig = new LlmConfig("key", new LlmModel("model"), URI.create("http://localhost/v1/").toURL(), DEFAULT_TIMEOUT);
        // Never answers: the mailet waits for it
        StreamingChatLanguageModel silentModel = Mockito.mock(StreamingChatLanguageModel.class);
        AIBotMailet testee = new AIBotMailet(llmConfig, new MailAddress("gpt@localhost"), ChatModelProvider.of(silentModel), new JsoupHtmlTextExtractor());
        testee.init(FakeMailetConfig.builder()
            .mailetContext(Mockito.mock(MailetContext.class))
            .build());
        Mail mail = MailImpl.builder()
            .name("mail-id")
            .sender(new MailAddress("sender@example.com"))
            .addRecipient(MailAddressFixture.OTHER_AT_JAMES)
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("How can I cook an egg?")
                .setText("Please help me.")
                .build())
            .build();

        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> testee.service(mail))
            .hasCauseInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }
}
