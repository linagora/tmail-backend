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

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.apache.james.core.Domain;
import org.apache.james.core.MailAddress;
import org.apache.james.core.Username;
import org.apache.james.rrt.api.RecipientRewriteTable;
import org.apache.james.rrt.api.RecipientRewriteTableException;
import org.apache.james.rrt.lib.Mapping;
import org.apache.james.rrt.lib.MappingSource;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Suppliers;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Multimaps;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPSearchException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;

import reactor.core.publisher.Flux;

/**
 * Flags the display names of local users, as LDAP tells: an AND substring search of the tokens on the
 * {@code displayName} attribute. Because the filter applies to a single LDAP entry, partial combinations like
 * "Alice Doe" or "John Martin" do not match a user named "John Doe".
 *
 * <p>With virtual hosting, homonyms are searched in the tenant of each recipient, which are flagged separately (a
 * recipient learns nothing about the users of another tenant), and in the tenant of the authenticated user.
 * Users are not defined in alias domains: a domain that is a domain alias or a domain mapping is replaced by the
 * domain it maps to (a single mapping is followed).</p>
 *
 * <p>Users are read as {@code usersrepository.xml} defines them; the condition can override some of it:</p>
 * <ul>
 *   <li>{@code userBase}: the DN under which users are searched, the base of the condition when given (then the only
 *   one searched);</li>
 *   <li>{@code domains}: the DN under which the users of a domain are searched, instead of the {@code userBase} of
 *   {@code usersrepository.xml};</li>
 *   <li>{@code userObjectClass} and {@code filter}: the entries searched are the users James knows;</li>
 *   <li>{@code usernameAttribute}, defaulting to {@code userIdAttribute}: the username of a user, compared with the
 *   authenticated user and the users who can send from the sender;</li>
 *   <li>{@code supportsVirtualHosting}: whether homonyms are searched by tenant;</li>
 *   <li>the mail attribute, telling the tenant of a user: the {@code usernameAttribute}, unless the
 *   {@code mailAttribute} parameter of the condition is given. It must hold the address of the user, else the user is
 *   not protected.</li>
 * </ul>
 *
 * <p>Whether a matching LDAP entry flags the email depends on where it comes from:</p>
 * <ul>
 *   <li>from outside (no trusted attribute): it is flagged. Its addresses prove nothing, neither are they checked.</li>
 *   <li>from an authenticated user (SMTP AUTH, JMAP): not flagged when that user, or the user of the From address, is
 *   one of the matching users. Users may change their display name, and send under it from any address they can send
 *   from (an alias, a team mailbox), but not take the one of somebody else; a delegate sends under the name of the
 *   delegator from its address. SMTP ({@code verifyIdentity}) and JMAP check the authenticated user can send from the
 *   From address.</li>
 *   <li>sent by a mailet, or relayed by an authorized network, without user: not flagged when the user of the From
 *   address is one of the matching users.</li>
 * </ul>
 *
 * <p>The username of a matching user is read from the {@code usernameAttribute}, defaulting to the
 * {@code userIdAttribute}. At most {@value #MAX_HOMONYMS} matching users are listed and compared in memory; beyond,
 * LDAP is asked whether one of the (at most two) vouching users is among them.</p>
 */
public class LdapDisplayNameUsurpationDetector implements DisplayNameUsurpationDetector {
    private static final Logger LOGGER = LoggerFactory.getLogger(LdapDisplayNameUsurpationDetector.class);
    private static final String DISPLAY_NAME_ATTRIBUTE = "displayName";
    private static final EnumSet<Mapping.Type> USER_MAPPING_TYPES = EnumSet.of(Mapping.Type.Alias, Mapping.Type.Address,
        Mapping.Type.DomainAlias, Mapping.Type.Domain);
    private static final EnumSet<Mapping.Type> DOMAIN_MAPPING_TYPES = EnumSet.of(Mapping.Type.DomainAlias, Mapping.Type.Domain);
    // The matching users compared in memory with the users who can send from the sender
    @VisibleForTesting
    static final int MAX_HOMONYMS = 16;

    private final LDAPConnectionPool ldapConnectionPool;
    private final LdapRepositoryConfiguration configuration;
    private final RecipientRewriteTable recipientRewriteTable;
    private final String usernameAttribute;
    private final Predicate<Domain> isLocalDomain;
    private final String userBase;
    private final boolean userBaseOverridden;
    private final String mailAttribute;
    // The entries James considers as users: of the user object class, matching the extra filter
    private final Filter userFilter;

