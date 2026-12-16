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

import java.text.Normalizer;

import com.google.common.collect.ImmutableMap;

/**
 * Characters displayed like ASCII letters: compatibility forms (fullwidth, mathematical alphanumerics, ligatures),
 * folded by NFKC, and the cyrillic and greek letters looking like latin ones.
 */
final class Homoglyphs {
    private static final ImmutableMap<Integer, Character> LOOKALIKES = ImmutableMap.<Integer, Character>builder()
        // Cyrillic
        .put((int) 'а', 'a').put((int) 'е', 'e').put((int) 'о', 'o').put((int) 'р', 'p').put((int) 'с', 'c')
        .put((int) 'у', 'y').put((int) 'х', 'x').put((int) 'ѕ', 's').put((int) 'і', 'i').put((int) 'ј', 'j')
        .put((int) 'ԁ', 'd').put((int) 'ԛ', 'q').put((int) 'ԝ', 'w').put((int) 'һ', 'h').put((int) 'ӏ', 'l')
        .put((int) 'ү', 'y').put((int) 'к', 'k')
        .put((int) 'А', 'A').put((int) 'В', 'B').put((int) 'Е', 'E').put((int) 'К', 'K').put((int) 'М', 'M')
        .put((int) 'Н', 'H').put((int) 'О', 'O').put((int) 'Р', 'P').put((int) 'С', 'C').put((int) 'Т', 'T')
        .put((int) 'Х', 'X').put((int) 'Ѕ', 'S').put((int) 'І', 'I').put((int) 'Ј', 'J').put((int) 'Ү', 'Y')
        .put((int) 'Ԛ', 'Q').put((int) 'Ԝ', 'W').put((int) 'Ӏ', 'I')
        // Greek
        .put((int) 'α', 'a').put((int) 'ο', 'o').put((int) 'ν', 'v').put((int) 'ρ', 'p').put((int) 'υ', 'u')
        .put((int) 'ι', 'i').put((int) 'κ', 'k')
        .put((int) 'Α', 'A').put((int) 'Β', 'B').put((int) 'Ε', 'E').put((int) 'Ζ', 'Z').put((int) 'Η', 'H')
        .put((int) 'Ι', 'I').put((int) 'Κ', 'K').put((int) 'Μ', 'M').put((int) 'Ν', 'N').put((int) 'Ο', 'O')
        .put((int) 'Ρ', 'P').put((int) 'Τ', 'T').put((int) 'Υ', 'Y').put((int) 'Χ', 'X')
        // Latin
        .put((int) 'ı', 'i')
        .build();

    private Homoglyphs() {
    }

    /**
     * @return the token as it displays: its characters looking like ASCII letters replaced by these letters
     */
    static String asciiLookalike(String token) {
        if (token.chars().allMatch(c -> c < 128)) {
            return token;
        }
        StringBuilder lookalike = new StringBuilder();
        Normalizer.normalize(token, Normalizer.Form.NFKC)
            .codePoints()
            .forEach(codePoint -> {
                Character letter = LOOKALIKES.get(codePoint);
                if (letter != null) {
                    lookalike.append(letter);
                } else {
                    lookalike.appendCodePoint(codePoint);
                }
            });
        return lookalike.toString();
    }
}
