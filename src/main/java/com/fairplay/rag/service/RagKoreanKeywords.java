package com.fairplay.rag.service;

import org.apache.lucene.analysis.ko.KoreanTokenizer;
import org.apache.lucene.analysis.ko.POS;
import org.apache.lucene.analysis.ko.tokenattributes.PartOfSpeechAttribute;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;
import org.apache.lucene.util.AttributeFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.StringReader;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

@Component
public class RagKoreanKeywords {
    public static final int RULE_VERSION = 1;
    private static final int MAX_QUERY_TERMS = 5;
    private static final Set<String> STOP_WORDS = Set.of(
            "무엇", "어디", "언제", "얼마", "누구", "누가", "어떻게", "어떤", "이것", "그것", "저것",
            "우리", "저희", "관련", "내용", "대해", "대한", "확인", "설명");

    public List<Term> queryTerms(String question) {
        var terms = new LinkedHashMap<String, Term>();
        int compoundEnd = -1;
        for (Token token : analyze(question)) {
            // MIXED가 추가한 구성 단어를 별도 핵심어로 가산하지 않는다.
            if (token.start() < compoundEnd) continue;
            if (token.compound()) compoundEnd = token.end();
            terms.putIfAbsent(token.text(), new Term(token.text(), token.components()));
            if (terms.size() == MAX_QUERY_TERMS) break;
        }
        return List.copyOf(terms.values());
    }

    public List<String> documentTokens(String text) {
        return analyze(text).stream().map(Token::text).distinct().toList();
    }

    private List<Token> analyze(String text) {
        var tokens = new ArrayList<Token>();
        try (var tokenizer = new KoreanTokenizer(
                AttributeFactory.DEFAULT_ATTRIBUTE_FACTORY, null,
                KoreanTokenizer.DecompoundMode.MIXED, false)) {
            tokenizer.setReader(new StringReader(Normalizer.normalize(text, Normalizer.Form.NFC)));
            var term = tokenizer.addAttribute(CharTermAttribute.class);
            var partOfSpeech = tokenizer.addAttribute(PartOfSpeechAttribute.class);
            var offset = tokenizer.addAttribute(OffsetAttribute.class);
            tokenizer.reset();
            while (tokenizer.incrementToken()) {
                RagIndexCancellation.checkInterrupted();
                String word = term.toString();
                if (!isNoun(partOfSpeech.getLeftPOS()) || !isSearchWord(word)) continue;
                var morphemes = partOfSpeech.getMorphemes();
                boolean compound = partOfSpeech.getPOSType() == POS.Type.COMPOUND;
                List<String> components = compound && morphemes != null
                                && Arrays.stream(morphemes).allMatch(morpheme ->
                                        isNoun(morpheme.posTag()) && isSearchWord(morpheme.surfaceForm()))
                        ? Arrays.stream(morphemes)
                                .map(morpheme -> morpheme.surfaceForm())
                                .distinct().toList()
                        : List.of();
                tokens.add(new Token(word, offset.startOffset(), offset.endOffset(),
                        components.size() >= 2 ? components : List.of(), compound));
            }
            tokenizer.end();
        } catch (IOException failure) {
            throw new IllegalStateException("한국어 검색어를 분석하지 못했습니다.", failure);
        }
        return tokens;
    }

    private static boolean isNoun(POS.Tag tag) {
        return tag == POS.Tag.NNG || tag == POS.Tag.NNP;
    }

    private static boolean isSearchWord(String word) {
        return word.length() >= 2 && word.length() <= 100 && !STOP_WORDS.contains(word)
                && word.codePoints().allMatch(character -> character >= 0xAC00 && character <= 0xD7A3);
    }

    public record Term(String text, List<String> components) {}

    private record Token(String text, int start, int end, List<String> components, boolean compound) {}
}