    // What the matcher condition overrides of usersrepository.xml
    public record ConditionOverrides(Optional<String> userBase, Optional<String> mailAttribute) {
    }

    public LdapDisplayNameUsurpationDetector(LDAPConnectionPool ldapConnectionPool, LdapRepositoryConfiguration configuration,
                                             RecipientRewriteTable recipientRewriteTable, ConditionOverrides overrides,
                                             Predicate<Domain> isLocalDomain) {
        this.isLocalDomain = isLocalDomain;
        this.ldapConnectionPool = ldapConnectionPool;
        this.configuration = configuration;
        this.recipientRewriteTable = recipientRewriteTable;
        this.usernameAttribute = configuration.getUsernameAttribute()
            .orElse(configuration.getUserIdAttribute());
        this.userBase = overrides.userBase().orElse(configuration.getUserBase());
        this.userBaseOverridden = overrides.userBase().isPresent();
        this.mailAttribute = overrides.mailAttribute().orElse(usernameAttribute);
        Filter objectClassFilter = Filter.createEqualityFilter("objectClass", configuration.getUserObjectClass());
        this.userFilter = Optional.ofNullable(configuration.getFilter())
            .map(LdapDisplayNameUsurpationDetector::parseFilter)
            .map(extraFilter -> Filter.createANDFilter(objectClassFilter, extraFilter))
            .orElse(objectClassFilter);
    }

    private static Filter parseFilter(String filter) {
        try {
            return Filter.create(filter);
        } catch (LDAPException e) {
            throw new IllegalArgumentException("Invalid LDAP filter in usersrepository.xml: " + filter, e);
        }
    }

    @Override
    public Publisher<MailAddress> suspiciousRecipients(Sender sender, Collection<MailAddress> recipients) {
        return Flux.defer(() -> Flux.fromIterable(suspiciousRecipientsBlocking(sender, recipients)));
    }

    private Collection<MailAddress> suspiciousRecipientsBlocking(Sender sender, Collection<MailAddress> recipients) {
        Filter nameFilter = nameFilter(sender);
        // Without virtual hosting, usernames are local parts
        Optional<Username> fromUser = sender.fromUser().flatMap(this::asLdapUsername);
        Origin origin = sender.origin();
        return switch (origin) {
            case Origin.External external -> matchInTheTenantsOfTheRecipients(recipients, nameFilter);
            case Origin.Authenticated authenticated -> matchAVouchedSender(recipients, nameFilter, authenticated.user().getDomainPart(),
                vouchingUsers(origin, fromUser, sender.from()));
            case Origin.Internal internal -> fromUser
                // The From address of a mail sent by a mailet (eg: a forward) may come from outside: its tenant is not searched,
                // else the matcher would tell a forwarding recipient whether a name exists in a tenant of its choice
                .map(user -> matchAVouchedSender(recipients, nameFilter, Optional.empty(), vouchingUsers(origin, fromUser, sender.from())))
                .orElseGet(() -> matchInTheTenantsOfTheRecipients(recipients, nameFilter));
        };
    }

    // No sender to vouch for: each recipient is flagged when its own tenant has a homonym. A recipient learns nothing
    // about the users of another tenant: the matcher can not be used as an oracle telling whether a name exists there.
    private Collection<MailAddress> matchInTheTenantsOfTheRecipients(Collection<MailAddress> recipients, Filter nameFilter) {
        if (!configuration.supportsVirtualHosting()) {
            return hasHomonym(createLdapFilter(nameFilter, ImmutableSet.of())) ? recipients : ImmutableList.of();
        }
        return Multimaps.index(recipients, MailAddress::getDomain)
            .asMap()
            .entrySet()
            .stream()
            .filter(domainRecipients -> hasHomonym(createLdapFilter(nameFilter, anchorDomains(domainRecipients.getKey()))))
            .flatMap(domainRecipients -> domainRecipients.getValue().stream())
            .collect(ImmutableList.toImmutableList());
    }

