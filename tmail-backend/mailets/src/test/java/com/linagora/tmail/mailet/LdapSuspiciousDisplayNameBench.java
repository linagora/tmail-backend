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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import jakarta.mail.internet.InternetAddress;

import org.apache.commons.configuration2.plist.PropertyListConfiguration;
import org.apache.james.UserEntityValidator;
import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.builder.MimeMessageBuilder;
import org.apache.james.dnsservice.api.DNSService;
import org.apache.james.domainlist.lib.DomainListConfiguration;
import org.apache.james.domainlist.memory.MemoryDomainList;
import org.apache.james.rrt.api.RecipientRewriteTableConfiguration;
import org.apache.james.rrt.memory.MemoryRecipientRewriteTable;
import org.apache.james.user.ldap.LDAPConnectionFactory;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.apache.james.user.memory.MemoryUsersRepository;
import org.apache.mailet.Attribute;
import org.apache.mailet.AttributeValue;
import org.apache.mailet.Mail;
import org.apache.mailet.base.test.FakeMail;
import org.apache.mailet.base.test.FakeMatcherConfig;
import org.junit.jupiter.api.Test;

import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;

/**
 * Measures the cost of {@link LdapSuspiciousDisplayName} per email, against a running LDAP server. Not run by the build
 * (no Test suffix):
 *
 * <pre>
 * docker run -d --name bench-ldap -e LDAP_DOMAIN=james.org -e LDAP_ADMIN_PASSWORD=benchpass -p 127.0.0.1:3890:389 osixia/openldap:1.5.0
 * mvn test -Dtest=LdapSuspiciousDisplayNameBench -Dsurefire.failIfNoSpecifiedTests=false -Dbench.populate=100000
 * </pre>
 *
 * <p>{@code bench.populate} adds that many users under {@code ou=people,dc=james,dc=org}, spread over 10 tenants
 * (tenant0.org to tenant9.org), with common first and last names (frequent ones first), plus the users the scenarios
 * rely on: omit it once populated. Declare the indexes of the documentation before populating: added afterwards,
 * they apply once OpenLDAP reindexed the directory in the background.</p>
 *
 * <p>Other properties: {@code bench.ldap} (default ldap://127.0.0.1:3890), {@code bench.password} (benchpass),
 * {@code bench.warmup} (10), {@code bench.iterations} (100).</p>
 */
class LdapSuspiciousDisplayNameBench {
    private static final String USER_BASE = "ou=people,dc=james,dc=org";
    private static final List<String> FIRST_NAMES = List.of(("Jean Marie Pierre Michel Philippe Nathalie Isabelle Sylvie Catherine Nicolas "
        + "Christophe Stéphane Sophie Julien Thomas Camille Léa Manon Hugo Lucas Emma Louis Chloé Paul Anne Claire Laurent Olivier Éric "
        + "David John Mary James Robert Linda Michael Sarah William Emily Daniel Laura Mohamed Fatima Ahmed Yasmine Karim Leila Minh Wei "
        + "Hui Jun Ana Carlos Sofia Mateo Lucia Igor Olga Sven Ingrid").split(" "));
    private static final List<String> LAST_NAMES = List.of(("Martin Bernard Thomas Petit Robert Richard Durand Dubois Moreau Laurent "
        + "Simon Michel Lefebvre Leroy Roux David Bertrand Morel Fournier Girard Bonnet Dupont Lambert Fontaine Rousseau Vincent Muller "
        + "Lefèvre Faure André Mercier Blanc Guérin Boyer Garnier Chevalier François Legrand Gauthier Garcia Perrin Robin Clément Morin "
        + "Nicolas Henry Roussel Mathieu Gautier Masson Smith Johnson Williams Brown Jones Miller Davis Wilson Anderson Taylor Nguyen "
        + "Tran Le Pham Wu Wang Zhang Chen Liu Yang Huang Zhao Ben Ali Benali Haddad Rossi Russo Silva Santos Kowalski Novak Jensen "
        + "Hansen").split(" "));

    record Scenario(String name, Supplier<FakeMail> mail) {
    }

