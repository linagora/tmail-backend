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
package com.linagora.tmail.jmap.aibot.agent.tools

import java.nio.charset.StandardCharsets

import org.apache.james.mime4j.dom.Entity
import org.apache.james.mime4j.message.{BodyPartBuilder, MultipartBuilder}
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters._

class ToolEmailAttachmentNamesTest {
  private def part(disposition: String, fileName: String): BodyPartBuilder =
    BodyPartBuilder.create()
      .setBody("content", StandardCharsets.UTF_8)
      .setContentDisposition(disposition, fileName)

  private def wrap(entity: Entity): Entity =
    BodyPartBuilder.create()
      .setBody(MultipartBuilder.create("mixed").addBodyPart(entity).build())
      .build()

  @Test
  def attachmentNamesShouldKeepTheOrderOfTheParts(): Unit = {
    val message: Entity = BodyPartBuilder.create()
      .setBody(MultipartBuilder.create("mixed")
        .addBodyPart(part("attachment", "a.txt"))
        .addBodyPart(BodyPartBuilder.create()
          .setBody(MultipartBuilder.create("mixed")
            .addBodyPart(part("attachment", "b.txt"))
            .addBodyPart(part("inline", "c.txt"))
            .build()))
        .addBodyPart(part("attachment", "d.txt"))
        .build())
      .build()

    assertThat(ToolEmail.attachmentNames(message).asJava).containsExactly("a.txt", "b.txt", "d.txt")
  }

  @Test
  def attachmentNamesShouldNotExhaustTheStackOnDeeplyNestedParts(): Unit = {
    val deeplyNested: Entity = (1 to 100_000).foldLeft[Entity](part("attachment", "deep.txt").build())((entity, _) => wrap(entity))

    assertThat(ToolEmail.attachmentNames(deeplyNested).asJava).containsExactly("deep.txt")
  }
}