    // The sender is vouched for: the homonyms looked for are the users of its tenant and of the tenant of each recipient,
    // which is flagged separately.
    private Collection<MailAddress> matchAVouchedSender(Collection<MailAddress> recipients, Filter nameFilter, Optional<Domain> senderDomain,
                                                        Supplier<ImmutableSet<Username>> vouchingUsers) {
        if (!configuration.supportsVirtualHosting()) {
            return isSuspicious(createLdapFilter(nameFilter, ImmutableSet.of()), vouchingUsers)
                ? recipients : ImmutableList.of();
        }
        ImmutableSet<Domain> senderTenant = senderDomain.map(this::anchorDomains).orElse(ImmutableSet.of());
        return Multimaps.index(recipients, MailAddress::getDomain)
            .asMap()
            .entrySet()
            .stream()
            .filter(domainRecipients -> {
                ImmutableSet<Domain> tenants = ImmutableSet.<Domain>builder()
                    .addAll(senderTenant)
                    .addAll(anchorDomains(domainRecipients.getKey()))
                    .build();
                return isSuspicious(createLdapFilter(nameFilter, tenants), vouchingUsers);
            })
            .flatMap(domainRecipients -> domainRecipients.getValue().stream())
            .collect(ImmutableList.toImmutableList());
    }

    private boolean hasHomonym(Search displayNameFilter) {
        return !(searchHomonyms(displayNameFilter, 1) instanceof Homonyms.None);
    }

    // The users whose displayName matches: none, a few (listed), or too many to be listed
    private sealed interface Homonyms {
        record None() implements Homonyms {
        }

        record Few(ImmutableSet<String> usernames) implements Homonyms {
            boolean contains(Username user) {
                return usernames.contains(normalize(user.asString()));
            }
        }

        record Many() implements Homonyms {
        }
    }

    // The users whose matching display name does not flag the mail. None for a mail from outside. For an authenticated
    // user: that user, sending under its own name from any address (an alias, a team mailbox), and the user of the From
    // address, as SMTP and JMAP check the authenticated user can send from it (a delegation). For a mail relayed by an
    // authorized network or sent by a mailet: the user of the From address.
    // A From address that is not a valid username (eg: -alice@domain.tld) cannot be vouched for.
    private Supplier<ImmutableSet<Username>> vouchingUsers(Origin origin, Optional<Username> fromUser, Optional<MailAddress> from) {
        return switch (origin) {
            case Origin.External external -> ImmutableSet::of;
            case Origin.Authenticated authenticated -> () -> ImmutableSet.<Username>builder()
                .add(authenticated.user())
                .addAll(fromUser.stream().iterator())
                .build();
            // Resolved once, only when a homonym is found
            case Origin.Internal internal -> Suppliers.memoize(() -> ImmutableSet.<Username>builder()
                .addAll(fromUser.stream().iterator())
                .addAll(from.flatMap(this::aliasedUser).stream().iterator())
                .build());
        };
    }

    // The user an alias of a user, or an address of a domain alias, stands for: an address with aliases only, resolving to
    // a single address. A group, a forward, an alias of several users is not the address of a user (nor an alias of a
    // user forwarding elsewhere); a failure resolves nothing.
    private Optional<Username> aliasedUser(MailAddress address) {
        try {
            boolean onlyAliases = recipientRewriteTable.getStoredMappings(MappingSource.fromMailAddress(address))
                .asStream()
                .allMatch(mapping -> USER_MAPPING_TYPES.contains(mapping.getType()));
            if (!onlyAliases) {
                return Optional.empty();
            }
            List<MailAddress> resolved = recipientRewriteTable.getResolvedMappings(address.getLocalPart(), address.getDomain())
                .asStream()
                .flatMap(mapping -> mapping.asMailAddress().stream())
                .distinct()
                .collect(ImmutableList.toImmutableList());
            if (resolved.size() != 1) {
                return Optional.empty();
            }
            return asLdapUsername(Username.fromMailAddress(resolved.getFirst()));
        } catch (Exception e) {
            LOGGER.warn("Failed resolving the aliases of {}", address.asString(), e);
            return Optional.empty();
        }
    }

    // Without virtual hosting, the username of a user is the local part of its address, in a local domain only
    private Optional<Username> asLdapUsername(Username user) {
        if (configuration.supportsVirtualHosting()) {
            return Optional.of(user);
        }
        return user.getDomainPart()
            .filter(isLocalDomain)
            // A local part may be no valid username (eg: owner, refused by James without virtual hosting)
            .flatMap(domain -> parseUsername(() -> Username.of(user.getLocalPart())));
    }

