package app.livelight.report;

import java.util.regex.Pattern;

/** Writes one spreadsheet file. */
class Csv {

    /** Excel, LibreOffice and Sheets run a cell that starts like this, including the full-width forms. */
    private static final Pattern FORMULA = Pattern.compile("^[\\s\\p{Cntrl}]*[=+\\-@＝＋－＠]|^[\\t\\r\\n]", Pattern.UNICODE_CHARACTER_CLASS);

    /** The byte order mark makes Excel read the file as UTF-8. */
    private final StringBuilder text = new StringBuilder("﻿");

    Csv(Object... header) {
        row(header);
    }

    Csv row(Object... cells) {
        for (int i = 0; i < cells.length; i++) text.append(i == 0 ? "" : ",").append(cell(cells[i]));
        text.append("\r\n");
        return this;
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
        return text.toString();
    }
}
