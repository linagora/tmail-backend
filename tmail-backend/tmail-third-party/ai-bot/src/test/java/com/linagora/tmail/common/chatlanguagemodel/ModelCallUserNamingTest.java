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

package com.linagora.tmail.common.chatlanguagemodel;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import jakarta.mail.internet.AddressException;

import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.jmap.utils.JsoupHtmlTextExtractor;
import org.apache.james.server.core.MailImpl;
import org.apache.mailet.Attribute;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.MailetContext;
import org.apache.mailet.base.test.FakeMailetConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;
import com.linagora.tmail.aibotreplier.AIBotMailet;
import com.linagora.tmail.extension.WireMockAiServerExtension;
import com.linagora.tmail.redactionalhelper.LangchainAIRedactionalHelper;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.Response;

class ModelCallUserNamingTest {
    private static final String CHAT_COMPLETIONS_ENDPOINT = "/v1/chat/completions";
    private static final Username BOB = Username.of("bob@domain.tld");
    private static final MailAddress BOT_ADDRESS = mailAddress("bot@domain.tld");
    private static final String STREAMED_ANSWER = """
        data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"model","choices":[{"index":0,"delta":{"role":"assistant","content":"ok"},"finish_reason":null}]}

        data: {"id":"1","object":"chat.completion.chunk","created":1,"model":"model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]

        """;

    @RegisterExtension
    static WireMockAiServerExtension wireMockExtension = new WireMockAiServerExtension();

    private LlmConfig llmConfig;
    private ChatModelProvider chatModelProvider;

    @BeforeEach
    void setUp() throws Exception {
        wireMockExtension.stubFor(post(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "text/event-stream")
                .withBody(STREAMED_ANSWER)));
        llmConfig = new LlmConfig("dummy-key", new LlmModel("model"),
            URI.create(wireMockExtension.baseUrl() + "/v1/").toURL(), Duration.ofSeconds(10));
        chatModelProvider = new CachingChatModelProvider(llmConfig, new StreamChatLanguageModelFactory());
    }

    @ParameterizedTest
    @EnumSource(AiCall.Kind.class)
    void everyKindOfCallShouldNameItsUserAndSayWhatItIs(AiCall.Kind kind) throws Exception {
        AiCall call = new AiCall(BOB, kind);

        generate(call);

        wireMockExtension.verify(calledFor(call));
    }

    @Test
    void callsShouldNameAUserWhoseAddressIsNotAsciiInTheBodyOnly() throws Exception {
        AiCall call = AiCall.bot(Username.of("bob@grå.example"));

        generate(call);

        wireMockExtension.verify(postRequestedFor(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("x-litellm-customer-id", absent())
            .withHeader("x-twake-service-detail", equalTo(call.kind().value()))
            .withHeader("x-twake-initiator", equalTo(call.kind().initiator().value()))
            .withRequestBody(matchingJsonPath("$.user", equalTo(call.customerId()))));
    }

    @Test
    void callsOfAnotherKindForTheSameUserShouldNotShareTheModel() throws Exception {
        assertThat(chatModelProvider.forCall(AiCall.bot(BOB)))
            .isNotSameAs(chatModelProvider.forCall(AiCall.replySuggestion(BOB)));

        generate(AiCall.bot(BOB));
        generate(AiCall.replySuggestion(BOB));

        wireMockExtension.verify(calledFor(AiCall.bot(BOB)));
        wireMockExtension.verify(calledFor(AiCall.replySuggestion(BOB)));
    }

    @Test
    void callsShouldReuseTheModelOfTheSameIdentity() {
        assertThat(chatModelProvider.forCall(AiCall.bot(BOB)))
            .isSameAs(chatModelProvider.forCall(AiCall.bot(BOB)));
    }

    @Test
    void callsShouldNotShareTheModelOfAnotherUser() {
        assertThat(chatModelProvider.forCall(AiCall.bot(BOB)))
            .isNotSameAs(chatModelProvider.forCall(AiCall.bot(Username.of("alice@domain.tld"))));
    }

    @Test
    void replySuggestionShouldBeCountedAgainstTheUserAskingForIt() throws Exception {
        new LangchainAIRedactionalHelper(chatModelProvider)
            .suggestContent(BOB, "Say yes", Optional.of("Are you coming?"))
            .block(Duration.ofSeconds(10));

        wireMockExtension.verify(calledFor(AiCall.replySuggestion(BOB)));
    }

    @Test
    void botShouldBeCountedAgainstTheSenderOfTheMail() throws Exception {
        serviceBot(mailFrom(BOB.asString()).build());

        wireMockExtension.verify(calledFor(AiCall.bot(BOB)));
    }

    @Test
    void botShouldCountSubAddressesAgainstTheMainAddress() throws Exception {
        serviceBot(mailFrom("bob+detail@domain.tld").build());

        wireMockExtension.verify(calledFor(AiCall.bot(BOB)));
    }

    @Test
    void botShouldBeCountedAgainstTheSmtpAuthenticatedUser() throws Exception {
        serviceBot(mailFrom("alias@domain.tld")
            .addAttribute(new Attribute(Mail.SMTP_AUTH_USER, AttributeValue.of(BOB.asString())))
            .build());

        wireMockExtension.verify(calledFor(AiCall.bot(BOB)));
    }

    @Test
    void botShouldBeCountedAgainstTheJmapAuthenticatedUser() throws Exception {
        serviceBot(mailFrom("alias@domain.tld")
            .addAttribute(new Attribute(Mail.JMAP_AUTH_USER, AttributeValue.of(BOB.asString())))
            .build());

        wireMockExtension.verify(calledFor(AiCall.bot(BOB)));
    }

    private MailImpl.Builder mailFrom(String sender) throws Exception {
        return MailImpl.builder()
            .name("mail-id")
            .sender(new MailAddress(sender))
            .addRecipient(BOT_ADDRESS)
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("Question")
                .setText("How are you?")
                .build());
    }

    private void serviceBot(Mail mail) throws Exception {
        AIBotMailet mailet = new AIBotMailet(llmConfig, BOT_ADDRESS, chatModelProvider, new JsoupHtmlTextExtractor());
        mailet.init(FakeMailetConfig.builder()
            .mailetContext(Mockito.mock(MailetContext.class))
            .build());
        mailet.service(mail);
    }

    @Test
    void botShouldNotCallTheModelForMailsWithoutSender() throws Exception {
        MailAddress botAddress = new MailAddress("bot@domain.tld");
        AIBotMailet mailet = new AIBotMailet(llmConfig, botAddress, chatModelProvider, new JsoupHtmlTextExtractor());
        mailet.init(FakeMailetConfig.builder()
            .mailetContext(Mockito.mock(MailetContext.class))
            .build());

        mailet.service(MailImpl.builder()
            .name("mail-id")
            .addRecipient(botAddress)
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .setSubject("Bounce")
                .setText("Delivery failed")
                .build())
            .build());

        wireMockExtension.verify(0, postRequestedFor(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT)));
    }

    private static MailAddress mailAddress(String address) {
        try {
            return new MailAddress(address);
        } catch (AddressException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private RequestPatternBuilder calledFor(AiCall call) {
        return postRequestedFor(urlPathMatching(CHAT_COMPLETIONS_ENDPOINT))
            .withHeader("x-litellm-customer-id", equalTo(call.customerId()))
            .withHeader("x-twake-service-detail", equalTo(call.kind().value()))
            .withHeader("x-twake-initiator", equalTo(call.kind().initiator().value()))
            .withRequestBody(matchingJsonPath("$.user", equalTo(call.customerId())));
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