    private boolean isSuspicious(Search search, Supplier<ImmutableSet<Username>> vouchingUserSupplier) {
        Homonyms homonyms = searchHomonyms(search, MAX_HOMONYMS);
        if (homonyms instanceof Homonyms.None) {
            return false;
        }
        ImmutableSet<Username> vouchingUsers = vouchingUserSupplier.get();
        return switch (homonyms) {
            case Homonyms.None none -> false;
            case Homonyms.Few few -> vouchingUsers.stream().noneMatch(few::contains);
            // Too many to be listed: LDAP is asked whether one of the vouching users is among them
            case Homonyms.Many many -> vouchingUsers.isEmpty()
                || !(searchHomonyms(search.and(usernameFilter(vouchingUsers.asList())), MAX_HOMONYMS) instanceof Homonyms.Few vouching
                    && vouchingUsers.stream().anyMatch(vouching::contains));
        };
    }

    private Filter usernameFilter(List<Username> users) {
        return Filter.createORFilter(users.stream()
            .map(user -> Filter.createEqualityFilter(usernameAttribute, user.asString()))
            .collect(ImmutableList.toImmutableList()));
    }

    // An LDAP search, under the base DNs of the tenants searched
    private record Search(Filter filter, ImmutableSet<String> bases) {
        Search and(Filter other) {
            return new Search(Filter.createANDFilter(filter, other), bases);
        }
    }

    private Homonyms searchHomonyms(Search search, int sizeLimit) {
        boolean found = false;
        ImmutableSet.Builder<String> usernames = ImmutableSet.builder();
        for (String base : search.bases()) {
            switch (searchHomonyms(base, search.filter(), sizeLimit)) {
                case Homonyms.None none -> { }
                case Homonyms.Many many -> {
                    return many;
                }
                case Homonyms.Few few -> {
                    found = true;
                    usernames.addAll(few.usernames());
                }
            }
        }
        ImmutableSet<String> all = usernames.build();
        if (!found) {
            return new Homonyms.None();
        }
        if (all.size() > sizeLimit) {
            return new Homonyms.Many();
        }
        return new Homonyms.Few(all);
    }

    private Homonyms searchHomonyms(String base, Filter filter, int sizeLimit) {
        SearchRequest request = new SearchRequest(base, SearchScope.SUB, filter, usernameAttribute);
        request.setSizeLimit(sizeLimit);
        try {
            List<SearchResultEntry> entries = ldapConnectionPool.search(request).getSearchEntries();
            if (entries.isEmpty()) {
                return new Homonyms.None();
            }
            // A malformed username in the LDAP entry cannot vouch for the sender
            return new Homonyms.Few(entries.stream()
                .map(entry -> Optional.ofNullable(entry.getAttributeValue(usernameAttribute)))
                .flatMap(Optional::stream)
                .flatMap(value -> parseUsername(() -> Username.of(value)).stream())
                .map(username -> normalize(username.asString()))
                .collect(ImmutableSet.toImmutableSet()));
        } catch (LDAPSearchException e) {
            if (e.getResultCode() == ResultCode.SIZE_LIMIT_EXCEEDED) {
                return new Homonyms.Many();
            }
            throw new RuntimeException("Failed searching LDAP for suspicious display name", e);
        }
    }

    private static String normalize(String username) {
        return username.toLowerCase(Locale.ROOT);
    }

    // Each token is a substring of the display name. A name of short words only (eg: "Li Wu") has no token: each of its
    // words is a whole word of the display name ("Eli Wuster" does not match), in any order. Its words holding
    // punctuation are also whole words as they are written: "O'Li" is no "O" and "Li" separated by spaces
    private static Filter nameFilter(Sender sender) {
        if (sender.displayNameTokens().isEmpty()) {
            Filter words = hasWholeWords(sender.displayNameWords());
            // No raw word (stop words only) would make an empty AND filter, matching every user
            boolean noOtherForm = sender.displayNameRawWords().isEmpty() || sender.displayNameRawWords().equals(sender.displayNameWords());
            if (noOtherForm) {
                return words;
            }
            return Filter.createORFilter(words, hasWholeWords(sender.displayNameRawWords()));
        }
        return Filter.createANDFilter(sender.displayNameTokens().stream()
            .map(token -> lookalikeAware(token, LdapDisplayNameUsurpationDetector::displayNameContains))
            .collect(ImmutableList.toImmutableList()));
    }

