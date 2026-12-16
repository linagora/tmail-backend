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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HomoglyphsTest {
    @ParameterizedTest
    @CsvSource({
        "\u0430, a",
        "\u0435, e",
        "\u043E, o",
        "\u0440, p",
        "\u0441, c",
        "\u0443, y",
        "\u0445, x",
        "\u0455, s",
        "\u0456, i",
        "\u0458, j",
        "\u0501, d",
        "\u051B, q",
        "\u051D, w",
        "\u04BB, h",
        "\u04CF, l",
        "\u04AF, y",
        "\u043A, k",
        "\u0410, A",
        "\u0412, B",
        "\u0415, E",
        "\u041A, K",
        "\u041C, M",
        "\u041D, H",
        "\u041E, O",
        "\u0420, P",
        "\u0421, C",
        "\u0422, T",
        "\u0425, X",
        "\u0405, S",
        "\u0406, I",
        "\u0408, J",
        "\u04AE, Y",
        "\u051A, Q",
        "\u051C, W",
        "\u04C0, I",
        "\u03B1, a",
        "\u03BF, o",
        "\u03BD, v",
        "\u03C1, p",
        "\u03C5, u",
        "\u03B9, i",
        "\u03BA, k",
        "\u0391, A",
        "\u0392, B",
        "\u0395, E",
        "\u0396, Z",
        "\u0397, H",
        "\u0399, I",
        "\u039A, K",
        "\u039C, M",
        "\u039D, N",
        "\u039F, O",
        "\u03A1, P",
        "\u03A4, T",
        "\u03A5, Y",
        "\u03A7, X",
        "\u0131, i"})
    void shouldMapALetterLookingLikeAnAsciiOne(String letter, String ascii) {
        assertThat(Homoglyphs.asciiLookalike("x" + letter)).isEqualTo("x" + ascii);
    }

    @Test
    void shouldMapAnArmenianO() {
        assertThat(Homoglyphs.asciiLookalike("J\u0585hn")).isEqualTo("John");
    }

    @Test
    void shouldMapFullwidthLetters() {
        assertThat(Homoglyphs.asciiLookalike("\uFF2A\uFF4F\uFF48\uFF4E")).isEqualTo("John");
    }

    @Test
    void shouldKeepAccentedLetters() {
        assertThat(Homoglyphs.asciiLookalike("J\u00E9r\u00F4me")).isEqualTo("J\u00E9r\u00F4me");
    }

    @Test
    void shouldKeepAsciiTokens() {
        assertThat(Homoglyphs.asciiLookalike("Bill")).isEqualTo("Bill");
    }
}
