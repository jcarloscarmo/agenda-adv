package br.adv.agenda.util;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Normalizador de texto para busca instantânea Accent-Insensitive e Case-Insensitive.
 */
public final class TextNormalizer {

    private TextNormalizer() {}

    public static String normalize(String input) {
        if (input == null || input.isBlank()) {
            return "";
        }
        String replaced = input
                .replace("ª", "a")
                .replace("º", "o")
                .replace("°", "o");
        String decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .trim();
    }
}
