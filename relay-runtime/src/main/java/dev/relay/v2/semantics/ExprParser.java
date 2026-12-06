package dev.relay.v2.semantics;

import dev.relay.v2.semantics.Expr.ArithOp;
import dev.relay.v2.semantics.Expr.CmpOp;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Recursive-descent parser for the expression language.
 *
 * <pre>
 * expr  := or
 * or    := and ("||" and)*
 * and   := unary ("&amp;&amp;" unary)*
 * unary := "!" unary | cmp
 * cmp   := sum (("==" | "!=" | "&lt;=" | "&gt;=" | "&lt;" | "&gt;") sum)?
 * sum   := term (("+" | "-") term)*
 * term  := atom ("*" atom)*
 * atom  := INT | "true" | "false" | IDENT ("[" expr "]")? | "(" expr ")" | "-" atom
 * </pre>
 *
 * Comparisons do not chain ({@code a < b < c} is rejected), so every accepted text has one reading.
 */
public final class ExprParser {

    public static final class ParseException extends RuntimeException {
        public ParseException(String message) {
            super(message);
        }
    }

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final List<String> tokens;
    private int pos;

    private ExprParser(List<String> tokens) {
        this.tokens = tokens;
    }

    public static boolean isIdentifier(String s) {
        return s != null && IDENT.matcher(s).matches() && !s.equals("true") && !s.equals("false");
    }

    public static Expr parse(String text) {
        ExprParser p = new ExprParser(tokenize(text));
        Expr e = p.or();
        if (p.pos != p.tokens.size()) {
            throw new ParseException("unexpected '" + p.tokens.get(p.pos) + "' in: " + text);
        }
        return e;
    }

    static List<String> tokenize(String text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (Character.isDigit(c)) {
                int j = i;
                while (j < text.length() && Character.isDigit(text.charAt(j))) {
                    j++;
                }
                out.add(text.substring(i, j));
                i = j;
            } else if (Character.isLetter(c) || c == '_') {
                int j = i;
                while (j < text.length() && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_')) {
                    j++;
                }
                out.add(text.substring(i, j));
                i = j;
            } else {
                String two = i + 1 < text.length() ? text.substring(i, i + 2) : "";
                if (List.of("==", "!=", "<=", ">=", "&&", "||").contains(two)) {
                    out.add(two);
                    i += 2;
                } else if ("<>!+-*()[]".indexOf(c) >= 0) {
                    out.add(String.valueOf(c));
                    i++;
                } else {
                    throw new ParseException("unexpected character '" + c + "' in: " + text);
                }
            }
        }
        return out;
    }

    private String peek() {
        return pos < tokens.size() ? tokens.get(pos) : "";
    }

    private boolean accept(String token) {
        if (peek().equals(token)) {
            pos++;
            return true;
        }
        return false;
    }

    private void expect(String token) {
        if (!accept(token)) {
            throw new ParseException("expected '" + token + "' but found '" + peek() + "'");
        }
    }

    private Expr or() {
        Expr e = and();
        while (accept("||")) {
            e = new Expr.Or(e, and());
        }
        return e;
    }

    private Expr and() {
        Expr e = unary();
        while (accept("&&")) {
            e = new Expr.And(e, unary());
        }
        return e;
    }

    private Expr unary() {
        if (accept("!")) {
            return new Expr.Not(unary());
        }
        return cmp();
    }

    private Expr cmp() {
        Expr left = sum();
        for (CmpOp op : CmpOp.values()) {
            if (accept(op.symbol)) {
                Expr right = sum();
                for (CmpOp again : CmpOp.values()) {
                    if (peek().equals(again.symbol)) {
                        throw new ParseException("comparisons do not chain");
                    }
                }
                return new Expr.Cmp(op, left, right);
            }
        }
        return left;
    }

    private Expr sum() {
        Expr e = term();
        while (true) {
            if (accept("+")) {
                e = new Expr.Arith(ArithOp.ADD, e, term());
            } else if (accept("-")) {
                e = new Expr.Arith(ArithOp.SUB, e, term());
            } else {
                return e;
            }
        }
    }

    private Expr term() {
        Expr e = atom();
        while (accept("*")) {
            e = new Expr.Arith(ArithOp.MUL, e, atom());
        }
        return e;
    }

    private Expr atom() {
        String t = peek();
        if (t.isEmpty()) {
            throw new ParseException("unexpected end of expression");
        }
        if (accept("(")) {
            Expr e = or();
            expect(")");
            return e;
        }
        if (accept("-")) {
            return new Expr.Neg(atom());
        }
        pos++;
        if (Character.isDigit(t.charAt(0))) {
            try {
                return new Expr.Lit(Value.of(Long.parseLong(t)));
            } catch (NumberFormatException e) {
                throw new ParseException("integer out of range: " + t);
            }
        }
        if (t.equals("true") || t.equals("false")) {
            return new Expr.Lit(Value.of(t.equals("true")));
        }
        if (!isIdentifier(t)) {
            throw new ParseException("unexpected '" + t + "'");
        }
        if (accept("[")) {
            Expr key = or();
            expect("]");
            return new Expr.Index(t, key);
        }
        return new Expr.Ref(t);
    }
}
