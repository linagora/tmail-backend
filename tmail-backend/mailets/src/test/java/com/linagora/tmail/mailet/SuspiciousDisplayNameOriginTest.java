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

package com.linagora.tmail.mailet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.concurrent.atomic.AtomicReference;

import jakarta.mail.internet.InternetAddress;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.mailet.Attribute;
import org.apache.mailet.AttributeName;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMailContext;
import org.apache.mailet.base.test.FakeMatcherConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.linagora.tmail.mailet.DisplayNameUsurpationDetector.Origin;

import reactor.core.publisher.Flux;

class SuspiciousDisplayNameOriginTest {
    private static final Domain DOMAIN = Domain.of("james.org");

    // Records the origin the matcher tells the detector
    static class OriginRecorder extends AbstractSuspiciousDisplayName {
        final AtomicReference<Origin> origin = new AtomicReference<>();

        @Override
        protected DisplayNameUsurpationDetector createDetector(MatcherCondition condition) {
            return (sender, recipients) -> {
                origin.set(sender.origin());
                return Flux.empty();
            };
        }
    }

    private OriginRecorder testee;

    @BeforeEach
    void setUp() throws Exception {
        FakeMailContext mailetContext = spy(FakeMailContext.defaultContext());
        when(mailetContext.isLocalServer(DOMAIN)).thenReturn(true);
        testee = new OriginRecorder();
        testee.init(FakeMatcherConfig.builder()
            .matcherName("OriginRecorder")
            .mailetContext(mailetContext)
            .build());
    }

    @Test
    void aMailSentByAMailetFromALocalAddressShouldBeInternal() throws Exception {
        FakeMail mail = mail("john-doe@james.org");
        mail.setAttribute(Mail.SENT_BY_MAILET_ATTRIBUTE);

        testee.match(mail);

        assertThat(testee.origin.get()).isInstanceOf(Origin.Internal.class);
    }

    @Test
    void aMailSentByAMailetFromARemoteAddressShouldBeExternal() throws Exception {
        // A mail from outside, forwarded or redirected: its From address was never checked
        FakeMail mail = mail("john-doe@evil.org");
        mail.setAttribute(Mail.SENT_BY_MAILET_ATTRIBUTE);

        testee.match(mail);

        assertThat(testee.origin.get()).isInstanceOf(Origin.External.class);
    }

    @Test
    void aMailRelayedForAnAuthorizedNetworkShouldBeInternal() throws Exception {
        FakeMail mail = mail("john-doe@evil.org");
        mail.setAttribute(new Attribute(AttributeName.of("org.apache.james.SMTPIsAuthNetwork"), AttributeValue.of(true)));

        testee.match(mail);

        assertThat(testee.origin.get()).isInstanceOf(Origin.Internal.class);
    }

    @Test
    void aMailFromOutsideShouldBeExternal() throws Exception {
        testee.match(mail("john-doe@james.org"));

        assertThat(testee.origin.get()).isInstanceOf(Origin.External.class);
    }

    private static FakeMail mail(String from) throws Exception {
        return FakeMail.builder()
            .name("test")
            .sender(from)
            .recipient(new MailAddress("bob@james.org"))
            .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                .addFrom(new InternetAddress(from, "John Doe"))
                .build())
            .build();
    }
}
