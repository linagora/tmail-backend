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
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import jakarta.mail.Message;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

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

    /**
     * One refusal for each window that a refusal of the gateway can name. The session resets 12 seconds after a minute:
     * the sender is told the minute after, so that trying again then is not refused again.
     */
    static Stream<Arguments> refusalsAndWhatTheSenderIsTold() {
        return Stream.of(
            Arguments.of("session", "2026-12-07T10:30:12Z",
                "I cannot answer this message now. Your 5-hour session AI usage limit is reached. It resets at 2026-12-07 10:31 UTC."),
            Arguments.of("week", "2026-12-13T23:00:00Z",
                "I cannot answer this message now. Your weekly AI usage limit is reached. It resets at 2026-12-13 23:00 UTC."),
            Arguments.of("month", "2026-12-31T23:00:00Z",
                "I cannot answer this message now. Your monthly AI usage limit is reached. It resets at 2026-12-31 23:00 UTC."),
            Arguments.of("year", "2027-03-01T23:00:00Z",
                "I cannot answer this message now. Your yearly AI usage limit is reached. It resets at 2027-03-01 23:00 UTC."),
            Arguments.of("organization", "2026-12-31T23:00:00Z",
                "I cannot answer this message now. Your organization AI usage limit is reached. It resets at 2026-12-31 23:00 UTC."));
    }

    @ParameterizedTest
    @MethodSource("refusalsAndWhatTheSenderIsTold")
    void serviceShouldTellTheSenderWhichLimitIsReachedAndWhenItResets(String window, String resetsAt, String expectedText) throws Exception {
        wireMock.setQuotaRefusalResponse(window, resetsAt, 3600);

        testee.service(mailFrom(MaybeSender.of(ASKING_SENDER)));

        ArgumentCaptor<MimeMessage> reply = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailetContext).sendMail(eq(BOT_ADDRESS), any(), reply.capture());
        assertThat(reply.getValue().getContent()).isEqualTo(expectedText);
    }

    @Test
    void serviceShouldSendTheRefusalFromTheBotToTheSenderOnly() throws Exception {
        wireMock.setQuotaRefusalResponse("week", "2026-12-13T23:00:00Z", 291600);

        testee.service(mailFrom(MaybeSender.of(ASKING_SENDER)));

        // the mail was also sent to OTHER_AT_JAMES, who has no business with the quota of the sender
        ArgumentCaptor<MimeMessage> reply = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailetContext).sendMail(eq(BOT_ADDRESS), eq(List.of(ASKING_SENDER)), reply.capture());
        assertThat(reply.getValue().getFrom()).containsExactly(new InternetAddress(BOT_ADDRESS.asString()));
        assertThat(reply.getValue().getRecipients(Message.RecipientType.TO)).containsExactly(new InternetAddress(ASKING_SENDER.asString()));
        assertThat(reply.getValue().getRecipients(Message.RecipientType.CC)).isNull();
        assertThat(reply.getValue().getSubject()).isEqualTo("Re: How can I cook an egg?");
    }

    @Test
    void serviceShouldStillFailWhenTheModelFailsForAnotherReason() throws Exception {
        wireMock.setChatCompletionResponse(500, """
            {"error": {"message": "The model is down"}}""");

        assertThatThrownBy(() -> testee.service(mailFrom(MaybeSender.of(ASKING_SENDER))))
            .isInstanceOf(RuntimeException.class);

        verify(mailetContext, never()).sendMail(any(MailAddress.class), any(), any());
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
