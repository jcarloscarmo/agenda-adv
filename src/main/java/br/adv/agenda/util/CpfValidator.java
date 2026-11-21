package br.adv.agenda.util;

/**
 * Validador e Formatador Oficial de CPF (Algoritmo Mod-11 da Receita Federal).
 */
public final class CpfValidator {

    private CpfValidator() {}

    public static String extractDigits(String cpf) {
        if (cpf == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(11);
        for (int i = 0; i < cpf.length(); i++) {
            char c = cpf.charAt(i);
            if (Character.isDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String formatCpf(String cpf) {
        String digits = extractDigits(cpf);
        if (digits.length() != 11) {
            return cpf != null ? cpf.trim() : "";
        }
        return digits.substring(0, 3) + "."
                + digits.substring(3, 6) + "."
                + digits.substring(6, 9) + "-"
                + digits.substring(9, 11);
    }

    public static boolean isValid(String cpf) {
        String digits = extractDigits(cpf);
        if (digits.length() != 11) {
            return false;
        }
        int s1 = 0;
        for (int i = 0; i < 9; i++) {
            s1 += (digits.charAt(i) - '0') * (10 - i);
        }
        int r1 = (s1 * 10) % 11;
        if (r1 == 10) {
            r1 = 0;
        }
        if ((digits.charAt(9) - '0') != r1) {
            return false;
        }

        int s2 = 0;
        for (int i = 0; i < 10; i++) {
            s2 += (digits.charAt(i) - '0') * (11 - i);
        }
        int r2 = (s2 * 10) % 11;
        if (r2 == 10) {
            r2 = 0;
        }
        return (digits.charAt(10) - '0') == r2;
    }
}
