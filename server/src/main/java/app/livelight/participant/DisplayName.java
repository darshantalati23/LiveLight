package app.livelight.participant;

import java.text.Normalizer;
import java.util.Locale;

import app.livelight.shared.Rejection;
import app.livelight.shared.RejectionCode;

/** A cleaned name, and the key that decides whether two names are the same. */
public record DisplayName(String text, String key) {

    public static DisplayName of(String raw) {
        // Control characters and text-direction overrides can garble other people's
        // screens. Zero-width joiners stay: Indic scripts and emoji need them.
        String text = (raw == null ? "" : raw)
                .replaceAll("[\\x{200B}\\x{200E}\\x{200F}\\x{202A}-\\x{202E}\\x{2066}-\\x{2069}\\x{FEFF}]", "")
                .replaceAll("[\\p{Cc}\\p{Z}]+", " ").strip();
        String key = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("\\p{Cf}", "").toLowerCase(Locale.ROOT).strip();
        if (key.codePointCount(0, key.length()) < 2 || text.codePointCount(0, text.length()) > 24)
            throw new Rejection(RejectionCode.NAME_INVALID);
        return new DisplayName(text, key);
    }
}
