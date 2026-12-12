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

package com.linagora.tmail.twp;

import java.io.FileNotFoundException;
import java.util.Optional;

import org.apache.commons.configuration2.Configuration;
import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.utils.PropertiesProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads {@code twp.properties}, the optional file shared by the Twake Workplace extensions. The keys of each extension
 * start with its own prefix.
 */
public class TWPExtensionConfiguration {
    private static final Logger LOGGER = LoggerFactory.getLogger(TWPExtensionConfiguration.class);
    private static final String TWP = "twp";
    private static final String SPACE = "space";
    private static final String MAIL_USAGE = "mailUsage";
    private static final String QUOTA_STATES = "quotaStates";

    /**
     * The {@code space.*} keys, without their prefix. Read from the deprecated {@code space.properties}, whose keys
     * have no prefix, when {@code twp.properties} has none.
     */
    public static Optional<Configuration> space(PropertiesProvider propertiesProvider) throws ConfigurationException {
        Optional<Configuration> space = section(propertiesProvider, SPACE);
        if (space.isPresent()) {
            return space;
        }
        return read(propertiesProvider, SPACE);
    }

    /**
     * Apart from {@link #space}, which is called several times at startup. Once ignored, the deprecated file is not even
     * loaded, so that a stale content, like a reference to a removed environment variable, can not prevent startup.
     */
    public static void warnAboutDeprecatedSpaceProperties(PropertiesProvider propertiesProvider) throws ConfigurationException {
        if (section(propertiesProvider, SPACE).isEmpty() && read(propertiesProvider, SPACE).isPresent()) {
            LOGGER.warn("space.properties is deprecated: move its keys to twp.properties, with the 'space.' prefix");
        }
    }

    /** The {@code mailUsage.*} keys, without their prefix. */
    public static Optional<Configuration> mailUsage(PropertiesProvider propertiesProvider) throws ConfigurationException {
        return section(propertiesProvider, MAIL_USAGE);
    }

    /** The {@code quotaStates.*} keys, without their prefix. */
    public static Optional<Configuration> quotaStates(PropertiesProvider propertiesProvider) throws ConfigurationException {
        return section(propertiesProvider, QUOTA_STATES);
    }

    private static Optional<Configuration> section(PropertiesProvider propertiesProvider, String prefix) throws ConfigurationException {
        return read(propertiesProvider, TWP)
            .map(configuration -> configuration.subset(prefix))
            .filter(section -> !section.isEmpty());
    }

    /** Both files are optional, even with {@code james.fail.on.missing.configuration}: one replaces the other. */
    private static Optional<Configuration> read(PropertiesProvider propertiesProvider, String file) throws ConfigurationException {
        try {
            return Optional.of(propertiesProvider.getConfiguration(file));
        } catch (FileNotFoundException | PropertiesProvider.MissingConfigurationFile e) {
            return Optional.empty();
        }
    }
}
