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

import java.net.URI;
import java.util.Locale;
import java.util.Optional;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;

/**
 * The host of the user's Twake Workplace instance, e.g. {@code alice.workplace.example}.
 */
public record Workspace(String host) {
    public static Optional<Workspace> fromAttributeValue(String value) {
        return Optional.ofNullable(value)
            .map(String::trim)
            .filter(trimmed -> !trimmed.isEmpty())
            .flatMap(Workspace::extractHost)
            .map(host -> new Workspace(host.toLowerCase(Locale.US)));
    }

    private static Optional<String> extractHost(String value) {
        if (!value.contains("://")) {
            return Optional.of(value);
        }
        try {
            return Optional.ofNullable(URI.create(value).getHost());
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public Workspace {
        Preconditions.checkArgument(!Strings.isNullOrEmpty(host), "Workspace host must not be empty");
    }
}
