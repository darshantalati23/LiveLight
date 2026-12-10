package app.livelight.report;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.regex.Pattern;

/** Writes one spreadsheet file, into a string or straight into a download as it goes. */
class Csv {

    /** Excel, LibreOffice and Sheets run a cell that starts like this, including the full-width forms. */
    private static final Pattern FORMULA = Pattern.compile("^[\\s\\p{Cntrl}]*[=+\\-@＝＋－＠]|^[\\t\\r\\n]", Pattern.UNICODE_CHARACTER_CLASS);

    private final Appendable out;

    Csv(Object... header) {
        this(new StringBuilder(), header);
    }

    /** Streams rows into `out`, so a large export never has to fit in memory. */
    Csv(Appendable out, Object... header) {
        this.out = out;
        // The byte order mark makes Excel read the file as UTF-8.
        append("﻿");
        row(header);
    }

    Csv row(Object... cells) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells.length; i++) line.append(i == 0 ? "" : ",").append(cell(cells[i]));
        append(line.append("\r\n"));
        return this;
    }

    private void append(CharSequence text) {
        try {
            out.append(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Numbers are ours and stay numbers. Any text may have been typed by a player. */
    static String cell(Object value) {
        if (value == null) return "";
        String s = value.toString();
        if (value instanceof Number) return s;
        if (FORMULA.matcher(s).find()) s = "'" + s;
        return s.matches("(?s).*[\",\r\n].*") ? '"' + s.replace("\"", "\"\"") + '"' : s;
    }

    @Override
    public String toString() {
        return out.toString();
    }
}
