package io.typstjava;

import java.util.List;

/** Locations use one-based UTF-16 columns with an exclusive end. Zero means unknown. */
public final class Diagnostic {
    public enum Severity { WARNING, ERROR }
    private final Severity severity;
    private final String message, file;
    private final int line, column, endLine, endColumn;
    private final List<String> hints, trace;

    public Diagnostic(Severity severity, String message, String file,
                      int line, int column, int endLine, int endColumn,
                      List<String> hints, List<String> trace) {
        this.severity = severity;
        this.message = message;
        this.file = file;
        this.line = line;
        this.column = column;
        this.endLine = endLine;
        this.endColumn = endColumn;
        this.hints = Snapshots.copy(hints);
        this.trace = Snapshots.copy(trace);
    }

    public Severity severity() { return severity; }
    public String message() { return message; }
    public String file() { return file; }
    public int line() { return line; }
    public int column() { return column; }
    public int endLine() { return endLine; }
    public int endColumn() { return endColumn; }
    public List<String> hints() { return hints; }
    public List<String> trace() { return trace; }

    /** Format this diagnostic with the corresponding source line and a caret. */
    public String format(String source) {
        String[] lines = source.split("\\R", -1);
        if (line < 1 || line > lines.length) return toString();
        String text = lines[line - 1];
        StringBuilder result = new StringBuilder(toString()).append('\n').append(text).append('\n');
        for (int i = 0; i < column - 1 && i < text.length(); i++)
            result.append(text.charAt(i) == '\t' ? '\t' : ' ');
        return result.append('^').toString();
    }

    @Override public String toString() {
        String location = file.isEmpty() ? "" : " " + file;
        if (line > 0) location += ":" + line + ":" + column;
        return severity + location + " " + message;
    }
}
