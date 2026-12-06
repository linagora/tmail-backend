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

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;

import org.apache.james.core.MailAddress;
import org.apache.james.core.MaybeSender;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.server.core.MailImpl;
import org.apache.mailet.Mail;
import org.apache.mailet.MailetContext;
import org.apache.mailet.base.MailAddressFixture;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.OpenAiCompatibleStreamingChatModel;
import com.linagora.tmail.extension.WireMockAiServerExtension;

class AIBotMailetGatewayTest {
    private static final MailAddress BOT_ADDRESS = MailAddressFixture.ANY_AT_JAMES2;
    private static final MailAddress ASKING_SENDER = MailAddressFixture.SENDER;

    @RegisterExtension
    static WireMockAiServerExtension wireMock = new WireMockAiServerExtension();

    private MailetContext mailetContext;
    private AIBotMailet testee;

    @BeforeEach
    void setUp() throws Exception {
        LlmConfig llmConfig = wireMock.llmConfig(Duration.ofSeconds(10));
        mailetContext = mock(MailetContext.class);
        testee = new AIBotMailet(llmConfig, BOT_ADDRESS, new OpenAiCompatibleStreamingChatModel(llmConfig), new JsoupHtmlTextExtractor());
        testee.init(FakeMailetConfig.builder()
            .mailetContext(mailetContext)
            .build());
    }

    @Test
    void serviceShouldNameTheSenderOfTheMailAndTheBotService() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Boil it for ", "ten minutes.");

        testee.service(mailFrom(MaybeSender.of(ASKING_SENDER)));

        wireMock.verify(1, postRequestedFor(urlEqualTo("/v1/chat/completions"))
            .withHeader("x-litellm-customer-id", equalTo("email:" + ASKING_SENDER.asString()))
            .withRequestBody(equalToJson("""
                {
                  "model": "test-model",
                  "stream": true,
                  "stream_options": {"include_usage": true},
                  "temperature": 0.7,
                  "messages": [
                    {"role": "system", "content": "You are a helpful mailing chatbot. Respond to the following email as a chatbot, not as the recipient. "},
                    {"role": "user", "content": "How can I cook an egg?\\nI do not know how to cook an egg. Please help me."}
                  ],
                  "metadata": {
                    "service_detail": "mail.bot",
                    "initiator": "user"
                  }
                }""")));
        verify(mailetContext).sendMail(eq(BOT_ADDRESS), any(), any());
    }

    @Test
    void serviceShouldNotCallTheModelForAMailWithoutSender() throws Exception {
        wireMock.setStreamingChatCompletionResponse("Boil it for ", "ten minutes.");

        testee.service(mailFrom(MaybeSender.nullSender()));

        wireMock.verify(0, postRequestedFor(urlEqualTo("/v1/chat/completions")));
        verify(mailetContext, never()).sendMail(any(MailAddress.class), any(), any());
    }

    private Mail mailFrom(MaybeSender sender) throws Exception {
        return MailImpl.builder()
            .name("mail-id")
            .sender(sender)
            .addRecipient(BOT_ADDRESS)
            .addRecipient(MailAddressFixture.OTHER_AT_JAMES)
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("How can I cook an egg?")
                .setText("I do not know how to cook an egg. Please help me.")
                .build())
            .build();
    }
}
