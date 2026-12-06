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

package com.linagora.tmail.rag.utils;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceTest {
    @ParameterizedTest
    @ValueSource(strings = {
        "https://alice.workplace.example",
        "https://alice.workplace.example/",
        "https://alice.workplace.example:8443/home",
        "HTTPS://Alice.Workplace.Example/",
        "alice.workplace.example",
        "  https://alice.workplace.example/  "})
    void fromAttributeValueShouldExtractTheLowerCasedHost(String value) {
        assertThat(Workspace.fromAttributeValue(value))
            .contains(new Workspace("alice.workplace.example"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "https://", "https://bad host/"})
    void fromAttributeValueShouldBeEmptyWhenNoHost(String value) {
        assertThat(Workspace.fromAttributeValue(value))
            .isEmpty();
    }
}
