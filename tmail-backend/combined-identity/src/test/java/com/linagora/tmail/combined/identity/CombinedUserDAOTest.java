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

package com.linagora.tmail.combined.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.List;
import java.util.Optional;

import org.apache.james.core.Username;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.user.ldap.ReadOnlyLDAPUsersDAO;
import org.apache.james.user.lib.UsersDAO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.unboundid.ldap.sdk.BindResult;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.ResultCode;

class CombinedUserDAOTest {
    private static final Username UNKNOWN_USER = Username.of("unknown@james.org");
    private static final String PASSWORD = "secret";

    private ReadOnlyLDAPUsersDAO ldapUsersDAO;
    private LDAPConnectionPool ldapConnectionPool;
    private CombinedUserDAO testee;

    @BeforeEach
    void setUp() throws Exception {
        ldapUsersDAO = mock(ReadOnlyLDAPUsersDAO.class);
        ldapConnectionPool = mock(LDAPConnectionPool.class);
        LdapRepositoryConfiguration ldapConfiguration = LdapRepositoryConfiguration.builder()
            .ldapHosts(List.of(new URI("ldap://127.0.0.1:389")))
            .principal("cn=admin,dc=james,dc=org")
            .credentials("mysecretpassword")
            .userBase("ou=people,dc=james,dc=org")
            .userIdAttribute("uid")
            .userObjectClass("inetOrgPerson")
            .build();
        testee = new CombinedUserDAO(ldapUsersDAO, mock(UsersDAO.class), ldapConnectionPool, ldapConfiguration);
        when(ldapUsersDAO.getUserByName(UNKNOWN_USER)).thenReturn(Optional.empty());
    }

    @Test
    void testShouldBindToLdapForAnUnknownUser() throws Exception {
        when(ldapConnectionPool.bindAndRevertAuthentication(anyString(), anyString()))
            .thenReturn(new BindResult(1, ResultCode.INVALID_CREDENTIALS, null, null, null, null));

        assertThat(testee.test(UNKNOWN_USER, PASSWORD)).isEmpty();

        verify(ldapConnectionPool).bindAndRevertAuthentication(startsWith("uid=tmail-unknown-user-"), eq(PASSWORD));
    }

    @Test
    void testShouldRefuseAnUnknownUserWhateverTheResultOfTheBind() throws Exception {
        when(ldapConnectionPool.bindAndRevertAuthentication(anyString(), anyString()))
            .thenReturn(new BindResult(1, ResultCode.SUCCESS, null, null, null, null));

        assertThat(testee.test(UNKNOWN_USER, PASSWORD)).isEmpty();
    }
}
