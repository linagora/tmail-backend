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
 *                                                                  *
 *  This file was taken and adapted from the Apache James project.  *
 *                                                                  *
 *  https://james.apache.org                                        *
 *                                                                  *
 *  It was originally licensed under the Apache V2 license.         *
 *                                                                  *
 *  http://www.apache.org/licenses/LICENSE-2.0                      *
 ********************************************************************/

/**
 * This class is copied & adapted from {@link org.apache.james.mailbox.opensearch.DefaultMailboxMappingFactory}
 */

package com.linagora.tmail.mailbox.opensearch;

import static org.apache.james.backends.opensearch.IndexCreationFactory.ASCII_FOLDING_PRESERVE_ORIGINAL;
import static org.apache.james.backends.opensearch.IndexCreationFactory.CASE_INSENSITIVE;
import static org.apache.james.backends.opensearch.IndexCreationFactory.KEEP_MAIL_AND_URL;
import static org.apache.james.backends.opensearch.IndexCreationFactory.KEEP_MAIL_AND_URL_FOLDING;
import static org.apache.james.backends.opensearch.IndexCreationFactory.KEYWORD;
import static org.apache.james.backends.opensearch.IndexCreationFactory.RAW;
import static org.apache.james.backends.opensearch.IndexCreationFactory.STANDARD_FOLDING;

import java.util.Map;
import java.util.Optional;

import jakarta.inject.Inject;

import org.apache.james.backends.opensearch.OpenSearchConfiguration;
import org.apache.james.mailbox.opensearch.MailboxMappingFactory;
import org.apache.james.mailbox.opensearch.OpenSearchMailboxConfiguration;
import org.apache.james.mailbox.opensearch.json.JsonMessageConstants;
import org.opensearch.client.opensearch._types.analysis.Analyzer;
import org.opensearch.client.opensearch._types.analysis.AsciiFoldingTokenFilter;
import org.opensearch.client.opensearch._types.analysis.CustomAnalyzer;
import org.opensearch.client.opensearch._types.analysis.CustomNormalizer;
import org.opensearch.client.opensearch._types.analysis.ElisionTokenFilter;
import org.opensearch.client.opensearch._types.analysis.NGramTokenizer;
import org.opensearch.client.opensearch._types.analysis.Normalizer;
import org.opensearch.client.opensearch._types.analysis.StemmerTokenFilter;
import org.opensearch.client.opensearch._types.analysis.StopTokenFilter;
import org.opensearch.client.opensearch._types.analysis.TokenChar;
import org.opensearch.client.opensearch._types.analysis.TokenFilter;
import org.opensearch.client.opensearch._types.analysis.TokenFilterDefinition;
import org.opensearch.client.opensearch._types.analysis.Tokenizer;
import org.opensearch.client.opensearch._types.analysis.TokenizerDefinition;
import org.opensearch.client.opensearch._types.mapping.BooleanProperty;
import org.opensearch.client.opensearch._types.mapping.DateProperty;
import org.opensearch.client.opensearch._types.mapping.DynamicMapping;
import org.opensearch.client.opensearch._types.mapping.KeywordProperty;
import org.opensearch.client.opensearch._types.mapping.LongNumberProperty;
import org.opensearch.client.opensearch._types.mapping.NestedProperty;
import org.opensearch.client.opensearch._types.mapping.ObjectProperty;
import org.opensearch.client.opensearch._types.mapping.Property;
import org.opensearch.client.opensearch._types.mapping.RoutingField;
import org.opensearch.client.opensearch._types.mapping.TextProperty;
import org.opensearch.client.opensearch._types.mapping.TypeMapping;
import org.opensearch.client.opensearch.indices.IndexSettings;
import org.opensearch.client.opensearch.indices.IndexSettingsAnalysis;

import com.google.common.collect.ImmutableMap;

