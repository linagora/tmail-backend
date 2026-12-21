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

import java.util.Iterator;
import java.util.Optional;
import java.util.UUID;

import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

import org.apache.james.core.Username;
import org.apache.james.user.api.UsersRepositoryException;
import org.apache.james.user.api.model.User;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.user.ldap.ReadOnlyLDAPUser;
import org.apache.james.user.ldap.ReadOnlyLDAPUsersDAO;
import org.apache.james.user.lib.UsersDAO;
import org.reactivestreams.Publisher;
import org.slf4j.LoggerFactory;

import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.RDN;

public class CombinedUserDAO implements UsersDAO {
    public static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger(CombinedUserDAO.class);
    public static final String DATABASE_INJECT_NAME = "database";

    private final ReadOnlyLDAPUsersDAO readOnlyLDAPUsersDAO;
    private final UsersDAO usersDAO;
    private final LDAPConnectionPool ldapConnectionPool;
    // No entry has this DN: binding it for an unknown user costs the LDAP round trip the bind of a known user costs
    private final DN unknownUserDN;

    @Inject
    @Singleton
    public CombinedUserDAO(ReadOnlyLDAPUsersDAO readOnlyLDAPUsersDAO,
                           @Named(DATABASE_INJECT_NAME) UsersDAO usersDAO,
                           LDAPConnectionPool ldapConnectionPool,
                           LdapRepositoryConfiguration ldapConfiguration) throws LDAPException {
        this.readOnlyLDAPUsersDAO = readOnlyLDAPUsersDAO;
        this.usersDAO = usersDAO;
        this.ldapConnectionPool = ldapConnectionPool;
        this.unknownUserDN = new DN(new RDN(ldapConfiguration.getUserIdAttribute(), "tmail-unknown-user-" + UUID.randomUUID()),
            new DN(ldapConfiguration.getUserBase()));
    }

    @Override
    public void addUser(Username username, String password) throws UsersRepositoryException {
        if (readOnlyLDAPUsersDAO.contains(username)) {
            usersDAO.addUser(username, password);
        } else {
            throw new UsersRepositoryException("Can not add user as it does not exits in LDAP repository. " + username.asString());
        }
    }

    @Override
    public void updateUser(User user) throws UsersRepositoryException {
        throw new UsersRepositoryException("updateUser method is unsupported.");
    }

    @Override
    public void removeUser(Username name) throws UsersRepositoryException {
        if (!readOnlyLDAPUsersDAO.contains(name)) {
            usersDAO.removeUser(name);
        } else {
            throw new UsersRepositoryException("Can not remove user as it does still exit in LDAP repository. " + name.asString());
        }
    }

    @Override
    public Optional<? extends User> getUserByName(Username name) throws UsersRepositoryException {
        return usersDAO.getUserByName(name);
    }

    @Override
    public boolean contains(Username name) throws UsersRepositoryException {
        return usersDAO.contains(name);
    }

    @Override
    public Publisher<Boolean> containsReactive(Username name) {
        return usersDAO.containsReactive(name);
    }

    @Override
    public int countUsers() throws UsersRepositoryException {
        return usersDAO.countUsers();
    }

    @Override
    public Iterator<Username> list() throws UsersRepositoryException {
        return usersDAO.list();
    }

    @Override
    public Publisher<Username> listReactive() {
        return usersDAO.listReactive();
    }

    public Optional<Username> test(Username name, String password) throws UsersRepositoryException {
        // The password is checked by a bind to LDAP for an unknown user too, so that both cost an LDAP round trip. This
        // narrows the gap in response time between an existing account and an unknown one, it does not close it: the
        // server may refuse the bind to a DN no entry has without checking a password hash.
        Optional<ReadOnlyLDAPUser> user = readOnlyLDAPUsersDAO.getUserByName(name);
        boolean verified = user.orElseGet(() -> new ReadOnlyLDAPUser(name, unknownUserDN, ldapConnectionPool))
            .verifyPassword(password);
        if (user.isEmpty()) {
            LOGGER.info("Could not retrieve user {}. Password is unverified.", name);
            return Optional.empty();
        }
        if (!verified) {
            LOGGER.info("Password check failed for user {}", name);
            return Optional.empty();
        }
        return Optional.of(user.get().getUserName());
    }
}
