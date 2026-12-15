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

package com.linagora.tmail.imap.label;

import java.io.IOException;

import org.apache.james.imap.encode.ImapResponseComposer;
import org.apache.james.imap.encode.ImapResponseEncoder;

import com.linagora.tmail.imap.TMailImapStrings;
import com.linagora.tmail.james.jmap.model.Label;

import scala.jdk.javaapi.OptionConverters;

/**
 * {@code * X-TMAIL-LABEL <string id> <string displayName> <nstring color> <string keyword> <nstring description> <READ-ONLY / READ-WRITE>}
 */
public class LabelResponseEncoder implements ImapResponseEncoder<LabelResponse> {
    public static final String READ_ONLY = "READ-ONLY";
    public static final String READ_WRITE = "READ-WRITE";

    @Override
    public Class<LabelResponse> acceptableMessages() {
        return LabelResponse.class;
    }

    @Override
    public void encode(LabelResponse response, ImapResponseComposer composer) throws IOException {
        Label label = response.label();
        composer.untagged();
        composer.message(TMailLabelImapPackage.CAPABILITY);
        TMailImapStrings.string(composer, label.id().serialize());
        TMailImapStrings.string(composer, label.displayName().value());
        TMailImapStrings.nstring(composer, OptionConverters.toJava(label.color()).map(color -> color.value()));
        TMailImapStrings.string(composer, label.keyword());
        TMailImapStrings.nstring(composer, OptionConverters.toJava(label.description()));
        composer.message(label.readOnly() ? READ_ONLY : READ_WRITE);
        composer.end();
    }
}