    @Test
    void bench() throws Exception {
        PropertyListConfiguration configuration = new PropertyListConfiguration();
        configuration.addProperty("[@ldapHost]", System.getProperty("bench.ldap", "ldap://127.0.0.1:3890"));
        configuration.addProperty("[@principal]", "cn=admin,dc=james,dc=org");
        configuration.addProperty("[@credentials]", System.getProperty("bench.password", "benchpass"));
        configuration.addProperty("[@userBase]", "ou=people,dc=james,dc=org");
        configuration.addProperty("[@userObjectClass]", "inetOrgPerson");
        configuration.addProperty("[@userIdAttribute]", "mail");
        configuration.addProperty("supportsVirtualHosting", true);
        configuration.addProperty("[@administratorId]", "admin@tenant0.org");
        configuration.addProperty("[@connectionTimeout]", "20000");
        configuration.addProperty("[@readTimeout]", "20000");
        LdapRepositoryConfiguration ldapConfiguration = LdapRepositoryConfiguration.from(configuration);

        MemoryDomainList domainList = new MemoryDomainList((DNSService) null);
        domainList.configure(DomainListConfiguration.DEFAULT);
        for (int i = 0; i < 10; i++) {
            domainList.addDomain(Domain.of("tenant" + i + ".org"));
        }
        MemoryRecipientRewriteTable rrt = new MemoryRecipientRewriteTable();
        rrt.setDomainList(domainList);
        rrt.setConfiguration(RecipientRewriteTableConfiguration.DEFAULT_ENABLED);
        rrt.setUsersRepository(MemoryUsersRepository.withVirtualHosting(domainList));
        rrt.setUserEntityValidator(UserEntityValidator.NOOP);

        LDAPConnectionPool pool = new LDAPConnectionFactory(ldapConfiguration).getLdapConnectionPool();
        int populate = Integer.getInteger("bench.populate", 0);
        if (populate > 0) {
            populate(pool, populate);
        }
        LdapSuspiciousDisplayName testee = new LdapSuspiciousDisplayName(pool, ldapConfiguration, rrt);
        testee.init(FakeMatcherConfig.builder().matcherName("LdapSuspiciousDisplayName").build());

        String forged = String.join(" ", IntStream.range(0, 16)
            .mapToObj(i -> "" + (char) ('B' + i) + "о" + (char) ('b' + i))
            .toList());
        String forgedShort = String.join(" ", IntStream.range(0, 16)
            .mapToObj(i -> "" + (char) ('B' + i) + "о")
            .toList());
        List<MailAddress> twentyRecipients = IntStream.range(0, 20)
            .mapToObj(i -> address("r" + i + "@tenant" + (i % 5) + ".org"))
            .toList();

        List<Scenario> scenarios = List.of(
            new Scenario("1 external, unique name", () -> external("Octave Vauquelin", "tenant0.org")),
            new Scenario("1b external, unknown name", () -> external("Zéphyrin Quaglia", "tenant0.org")),
            new Scenario("2 external, common name (>16)", () -> external("Jean Martin", "tenant3.org")),
            new Scenario("3 external, short name Li Wu", () -> external("Li Wu", "tenant0.org")),
            new Scenario("4 external, homoglyph Jеan Martin", () -> external("Jеan Martin", "tenant3.org")),
            new Scenario("5 auth, own common name (Many)", () -> authenticated("Jean Martin", "jean-martin-3@tenant3.org", "jean-martin-3@tenant3.org", "x@tenant4.org")),
            new Scenario("5b auth, takes a common name", () -> authenticated("Jean Martin", "bob@tenant1.org", "bob@tenant1.org", "x@tenant4.org")),
            new Scenario("6 forged, 16 words x lookalike", () -> external(forged, "tenant0.org")),
            new Scenario("6b forged, 16 short words x lookalike", () -> external(forgedShort, "tenant0.org")),
            new Scenario("7 external, 20 rcpts / 5 domains", () -> mail("Jean Martin", "attacker@evil.com", twentyRecipients)));

        int warmup = Integer.getInteger("bench.warmup", 10);
        int iterations = Integer.getInteger("bench.iterations", 100);
        System.out.printf("%n%-40s %9s %9s %9s %8s%n", "scenario", "p50 ms", "p99 ms", "max ms", "flagged");
        for (Scenario scenario : scenarios) {
            for (int i = 0; i < warmup; i++) {
                testee.match(scenario.mail().get());
            }
            List<Double> durations = new ArrayList<>();
            int flagged = 0;
            for (int i = 0; i < iterations; i++) {
                FakeMail mail = scenario.mail().get();
                long start = System.nanoTime();
                Collection<MailAddress> matched = testee.match(mail);
                durations.add((System.nanoTime() - start) / 1_000_000.0);
                flagged = matched.size();
            }
            double[] sorted = durations.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            System.out.printf("%-40s %9.2f %9.2f %9.2f %8d%n", scenario.name(),
                percentile(sorted, 0.5), percentile(sorted, 0.99), sorted[sorted.length - 1], flagged);
        }
        pool.close();
    }