public class TmailMailboxMappingFactory implements MailboxMappingFactory {
    private static final String STANDARD = "standard";
    private static final String FRENCH = "french";
    private static final String FRENCH_FOLDING = "french_folding";
    private static final String FRENCH_ELISION = "french_elision";
    private static final String FRENCH_STOP = "french_stop";
    private static final String FRENCH_STEMMER = "french_stemmer";
    private static final Map<String, String> FOLDING_ANALYZERS = ImmutableMap.of(
        KEEP_MAIL_AND_URL, KEEP_MAIL_AND_URL_FOLDING,
        STANDARD, STANDARD_FOLDING,
        FRENCH, FRENCH_FOLDING);
    private static final String SIMPLE = "simple";
    private static final String NGRAM = "ngram";
    private static final String NGRAM_ANALYZER = "ngram_analyzer";
    private static final String FILENAME_ANALYZER = "filename_analyzer";
    private static final String NGRAM_TOKENIZER = "ngram_tokenizer";
    private static final String WHITESPACE_TOKENIZER = "whitespace";
    private static final String LOWERCASE = "lowercase";
    private static final String ASCIIFOLDING = "asciifolding";
    private static final String WORD_DELIMITER_GRAPH = "word_delimiter_graph";
    private static final int DEFAULT_MAX_NGRAM_DIFF = 4;
    private static final int DEFAULT_MIN_NGRAM = 2;
    private static final int DEFAULT_MAX_NGRAM = 6;

    private final OpenSearchConfiguration openSearchConfiguration;
    private final TmailOpenSearchMailboxConfiguration tmailOpenSearchMailboxConfiguration;
    private final boolean accentFolding;

    @Inject
    public TmailMailboxMappingFactory(OpenSearchConfiguration openSearchConfiguration,
                                      OpenSearchMailboxConfiguration openSearchMailboxConfiguration,
                                      TmailOpenSearchMailboxConfiguration tmailOpenSearchMailboxConfiguration) {
        this.openSearchConfiguration = openSearchConfiguration;
        this.tmailOpenSearchMailboxConfiguration = tmailOpenSearchMailboxConfiguration;
        this.accentFolding = openSearchMailboxConfiguration.isAccentFolding();
    }

    public TmailMailboxMappingFactory(OpenSearchConfiguration openSearchConfiguration, TmailOpenSearchMailboxConfiguration tmailOpenSearchMailboxConfiguration) {
        this(openSearchConfiguration, OpenSearchMailboxConfiguration.DEFAULT_CONFIGURATION, tmailOpenSearchMailboxConfiguration);
    }

    @Override
    public TypeMapping getMappingContent() {
        return new TypeMapping.Builder()
            .dynamic(DynamicMapping.Strict)
            .routing(new RoutingField.Builder()
                .required(true)
                .build())
            .properties(generateProperties())
            .build();
    }

