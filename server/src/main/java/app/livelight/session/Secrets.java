package app.livelight.session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Random values that people or browsers must not be able to guess. */
public final class Secrets {

    /** No 0/O or 1/I/L, so codes survive being read aloud or from a projector. */
    private static final String ALPHABET = "ACDEFGHJKMNPQRTUVWXY34679";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Secrets() {
    }

    public static String letters(int length) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < length; i++) text.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return text.toString();
    }

    /** 16 characters, about 74 bits, grouped so it can be written down. */
    public static String recoveryKey() {
        return String.join("-", letters(4), letters(4), letters(4), letters(4));
    }

    /** 256 random bits, for cookies and one-time links. */
    public static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Fine for long random tokens. Passcodes are guessable and need bcrypt instead. */
    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
