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


package com.linagora.tmail.common;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import io.restassured.RestAssured;
import io.restassured.filter.log.RequestLoggingFilter;
import io.restassured.filter.log.ResponseLoggingFilter;

/**
 * RestAssured keeps its state in static fields, shared by every test class of a reused surefire fork. Once a test enabled
 * the logging of requests if validation fails, logging filters - each one buffering in memory every request body it
 * sees - pile up on the static request specification, which each new RequestSpecBuilder merges, test after test.
 *
 * Auto-detected (junit.jupiter.extensions.autodetection.enabled) by the JMAP integration test modules.
 */
public class ResetRestAssuredExtension implements AfterEachCallback, AfterAllCallback {
    @Override
    public void afterEach(ExtensionContext context) {
        if (RestAssured.requestSpecification != null) {
            RestAssured.requestSpecification
                .noFiltersOfType(RequestLoggingFilter.class)
                .noFiltersOfType(ResponseLoggingFilter.class);
        }
    }

    @Override
    public void afterAll(ExtensionContext context) {
        RestAssured.reset();
    }
}
