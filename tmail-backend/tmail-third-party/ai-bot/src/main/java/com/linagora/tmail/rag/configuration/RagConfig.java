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

package com.linagora.tmail.rag.configuration;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.Objects;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import com.linagora.tmail.rag.utils.Partition;

public class RagConfig {
    public static final String AUTHORIZATION_TOKEN_PARAMETER_NAME = "openrag.token";
    public static final String TRUST_ALL_CERTIFICATES_PARAMETER_NAME = "openrag.ssl.trust.all.certs";
    public static final String BASE_URL_PARAMETER_NAME = "openrag.url";
    public static final String PARTITION_PATTERN_PARAMETER_NAME = "openrag.partition.pattern";
    public static final String DEFAULT_PARTITION_PATTERN = "{localPart}.twake.{domainName}";
    public static final String PARTITION_FALLBACK_PATTERN_PARAMETER_NAME = "openrag.partition.fallback.pattern";
    public static final String PARTITION_WORKSPACE_ATTRIBUTE_PARAMETER_NAME = "openrag.partition.workspace.ldap.attribute";
    public static final String DEFAULT_PARTITION_WORKSPACE_ATTRIBUTE = "twakeWorkspaceUrl";

    private final String authorizationToken;
    private final Optional<URL> baseURLOpt;
    private final boolean trustAllCertificates;
    private final String partitionPattern;
    private final String partitionFallbackPattern;
    private final String partitionWorkspaceAttribute;

    public RagConfig(String authorizationToken, boolean trustAllCertificates, Optional<URL> baseURLOpt, String partitionPattern) {
        this(authorizationToken, trustAllCertificates, baseURLOpt, partitionPattern, DEFAULT_PARTITION_PATTERN, DEFAULT_PARTITION_WORKSPACE_ATTRIBUTE);
    }

    public RagConfig(String authorizationToken, boolean trustAllCertificates, Optional<URL> baseURLOpt, String partitionPattern,
                     String partitionFallbackPattern, String partitionWorkspaceAttribute) {
        Preconditions.checkNotNull(authorizationToken);
        Preconditions.checkNotNull(trustAllCertificates);
        Preconditions.checkNotNull(baseURLOpt);
        Preconditions.checkNotNull(partitionPattern);
        Preconditions.checkNotNull(partitionFallbackPattern);
        Preconditions.checkNotNull(partitionWorkspaceAttribute);

        this.authorizationToken = authorizationToken;
        this.baseURLOpt = baseURLOpt;
        this.trustAllCertificates = trustAllCertificates;
        this.partitionPattern = partitionPattern;
        this.partitionFallbackPattern = partitionFallbackPattern;
        this.partitionWorkspaceAttribute = partitionWorkspaceAttribute;
    }

    public static RagConfig from(Configuration configuration) throws IllegalArgumentException {
        String tokenParam = Optional.ofNullable(configuration.getString(AUTHORIZATION_TOKEN_PARAMETER_NAME, null))
            .orElseThrow(() ->  new IllegalArgumentException("No value for " + AUTHORIZATION_TOKEN_PARAMETER_NAME + " parameter was provided."));
        boolean trustAllCertificatesParam = configuration.getBoolean(TRUST_ALL_CERTIFICATES_PARAMETER_NAME, false);

        String baseUrlParam = Optional.ofNullable(configuration.getString(BASE_URL_PARAMETER_NAME,null))
            .orElseThrow(() ->  new IllegalArgumentException("No value for " + BASE_URL_PARAMETER_NAME + " parameter was provided."));
        String partitionPattern = readString(configuration, PARTITION_PATTERN_PARAMETER_NAME, DEFAULT_PARTITION_PATTERN);
        if (!Partition.isWorkspacePattern(partitionPattern) && !Partition.isAddressPattern(partitionPattern)) {
            throw new IllegalArgumentException("The partition pattern must contain either the {workspace} placeholder or both " +
                "{domainName} and {localPart} placeholders. Current pattern: " + partitionPattern);
        }
        String partitionFallbackPattern = readString(configuration, PARTITION_FALLBACK_PATTERN_PARAMETER_NAME, DEFAULT_PARTITION_PATTERN);
        if (Partition.isWorkspacePattern(partitionFallbackPattern) || !Partition.isAddressPattern(partitionFallbackPattern)) {
            throw new IllegalArgumentException("The partition fallback pattern must contain {domainName} and {localPart} placeholders " +
                "but not {workspace}. Current fallback pattern: " + partitionFallbackPattern);
        }
        String partitionWorkspaceAttribute = readString(configuration, PARTITION_WORKSPACE_ATTRIBUTE_PARAMETER_NAME, DEFAULT_PARTITION_WORKSPACE_ATTRIBUTE);
        Optional<URL> baseURLOpt = Optional.ofNullable(baseUrlParam)
            .filter(baseUrlString -> !Strings.isNullOrEmpty(baseUrlString))
            .flatMap(RagConfig::baseURLStringToURL);

        return new RagConfig(tokenParam, trustAllCertificatesParam, baseURLOpt, partitionPattern,
            partitionFallbackPattern, partitionWorkspaceAttribute);
    }

    private static String readString(Configuration configuration, String parameterName, String defaultValue) {
        return Optional.ofNullable(configuration.getString(parameterName, null))
            .filter(value -> !Strings.isNullOrEmpty(value))
            .orElse(defaultValue);
    }

    private static Optional<URL> baseURLStringToURL(String baseUrlString) {
        try {
            return Optional.of(URI.create(baseUrlString).toURL());
        } catch (MalformedURLException e) {
            throw new RuntimeException("Invalid RAG API base URL", e);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RagConfig that = (RagConfig) o;
        return Objects.equals(authorizationToken, that.authorizationToken) &&
            Objects.equals(trustAllCertificates, that.trustAllCertificates) &&
            Objects.equals(partitionPattern, that.partitionPattern) &&
            Objects.equals(partitionFallbackPattern, that.partitionFallbackPattern) &&
            Objects.equals(partitionWorkspaceAttribute, that.partitionWorkspaceAttribute) &&
            Objects.equals(Optional.ofNullable(baseURLOpt).map(opt -> opt.map(URL::toString)),
                Optional.ofNullable(that.baseURLOpt).map(opt -> opt.map(URL::toString)));
    }

    @Override
    public int hashCode() {
        return Objects.hash(authorizationToken, trustAllCertificates,
            Optional.ofNullable(baseURLOpt).map(opt -> opt.map(URL::toString)), partitionPattern,
            partitionFallbackPattern, partitionWorkspaceAttribute);
    }

    public String getAuthorizationToken() {
        return authorizationToken;
    }

    public Optional<URL> getBaseURLOpt() {
        return baseURLOpt;
    }

    public boolean getTrustAllCertificates() {
        return trustAllCertificates;
    }

    public String getPartitionPattern() {
        return partitionPattern;
    }

    public String getPartitionFallbackPattern() {
        return partitionFallbackPattern;
    }

    public String getPartitionWorkspaceAttribute() {
        return partitionWorkspaceAttribute;
    }

    public boolean usesWorkspacePartition() {
        return Partition.isWorkspacePattern(partitionPattern);
    }
}
