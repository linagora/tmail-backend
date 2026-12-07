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

package com.linagora.tmail.common.quota;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.linagora.tmail.common.quota.GatewayRefusalsTest.SESSION;
import static com.linagora.tmail.common.quota.GatewayRefusalsTest.SESSION_REFUSAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.net.URI;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.server.core.MailImpl;
import org.apache.mailet.MailetContext;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;

import com.linagora.tmail.aibotreplier.AIBotMailet;
import com.linagora.tmail.common.chatlanguagemodel.AiCall;
import com.linagora.tmail.common.chatlanguagemodel.CachingChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.ChatModelProvider;
import com.linagora.tmail.common.chatlanguagemodel.LlmConfig;
import com.linagora.tmail.common.chatlanguagemodel.LlmModel;
import com.linagora.tmail.common.chatlanguagemodel.StreamChatLanguageModelFactory;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.redactionalhelper.LangchainAIRedactionalHelper;

import dev.ai4j.openai4j.OpenAiHttpException;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.Response;

class RefusedModelCallTest {
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final Username BOB = Username.of("bob@domain.tld");

    @RegisterExtension
    static WireMockAiServerExtension wireMockExtension = new WireMockAiServerExtension();

    private LlmConfig llmConfig;
    private ChatModelProvider chatModelProvider;

    @BeforeEach
    void setUp() throws Exception {
        llmConfig = new LlmConfig("dummy-key", new LlmModel("model"),
            URI.create(wireMockExtension.baseUrl() + "/v1/").toURL(), Duration.ofSeconds(10));
        chatModelProvider = new CachingChatModelProvider(llmConfig, new StreamChatLanguageModelFactory());
    }

    private void gatewayAnswers(int status, String body) {
        wireMockExtension.stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withHeader("Retry-After", "7212")
                .withBody(body)));
    }

    @Test
    void aCallRefusedForAQuotaShouldFailWithTheWindowAndTheResetTime() {
        gatewayAnswers(429, SESSION_REFUSAL);

        assertThatThrownBy(() -> generate(AiCall.bot(BOB)))
            .isInstanceOf(ExecutionException.class)
            .cause()
            .isInstanceOfSatisfying(AiQuotaExceededException.class,
                quotaExceeded -> assertThat(quotaExceeded.refusal()).isEqualTo(SESSION));
    }

    @Test
    void theRateLimitOfAProviderShouldFailAsBefore() {
        gatewayAnswers(429, """
            {"error": {"message": "Rate limit reached for gpt-4o-mini", "type": "requests", "param": null, "code": "rate_limit_exceeded"}}""");

        assertThatThrownBy(() -> generate(AiCall.bot(BOB)))
            .cause()
            .isInstanceOf(OpenAiHttpException.class)
            .isNotInstanceOf(AiQuotaExceededException.class);
    }

    @Test
    void aRefusedSuggestionShouldFailWithTheWindowAndTheResetTime() {
        gatewayAnswers(429, SESSION_REFUSAL);

        assertThatThrownBy(() -> new LangchainAIRedactionalHelper(chatModelProvider)
                .suggestContent(BOB, "Say yes", Optional.of("Are you coming?"))
                .block(Duration.ofSeconds(10)))
            .isInstanceOfSatisfying(AiQuotaExceededException.class,
                quotaExceeded -> assertThat(quotaExceeded.refusal()).isEqualTo(SESSION));
    }

    @Test
    void aRefusedBotCallShouldTellTheSenderOnlyWhichLimitIsReachedAndWhenItResets() throws Exception {
        gatewayAnswers(429, SESSION_REFUSAL);
        MailAddress botAddress = new MailAddress("bot@domain.tld");
        MailetContext mailetContext = mock(MailetContext.class);
        AIBotMailet mailet = new AIBotMailet(llmConfig, botAddress, chatModelProvider, new JsoupHtmlTextExtractor());
        mailet.init(FakeMailetConfig.builder()
            .mailetContext(mailetContext)
            .build());

        mailet.service(MailImpl.builder()
            .name("mail-id")
            .sender(new MailAddress(BOB.asString()))
            .addRecipient(botAddress)
            .addRecipient(new MailAddress("alice@domain.tld"))
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("Question")
                .setSender(BOB.asString())
                .addToRecipient(botAddress.asString())
                .addCcRecipient("alice@domain.tld")
                .setText("How are you?")
                .build())
            .build());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<MailAddress>> recipients = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<MimeMessage> reply = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailetContext).sendMail(eq(botAddress), recipients.capture(), reply.capture());
        assertThat(recipients.getValue()).containsExactly(new MailAddress(BOB.asString()));
        assertThat(reply.getValue().getRecipients(Message.RecipientType.TO))
            .extracting(Object::toString)
            .containsExactly(BOB.asString());
        assertThat(reply.getValue().getRecipients(Message.RecipientType.CC)).isNullOrEmpty();
        assertThat(reply.getValue().getContent().toString())
            .isEqualTo("Sorry, I can not answer: your 5-hour session limit of AI usage is reached. It resets at 2026-12-07 10:30:12 UTC.");
    }

    @Test
    void aBotCallFailingForAnotherReasonShouldStillFailTheMail() throws Exception {
        gatewayAnswers(500, "{}");
        MailAddress botAddress = new MailAddress("bot@domain.tld");
        MailetContext mailetContext = mock(MailetContext.class);
        AIBotMailet mailet = new AIBotMailet(llmConfig, botAddress, chatModelProvider, new JsoupHtmlTextExtractor());
        mailet.init(FakeMailetConfig.builder()
            .mailetContext(mailetContext)
            .build());

        assertThatThrownBy(() -> mailet.service(MailImpl.builder()
                .name("mail-id")
                .sender(new MailAddress(BOB.asString()))
                .addRecipient(botAddress)
                .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                    .setSubject("Question")
                    .setText("How are you?")
                    .build())
                .build()))
            .isInstanceOf(RuntimeException.class);
        verify(mailetContext, never()).sendMail(any(MailAddress.class), any(), any(MimeMessage.class));
    }

    private void generate(AiCall call) throws Exception {
        CompletableFuture<Response<AiMessage>> response = new CompletableFuture<>();
        chatModelProvider.forCall(call).generate(List.of(UserMessage.from("Hello")), new StreamingResponseHandler<>() {
            @Override
            public void onNext(String token) {

            }

            @Override
            public void onComplete(Response<AiMessage> completeResponse) {
                response.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                response.completeExceptionally(error);
            }
        });
        response.get(10, TimeUnit.SECONDS);
    }
}