    private Map<String, Property> generateProperties() {
        return new ImmutableMap.Builder<String, Property>()
            .put(JsonMessageConstants.MESSAGE_ID, new Property.Builder()
                .keyword(new KeywordProperty.Builder().store(true).build())
                .build())
            .put(JsonMessageConstants.THREAD_ID, new Property.Builder()
                .keyword(new KeywordProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.UID, new Property.Builder()
                .long_(new LongNumberProperty.Builder().store(true).build())
                .build())
            .put(JsonMessageConstants.MODSEQ, new Property.Builder()
                .long_(new LongNumberProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.SIZE, new Property.Builder()
                .long_(new LongNumberProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_ANSWERED, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_DELETED, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_DRAFT, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_FLAGGED, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_RECENT, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.IS_UNREAD, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.DATE, new Property.Builder()
                .date(new DateProperty.Builder()
                    .format("uuuu-MM-dd'T'HH:mm:ssX||uuuu-MM-dd'T'HH:mm:ssXXX||uuuu-MM-dd'T'HH:mm:ssXXXXX")
                    .build())
                .build())
            .put(JsonMessageConstants.SENT_DATE, new Property.Builder()
                .date(new DateProperty.Builder()
                    .format("uuuu-MM-dd'T'HH:mm:ssX||uuuu-MM-dd'T'HH:mm:ssXXX||uuuu-MM-dd'T'HH:mm:ssXXXXX")
                    .build())
                .build())
            .put(JsonMessageConstants.SAVE_DATE, new Property.Builder()
                .date(new DateProperty.Builder()
                    .format("uuuu-MM-dd'T'HH:mm:ssX||uuuu-MM-dd'T'HH:mm:ssXXX||uuuu-MM-dd'T'HH:mm:ssXXXXX")
                    .build())
                .build())
            .put(JsonMessageConstants.USER_FLAGS, new Property.Builder()
                .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                .build())
            .put(JsonMessageConstants.MEDIA_TYPE, new Property.Builder()
                .keyword(new KeywordProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.SUBTYPE, new Property.Builder()
                .keyword(new KeywordProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.FROM, new Property.Builder()
                .object(new ObjectProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.EMailer.NAME, new Property.Builder()
                            .text(text(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.DOMAIN, new Property.Builder()
                            .text(new TextProperty.Builder()
                                .analyzer(SIMPLE)
                                .searchAnalyzer(KEYWORD)
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.ADDRESS, new Property.Builder()
                            .text(text(STANDARD)
                                .searchAnalyzer(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build()
                    ))
                    .build())
                .build())
            .put(JsonMessageConstants.HEADERS, new Property.Builder()
                .nested(new NestedProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.HEADER.NAME, new Property.Builder()
                            .keyword(new KeywordProperty.Builder().build())
                            .build(),
                        JsonMessageConstants.HEADER.VALUE, new Property.Builder()
                            .text(text(KEEP_MAIL_AND_URL).build())
                            .build()
                    ))
                    .build())
                .build())
            .put(JsonMessageConstants.SUBJECT, new Property.Builder()
                .text(text(KEEP_MAIL_AND_URL)
                    .fields(getSubjectFieds())
                    .build())
                .build())
            .put(JsonMessageConstants.TO, new Property.Builder()
                .object(new ObjectProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.EMailer.NAME, new Property.Builder()
                            .text(text(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.DOMAIN, new Property.Builder()
                            .text(new TextProperty.Builder()
                                .analyzer(SIMPLE)
                                .searchAnalyzer(KEYWORD)
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.ADDRESS, new Property.Builder()
                            .text(text(STANDARD)
                                .searchAnalyzer(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build()
                    ))
                    .build())
                .build())
            .put(JsonMessageConstants.CC, new Property.Builder()
                .object(new ObjectProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.EMailer.NAME, new Property.Builder()
                            .text(text(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.DOMAIN, new Property.Builder()
                            .text(new TextProperty.Builder()
                                .analyzer(SIMPLE)
                                .searchAnalyzer(KEYWORD)
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.ADDRESS, new Property.Builder()
                            .text(text(STANDARD)
                                .searchAnalyzer(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build()
                    ))
                    .build())
                .build())
            .put(JsonMessageConstants.BCC, new Property.Builder()
                .object(new ObjectProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.EMailer.NAME, new Property.Builder()
                            .text(text(KEEP_MAIL_AND_URL).build())
                            .build(),
                        JsonMessageConstants.EMailer.DOMAIN, new Property.Builder()
                            .text(new TextProperty.Builder()
                                .analyzer(SIMPLE)
                                .searchAnalyzer(KEYWORD)
                                .build())
                            .build(),
                        JsonMessageConstants.EMailer.ADDRESS, new Property.Builder()
                            .text(text(STANDARD)
                                .searchAnalyzer(KEEP_MAIL_AND_URL)
                                .fields(RAW, new Property.Builder()
                                    .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                                    .build())
                                .build())
                            .build()
                    ))
                    .build())
                .build())
            .put(JsonMessageConstants.MAILBOX_ID, new Property.Builder()
                .keyword(new KeywordProperty.Builder().store(true).build())
                .build())
            .put(JsonMessageConstants.MIME_MESSAGE_ID, new Property.Builder()
                .keyword(new KeywordProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.USER, new Property.Builder()
                .keyword(new KeywordProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.TEXT_BODY, new Property.Builder()
                .text(text(tmailOpenSearchMailboxConfiguration.bodyAnalyzer()).build())
                .build())
            .put(JsonMessageConstants.HTML_BODY, new Property.Builder()
                .text(text(tmailOpenSearchMailboxConfiguration.bodyAnalyzer()).build())
                .build())
            .put(JsonMessageConstants.HAS_ATTACHMENT, new Property.Builder()
                .boolean_(new BooleanProperty.Builder().build())
                .build())
            .put(JsonMessageConstants.ATTACHMENTS, new Property.Builder()
                .object(new ObjectProperty.Builder()
                    .properties(ImmutableMap.of(
                        JsonMessageConstants.Attachment.FILENAME, buildAttachmentFilenameProperty(),
                        JsonMessageConstants.Attachment.TEXT_CONTENT, new Property.Builder()
                            .text(text(tmailOpenSearchMailboxConfiguration.bodyAnalyzer()).build())
                            .build(),
                        JsonMessageConstants.Attachment.MEDIA_TYPE, new Property.Builder()
                            .keyword(new KeywordProperty.Builder().build())
                            .build(),
                        JsonMessageConstants.Attachment.SUBTYPE, new Property.Builder()
                            .keyword(new KeywordProperty.Builder().build())
                            .build(),
                        JsonMessageConstants.Attachment.FILE_EXTENSION, new Property.Builder()
                            .keyword(new KeywordProperty.Builder().build())
                            .build(),
                        JsonMessageConstants.Attachment.CONTENT_DISPOSITION, new Property.Builder()
                            .keyword(new KeywordProperty.Builder().build())
                            .build()
                    ))
                    .build())
                .build())
            .build();
    }

    private Map<String, Property> getSubjectFieds() {
        ImmutableMap.Builder<String, Property> subjectFields = new ImmutableMap.Builder<String, Property>()
            .put(RAW, new Property.Builder()
                .keyword(new KeywordProperty.Builder().normalizer(CASE_INSENSITIVE).build())
                .build());

        if (tmailOpenSearchMailboxConfiguration.subjectNgramEnabled()) {
            subjectFields.put(NGRAM, new Property.Builder()
                .text(new TextProperty.Builder().analyzer(NGRAM_ANALYZER).searchAnalyzer(FILENAME_ANALYZER).build())
                .build());
        }

        return subjectFields.build();
    }

    private Property buildAttachmentFilenameProperty() {
        if (tmailOpenSearchMailboxConfiguration.attachmentFilenameNgramEnabled()) {
            return new Property.Builder()
                .text(new TextProperty.Builder()
                    .analyzer(FILENAME_ANALYZER)
                    .searchAnalyzer(FILENAME_ANALYZER)
                    .fields(NGRAM, new Property.Builder()
                        .text(new TextProperty.Builder()
                            .analyzer(NGRAM_ANALYZER)
                            .searchAnalyzer(FILENAME_ANALYZER)
                            .build())
                        .build())
                    .build())
                .build();
        } else {
            return new Property.Builder()
                .text(text(STANDARD).build())
                .build();
        }
    }

    /**
     * With accent folding, the indexed text holds each word both as written and with its accents folded, while the
     * search keeps the accents of the searched value: "melina" finds "Mélina". The criterion converter also searches the
     * value with its accents stripped, so that "mélina" finds "Melina". Analyzers without a folding variant, such as the
     * body languages other than french, are left unchanged.
     */
    private TextProperty.Builder text(String analyzer) {
        if (accentFolding && FOLDING_ANALYZERS.containsKey(analyzer)) {
            return new TextProperty.Builder()
                .analyzer(FOLDING_ANALYZERS.get(analyzer))
                .searchAnalyzer(analyzer);
        }
        return new TextProperty.Builder()
            .analyzer(analyzer);
    }

    @Override
    public Optional<IndexSettings> getIndexSettings() {
        return Optional.of(new IndexSettings.Builder()
            .numberOfShards(openSearchConfiguration.getNbShards())
            .numberOfReplicas(openSearchConfiguration.getNbReplica())
            .codec(tmailOpenSearchMailboxConfiguration.indexCodec())
            .index(new IndexSettings.Builder()
                .maxNgramDiff(DEFAULT_MAX_NGRAM_DIFF)
                .build())
            .analysis(new IndexSettingsAnalysis.Builder()
                .normalizer(CASE_INSENSITIVE, new Normalizer.Builder()
                    .custom(new CustomNormalizer.Builder()
                        .filter("lowercase", "asciifolding")
                        .build())
                    .build())
                .analyzer(new ImmutableMap.Builder<String, Analyzer>()
                    .put(KEEP_MAIL_AND_URL, new Analyzer.Builder().custom(
                            new CustomAnalyzer.Builder()
                                .tokenizer("uax_url_email")
                                .filter("lowercase", "stop")
                                .build())
                        .build())
                    // Folding comes after stop, otherwise "thé" would be folded into the "the" stop word and dropped
                    .put(KEEP_MAIL_AND_URL_FOLDING, new Analyzer.Builder().custom(
                            new CustomAnalyzer.Builder()
                                .tokenizer("uax_url_email")
                                .filter(LOWERCASE, "stop", ASCII_FOLDING_PRESERVE_ORIGINAL)
                                .build())
                        .build())
                    .put(STANDARD_FOLDING, new Analyzer.Builder()
                        .custom(new CustomAnalyzer.Builder()
                            .tokenizer(STANDARD)
                            .filter(LOWERCASE, ASCII_FOLDING_PRESERVE_ORIGINAL)
                            .build())
                        .build())
                    // The built-in french analyzer, rebuilt to fold accents: its stemmer only folds the words longer than
                    // 4 letters, and neither ë, ï nor ü. See https://docs.opensearch.org/latest/analyzers/language-analyzers/french/
                    .put(FRENCH_FOLDING, new Analyzer.Builder()
                        .custom(new CustomAnalyzer.Builder()
                            .tokenizer(STANDARD)
                            .filter(FRENCH_ELISION, LOWERCASE, FRENCH_STOP, FRENCH_STEMMER, ASCII_FOLDING_PRESERVE_ORIGINAL)
                            .build())
                        .build())
                    .put(NGRAM_ANALYZER, new Analyzer(new CustomAnalyzer.Builder()
                        .tokenizer(NGRAM_TOKENIZER)
                        .filter(ASCIIFOLDING, LOWERCASE)
                        .build()))
                    .put(FILENAME_ANALYZER, new Analyzer.Builder()
                        .custom(new CustomAnalyzer.Builder()
                            .tokenizer(WHITESPACE_TOKENIZER)
                            .filter(WORD_DELIMITER_GRAPH, ASCIIFOLDING, LOWERCASE)
                            .build())
                        .build())
                    .build())
                .filter(new ImmutableMap.Builder<String, TokenFilter>()
                    .put(ASCII_FOLDING_PRESERVE_ORIGINAL, new TokenFilter.Builder()
                        .definition(new TokenFilterDefinition(new AsciiFoldingTokenFilter.Builder()
                            .preserveOriginal(true)
                            .build()))
                        .build())
                    .put(FRENCH_ELISION, new TokenFilter.Builder()
                        .definition(new TokenFilterDefinition(new ElisionTokenFilter.Builder()
                            .articlesCase(true)
                            .articles("l", "m", "t", "qu", "n", "s", "j", "d", "c", "jusqu", "quoiqu", "lorsqu", "puisqu")
                            .build()))
                        .build())
                    .put(FRENCH_STOP, new TokenFilter.Builder()
                        .definition(new TokenFilterDefinition(new StopTokenFilter.Builder()
                            .stopwords("_french_")
                            .build()))
                        .build())
                    .put(FRENCH_STEMMER, new TokenFilter.Builder()
                        .definition(new TokenFilterDefinition(new StemmerTokenFilter.Builder()
                            .language("light_french")
                            .build()))
                        .build())
                    .build())
                .tokenizer(new ImmutableMap.Builder<String, Tokenizer>()
                    .put(NGRAM_TOKENIZER, new Tokenizer.Builder()
                        .definition(new TokenizerDefinition(new NGramTokenizer.Builder()
                            .minGram(DEFAULT_MIN_NGRAM)
                            .maxGram(DEFAULT_MAX_NGRAM)
                            .tokenChars(TokenChar.Letter, TokenChar.Digit)
                            .build()))
                        .build())
                    .build())
                .build())
            .build());
    }
}
