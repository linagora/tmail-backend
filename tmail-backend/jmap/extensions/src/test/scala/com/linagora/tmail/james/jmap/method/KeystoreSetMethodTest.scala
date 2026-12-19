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

package com.linagora.tmail.james.jmap.method

import com.linagora.tmail.encrypted.{KeyId, KeystoreManager}
import com.linagora.tmail.james.jmap.json.KeystoreSerializer
import com.linagora.tmail.james.jmap.model.KeystoreSetRequest
import eu.timepit.refined.types.string.NonEmptyString
import org.apache.james.core.Username
import org.apache.james.jmap.core.Invocation.{Arguments, MethodCallId, MethodName}
import org.apache.james.jmap.core.{AccountId, Invocation}
import org.apache.james.jmap.method.InvocationWithContext
import org.apache.james.jmap.routes.ProcessingContext
import org.apache.james.mailbox.MailboxSessionUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.{mock, when}
import play.api.libs.json.{JsObject, Json}
import reactor.core.publisher.Mono

class KeystoreSetMethodTest {
  private val BOB: Username = Username.of("bob@domain.tld")
  private val ACCOUNT_ID: AccountId = AccountId.from(BOB).toOption.get

  private val keystore: KeystoreManager = mock(classOf[KeystoreManager])
  private val serializer: KeystoreSerializer = new KeystoreSerializer
  private val testee: KeystoreSetMethod = new KeystoreSetMethod(serializer, new KeystoreSetCreatePerformer(serializer, keystore, null),
    new KeystoreSetDestroyPerformer(keystore), null, null, null, null)

  @ParameterizedTest
  @ValueSource(strings = Array("key1,failing,key2", "failing,key1,key2", "key1,key2,failing"))
  def responseShouldHoldBothTheDestroyedAndTheNotDestroyedKeys(ids: String): Unit = {
    when(keystore.delete(BOB, KeyId("key1"))).thenReturn(Mono.empty())
    when(keystore.delete(BOB, KeyId("key2"))).thenReturn(Mono.empty())
    when(keystore.delete(BOB, KeyId("failing"))).thenReturn(Mono.error(new RuntimeException("failure")))

    assertThat(destroy(ids.split(",").toList))
      .isEqualTo(Json.obj(
        "accountId" -> ACCOUNT_ID.id.value,
        "destroyed" -> Json.arr("key1", "key2"),
        "notDestroyed" -> Json.obj("failing" -> Json.obj("type" -> "serverFail", "description" -> "failure"))))
  }

  private def destroy(ids: List[String]): JsObject = {
    val name: NonEmptyString = NonEmptyString.unsafeFrom("Keystore/set")
    val invocation = InvocationWithContext(Invocation(MethodName(name), Arguments(Json.obj()), MethodCallId(name)),
      ProcessingContext(Map(), Map()))

    testee.doProcess(Set(), invocation, MailboxSessionUtil.create(BOB), KeystoreSetRequest(ACCOUNT_ID, None, Some(ids.map(KeyId(_)))))
      .block()
      .invocation.arguments.value
  }
}
