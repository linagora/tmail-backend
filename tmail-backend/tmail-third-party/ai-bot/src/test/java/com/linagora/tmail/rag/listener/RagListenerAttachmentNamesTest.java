/********************************************************************
 * As a subpart of Twake Mail, this file is edited by Linagora.    *
 * *
 * https://twake-mail.com/                                         *
 * https://linagora.com                                            *
 * *
 * This file is subject to The Affero Gnu Public License           *
 * version 3.                                                      *
 * *
 * https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 * *
 * This program is distributed in the hope that it will be         *
 * useful, but WITHOUT ANY WARRANTY; without even the implied      *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 * PURPOSE. See the GNU Affero General Public License for          *
 * more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.rag.listener;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.apache.james.mime4j.dom.Entity;
import org.apache.james.mime4j.message.BodyPartBuilder;
import org.apache.james.mime4j.message.MultipartBuilder;
import org.junit.jupiter.api.Test;

class RagListenerAttachmentNamesTest {
    @Test
    void findAttachmentNamesShouldKeepTheOrderOfTheParts() throws Exception {
        Entity message = BodyPartBuilder.create()
            .setBody(MultipartBuilder.create("mixed")
                .addBodyPart(BodyPartBuilder.create().setBody("content", StandardCharsets.UTF_8).setContentDisposition("attachment", "a.txt"))
                .addBodyPart(BodyPartBuilder.create()
                    .setBody(MultipartBuilder.create("mixed")
                        .addBodyPart(BodyPartBuilder.create().setBody("content", StandardCharsets.UTF_8).setContentDisposition("attachment", "b.txt"))
                        .addBodyPart(BodyPartBuilder.create().setBody("content", StandardCharsets.UTF_8).setContentDisposition("inline", "c.txt"))
                        .build()))
                .addBodyPart(BodyPartBuilder.create().setBody("content", StandardCharsets.UTF_8).setContentDisposition("attachment", "d.txt"))
                .build())
            .build();

        assertThat(RagListener.findAttachmentNames(message)).containsExactly("a.txt", "b.txt", "d.txt");
    }

    @Test
    void findAttachmentNamesShouldNotExhaustTheStackOnDeeplyNestedParts() throws Exception {
        Entity entity = BodyPartBuilder.create().setBody("content", StandardCharsets.UTF_8).setContentDisposition("attachment", "deep.txt").build();
        for (int i = 0; i < 100_000; i++) {
            entity = BodyPartBuilder.create()
                .setBody(MultipartBuilder.create("mixed").addBodyPart(entity).build())
                .build();
        }

        assertThat(RagListener.findAttachmentNames(entity)).containsExactly("deep.txt");
    }
}