    private static Filter hasWholeWords(List<String> words) {
        return Filter.createANDFilter(words.stream()
            .map(word -> lookalikeAware(word, LdapDisplayNameUsurpationDetector::displayNameHasWord))
            .collect(ImmutableList.toImmutableList()));
    }

    private Search createLdapFilter(Filter nameFilter, ImmutableSet<Domain> tenantDomains) {
        return new Search(Filter.createANDFilter(Stream.of(
                Stream.of(userFilter, nameFilter),
                tenantFilter(tenantDomains).stream())
            .flatMap(filters -> filters)
            .collect(ImmutableList.toImmutableList())),
            bases(tenantDomains));
    }

    // The user base the condition gives is the only one searched. Else the users of a domain are under its base DN
    // (domains of usersrepository.xml), else under the user base; without tenant, all of them are searched
    private ImmutableSet<String> bases(ImmutableSet<Domain> tenantDomains) {
        if (userBaseOverridden) {
            return ImmutableSet.of(userBase);
        }
        if (!configuration.supportsVirtualHosting() || tenantDomains.isEmpty()) {
            return ImmutableSet.<String>builder()
                .add(userBase)
                .addAll(configuration.getPerDomainBaseDN().values())
                .build();
        }
        return tenantDomains.stream()
            .map(domain -> configuration.getPerDomainBaseDN().getOrDefault(domain, userBase))
            .collect(ImmutableSet.toImmutableSet());
    }

    // "Jоhn", its "о" being cyrillic, displays as "John": it is searched as it is written, or as it displays
    private static Filter lookalikeAware(String word, Function<String, Filter> filter) {
        Filter written = filter.apply(word);
        String lookalike = Homoglyphs.asciiLookalike(word);
        if (lookalike.equals(word)) {
            return written;
        }
        return Filter.createORFilter(written, filter.apply(lookalike));
    }

    // The display name is the word, starts with it, ends with it, or holds it, between spaces
    private static Filter displayNameHasWord(String word) {
        return Filter.createORFilter(
            Filter.createEqualityFilter(DISPLAY_NAME_ATTRIBUTE, word),
            Filter.createSubstringFilter(DISPLAY_NAME_ATTRIBUTE, word + " ", null, null),
            Filter.createSubstringFilter(DISPLAY_NAME_ATTRIBUTE, null, null, " " + word),
            Filter.createSubstringFilter(DISPLAY_NAME_ATTRIBUTE, null, new String[]{" " + word + " "}, null));
    }

    private static Filter displayNameContains(String value) {
        return Filter.createSubstringFilter(DISPLAY_NAME_ATTRIBUTE, null, new String[]{value}, null);
    }

    // Users are not defined in an alias domain: a domain that is a domain alias, or a domain mapping, is replaced
    // by the domain it maps to (a single mapping is followed), where its users are defined
    private ImmutableSet<Domain> anchorDomains(Domain domain) {
        ImmutableSet<Domain> targets = domainMappingTargets(domain);
        if (targets.isEmpty()) {
            return ImmutableSet.of(domain);
        }
        return targets;
    }

    private ImmutableSet<Domain> domainMappingTargets(Domain domain) {
        try {
            return recipientRewriteTable.getStoredMappings(MappingSource.fromDomain(domain)).asStream()
                .filter(mapping -> DOMAIN_MAPPING_TYPES.contains(mapping.getType()))
                .flatMap(mapping -> parseDomain(mapping.getMappingValue()).stream())
                .collect(ImmutableSet.toImmutableSet());
        } catch (RecipientRewriteTableException e) {
            LOGGER.warn("Failed resolving the domain mappings of {}", domain.asString(), e);
            return ImmutableSet.of();
        }
    }

    private static Optional<Domain> parseDomain(String value) {
        try {
            return Optional.of(Domain.of(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // Without virtual hosting, there is a single tenant
    private Optional<Filter> tenantFilter(ImmutableSet<Domain> tenantDomains) {
        if (!configuration.supportsVirtualHosting() || tenantDomains.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Filter.createORFilter(tenantDomains.stream()
            .map(domain -> Filter.createSubstringFilter(mailAttribute, null, null, "@" + domain.asString()))
            .collect(ImmutableList.toImmutableList())));
    }

    private static Optional<Username> parseUsername(Supplier<Username> parser) {
        try {
            return Optional.of(parser.get());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

}
