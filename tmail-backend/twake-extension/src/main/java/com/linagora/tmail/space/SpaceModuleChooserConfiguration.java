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

package com.linagora.tmail.space;

import org.apache.commons.configuration2.ex.ConfigurationException;
import org.apache.james.utils.PropertiesProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.linagora.tmail.twp.TWPExtensionConfiguration;

/** The space extension is loaded when {@code twp.properties} says {@code space.enabled=true}. */
public record SpaceModuleChooserConfiguration(boolean enabled) {
    private static final Logger LOGGER = LoggerFactory.getLogger(SpaceModuleChooserConfiguration.class);
    private static final boolean SPACE_DISABLED = false;

    public static SpaceModuleChooserConfiguration parse(PropertiesProvider propertiesProvider) throws ConfigurationException {
        TWPExtensionConfiguration.warnAboutDeprecatedSpaceProperties(propertiesProvider);
        boolean enabled = TWPExtensionConfiguration.space(propertiesProvider)
            .map(configuration -> configuration.getBoolean("enabled", SPACE_DISABLED))
            .orElse(SPACE_DISABLED);
        LOGGER.info("Twake Space module is {}.", enabled ? "enabled" : "disabled");
        return new SpaceModuleChooserConfiguration(enabled);
    }
}
