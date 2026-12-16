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
import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.text.SpoofChecker;

/**
 * Characters displayed like ASCII letters: compatibility forms (fullwidth, mathematical alphanumerics, ligatures),
 * folded by NFKC, and the letters of other scripts confusable with latin ones, as the Unicode confusables data tells
 * (UTS #39 skeleton: cyrillic, greek, armenian, cherokee...).
 */
final class Homoglyphs {
    private static final SpoofChecker SPOOF_CHECKER = new SpoofChecker.Builder().build();
    // The skeleton of these is not an ASCII letter (eg: the one of к and κ is ĸ), or not the one they look like
    private static final ImmutableMap<Integer, String> OVERRIDES = ImmutableMap.of(
        (int) 'к', "k", // cyrillic ka
        (int) 'κ', "k", // greek kappa
        (int) 'Ԛ', "Q", // cyrillic qa
        (int) 'ӏ', "l"); // cyrillic small palochka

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
            .forEach(codePoint -> lookalike.append(asciiLookalike(codePoint)));
        return lookalike.toString();
    }

    // The skeleton of a character, when made of ASCII letters: a letter with a diacritic is kept, as it displays so
    private static String asciiLookalike(int codePoint) {
        String character = Character.toString(codePoint);
        if (codePoint < 128) {
            return character;
        }
        String override = OVERRIDES.get(codePoint);
        if (override != null) {
            return override;
        }
        String skeleton = SPOOF_CHECKER.getSkeleton(character);
        if (!isAsciiLetters(skeleton)) {
            return character;
        }
        if (looksLikeCapitalI(codePoint, skeleton)) {
            return "I";
        }
        return skeleton;
    }

    private static boolean isAsciiLetters(String skeleton) {
        boolean asciiLetters = skeleton.chars().allMatch(c -> c < 128 && Character.isLetter(c));
        return !skeleton.isEmpty() && asciiLetters;
    }

    // The skeleton of I is l: an upper case letter looking like it stays I
    private static boolean looksLikeCapitalI(int codePoint, String skeleton) {
        boolean upperCase = UCharacter.isUUppercase(codePoint);
        return skeleton.equals("l") && upperCase;
    }
}