    // Deterministic: the same users at each run
    private static void populate(LDAPConnectionPool pool, int count) throws Exception {
        addIgnoringExisting(pool, "dn: " + USER_BASE, "objectClass: organizationalUnit", "ou: people");
        Random random = new Random(42);
        for (int i = 0; i < count; i++) {
            addUser(pool, "u" + i, pick(random, FIRST_NAMES, 0.7) + " " + pick(random, LAST_NAMES, 0.9), "tenant" + (i % 10) + ".org");
        }
        // A common name: more than 16 homonyms in each tenant
        for (int i = 0; i < 200; i++) {
            addUser(pool, "jean-martin-" + i, "Jean Martin", "tenant" + (i % 10) + ".org");
        }
        addUser(pool, "octave", "Octave Vauquelin", "tenant0.org");
        addUser(pool, "liwu", "Li Wu", "tenant0.org");
        addUser(pool, "bob", "Bob Boss", "tenant1.org");
    }

    // Zipf like: the first names of the list are the most frequent
    private static String pick(Random random, List<String> names, double exponent) {
        double[] weights = IntStream.range(0, names.size()).mapToDouble(i -> 1 / Math.pow(i + 1, exponent)).toArray();
        double drawn = random.nextDouble() * Arrays.stream(weights).sum();
        for (int i = 0; i < weights.length; i++) {
            drawn -= weights[i];
            if (drawn <= 0) {
                return names.get(i);
            }
        }
        return names.getLast();
    }

    private static void addUser(LDAPConnectionPool pool, String uid, String displayName, String domain) throws Exception {
        addIgnoringExisting(pool,
            "dn: uid=" + uid + "," + USER_BASE,
            "objectClass: inetOrgPerson",
            "uid: " + uid,
            "cn: " + displayName,
            "sn: " + displayName.substring(displayName.lastIndexOf(' ') + 1),
            "displayName: " + displayName,
            "mail: " + uid + "@" + domain);
    }

    private static void addIgnoringExisting(LDAPConnectionPool pool, String... ldif) throws Exception {
        try {
            pool.add(ldif);
        } catch (LDAPException e) {
            if (e.getResultCode() != ResultCode.ENTRY_ALREADY_EXISTS) {
                throw e;
            }
        }
    }

    private static double percentile(double[] sorted, double p) {
        return sorted[Math.min(sorted.length - 1, (int) Math.ceil(p * sorted.length) - 1)];
    }

    private static FakeMail external(String displayName, String recipientDomain) {
        return mail(displayName, "attacker@evil.com", List.of(address("victim@" + recipientDomain)));
    }

    private static FakeMail authenticated(String displayName, String user, String from, String recipient) {
        FakeMail mail = mail(displayName, from, List.of(address(recipient)));
        mail.setAttribute(new Attribute(Mail.SMTP_AUTH_USER, AttributeValue.of(user)));
        return mail;
    }

    private static FakeMail mail(String displayName, String from, List<MailAddress> recipients) {
        try {
            return FakeMail.builder()
                .name("bench")
                .sender(from)
                .recipients(recipients)
                .mimeMessage(MimeMessageBuilder.mimeMessageBuilder()
                    .addFrom(new InternetAddress(from, displayName, "UTF-8"))
                    .build())
                .build();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static MailAddress address(String address) {
        try {
            return new MailAddress(address);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
