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
 *******************************************************************/

package com.linagora.tmail.saas.api.memory;

import org.junit.jupiter.api.BeforeEach;

import com.linagora.tmail.saas.api.DomainMigrationProxyRepository;
import com.linagora.tmail.saas.api.DomainMigrationProxyRepositoryContract;

class MemoryDomainMigrationProxyRepositoryTest implements DomainMigrationProxyRepositoryContract {
    private MemoryDomainMigrationProxyRepository testee;

    @BeforeEach
    void setUp() {
        testee = new MemoryDomainMigrationProxyRepository();
    }

    @Override
    public DomainMigrationProxyRepository testee() {
        return testee;
    }
}
