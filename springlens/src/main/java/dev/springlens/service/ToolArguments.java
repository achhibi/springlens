package dev.springlens.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import dev.springlens.ErrorCodes;
import dev.springlens.SpringLensException;
import dev.springlens.security.SecretMasker;

/**
 * Petites fonctions de validation et de mise en forme partagées par les outils MCP.
 *
 * <p>Elles centralisent les bornes des arguments optionnels, le nettoyage des filtres et la
 * troncature des textes affichés. Les valeurs textuelles sont toujours masquées par
 * {@link SecretMasker} avant d'être tronquées, afin de ne jamais couper un secret en un fragment
 * non masqué.</p>
 */
public final class ToolArguments {

    /** Longueur maximale par défaut d'un filtre textuel. */
    public static final int MAX_FILTER_LENGTH = 500;

    /** Taille maximale d'un texte court renvoyé dans une réponse JSON. */
    public static final int MAX_SHORT_TEXT = 2_000;

    private ToolArguments() {
    }

    /**
     * Nettoie un filtre optionnel : vide devient {@code null}, les espaces autour sont retirés et
     * une longueur supérieure à {@code maxLength} est refusée.
     *
     * @param value filtre brut, éventuellement {@code null}
     * @param maxLength longueur maximale acceptée
     * @return le filtre nettoyé, ou {@code null}
     * @throws SpringLensException code {@link ErrorCodes#FILTER_TOO_LONG}
     */
    public static String optionalFilter(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > maxLength) {
            throw new SpringLensException(ErrorCodes.FILTER_TOO_LONG,
                    "Filter exceeds " + maxLength + " characters.");
        }
        return trimmed;
    }

    /**
     * Valide un entier optionnel dans un intervalle inclusif.
     *
     * @param value valeur fournie, ou {@code null}
     * @param defaultValue valeur par défaut si {@code value} est {@code null}
     * @param min borne minimale incluse
     * @param max borne maximale incluse
     * @param name nom de l'argument pour le message d'erreur
     * @return la valeur validée
     * @throws SpringLensException code {@link ErrorCodes#INVALID_ARGUMENT} hors des bornes
     */
    public static int boundedInt(Integer value, int defaultValue, int min, int max, String name) {
        int effective = value == null ? defaultValue : value;
        if (effective < min || effective > max) {
            throw new SpringLensException(ErrorCodes.INVALID_ARGUMENT,
                    name + " must be between " + min + " and " + max + " (received " + effective + ").",
                    "Pass an integer between " + min + " and " + max + " for " + name + ".");
        }
        return effective;
    }

    /**
     * Interprète un booléen optionnel avec une valeur par défaut.
     *
     * @param value valeur fournie, ou {@code null}
     * @param defaultValue valeur si {@code value} est {@code null}
     * @return le booléen effectif
     */
    public static boolean defaultBoolean(Boolean value, boolean defaultValue) {
        return value == null ? defaultValue : value;
    }

    /**
     * Masque puis tronque un texte à {@code maxLength} caractères.
     *
     * @param text texte brut, éventuellement {@code null}
     * @param maxLength longueur maximale (suffixe {@code ...} inclus)
     * @return le texte masqué et tronqué, ou {@code null} si l'entrée est nulle
     */
    public static String maskAndTruncate(String text, int maxLength) {
        if (text == null) {
            return null;
        }
        return truncate(SecretMasker.maskText(text), maxLength);
    }

    /**
     * Tronque un texte déjà masqué à {@code maxLength} caractères, suffixe {@code ...} inclus.
     *
     * @param text texte éventuellement {@code null}
     * @param maxLength longueur maximale
     * @return le texte tronqué, ou {@code null} si l'entrée est nulle
     */
    public static String truncate(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        if (maxLength <= 3) {
            return text.substring(0, Math.max(0, maxLength));
        }
        return text.substring(0, maxLength - 3) + "...";
    }

    /**
     * Encode une valeur de paramètre de requête en UTF-8 (les espaces deviennent {@code %20}).
     *
     * @param value valeur brute
     * @return la valeur encodée
     */
    public static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

}
