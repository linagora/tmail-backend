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

package com.linagora.tmail.scribe;

/**
 * The body a client sent to the Scribe relay is not a chat completion request that the relay can name the user in.
 */
public class InvalidChatCompletionRequestException extends RuntimeException {
    public InvalidChatCompletionRequestException(String message) {
        super(message);
    }

    public InvalidChatCompletionRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
