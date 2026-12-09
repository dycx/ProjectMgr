package com.demo.xmlconsumer.expr;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Zero-dependency pre-compiled AST expression engine (L2 layer).
 *
 * <p>Expressions are tokenized and parsed ONCE at plan compile time into a lightweight
 * immutable AST — zero string parsing or regex matching occurs during row iteration.</p>
 *
 * <p>Supports:
 * <ul>
 *   <li>Record field access ({@code status}) and slot.attr access ({@code b_main.price})</li>
 *   <li>Literals: single-quoted strings, numbers, {@code true}, {@code false}, {@code null}</li>
 *   <li>Operators: {@code + - * /}, {@code == != > >= < <=}, {@code && || !}, ternary {@code ? :}, {@code ( )}</li>
 * </ul>
 */
public final class SimpleExprEngine {

    private SimpleExprEngine() {}

    /**
     * Extracts all slot alias prefixes referenced in {@code alias.attr} expressions.
     * Used by the DAG planner for automatic Dead-Join Pruning.
     */
    public static Set<String> extractReferencedAliases(String expression) {
        List<Token> tokens = tokenize(expression);
        Set<String> aliases = new LinkedHashSet<>();
        for (int i = 0; i + 2 < tokens.size(); i++) {
            if (tokens.get(i).type == TokenType.IDENT
                    && tokens.get(i + 1).type == TokenType.DOT
                    && tokens.get(i + 2).type == TokenType.IDENT) {
                aliases.add(tokens.get(i).text);
            }
        }
        return aliases;
    }

    /**
     * Compiles a filter predicate evaluated against a single {@code Map<String, Object>} record.
     */
    public static Predicate<Map<String, Object>> compileRecordPredicate(String expression) {
        List<Token> tokens = tokenize(expression);
        Parser<Map<String, Object>> parser = new Parser<>(tokens, (alias, attr) -> {
            String key = (alias != null) ? attr : attr;
            return record -> record == null ? null : record.get(key);
        });
        ExprNode<Map<String, Object>> ast = parser.parseFull();
        return record -> isTruthy(ast.eval(record));
    }

    /**
     * Compiles a multi-slot expression evaluated against {@code Object[] slots}, resolving
     * every {@code alias.attr} reference to an integer {@code slotIndex} at compile time.
     */
    public static Function<Object[], Object> compileSlotExpression(
            String expression, Map<String, Integer> aliasToSlot) {
        List<Token> tokens = tokenize(expression);
        Parser<Object[]> parser = new Parser<>(tokens, (alias, attr) -> {
            if (alias == null) {
                throw new IllegalArgumentException(
                        "Slot expression requires 'alias.attr' syntax, found bare identifier '" + attr
                                + "' in: " + expression);
            }
            Integer slotIdx = aliasToSlot.get(alias);
            if (slotIdx == null) {
                throw new IllegalArgumentException(
                        "Unknown alias '" + alias + "' in expression: " + expression);
            }
            final int idx = slotIdx;
            return slots -> {
                Object node = slots[idx];
                if (node instanceof Map<?, ?> map) {
                    return map.get(attr);
                }
                return null;
            };
        });
        ExprNode<Object[]> ast = parser.parseFull();
        return ast::eval;
    }

    // ---- AST ----

    @FunctionalInterface
    private interface ExprNode<T> {
        Object eval(T target);
    }

    @FunctionalInterface
    private interface IdentifierResolver<T> {
        ExprNode<T> resolve(String alias, String attr);
    }

    // ---- Lexer ----

    private enum TokenType {
        IDENT, NUMBER, STRING, TRUE, FALSE, NULL,
        DOT, LPAREN, RPAREN, QUESTION, COLON,
        PLUS, MINUS, STAR, SLASH,
        EQ, NEQ, GT, GTE, LT, LTE,
        AND, OR, NOT, EOF
    }

    private record Token(TokenType type, String text) {}

    private static List<Token> tokenize(String s) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '\'' || c == '"') {
                char quote = c;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < n && s.charAt(i) != quote) {
                    if (s.charAt(i) == '\\' && i + 1 < n) {
                        i++;
                    }
                    sb.append(s.charAt(i++));
                }
                if (i >= n) throw new IllegalArgumentException("Unterminated string in expression: " + s);
                i++; // closing quote
                tokens.add(new Token(TokenType.STRING, sb.toString()));
                continue;
            }
            if (Character.isDigit(c)) {
                int start = i;
                while (i < n && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                tokens.add(new Token(TokenType.NUMBER, s.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < n && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
                String word = s.substring(start, i);
                TokenType type = switch (word) {
                    case "true" -> TokenType.TRUE;
                    case "false" -> TokenType.FALSE;
                    case "null" -> TokenType.NULL;
                    default -> TokenType.IDENT;
                };
                tokens.add(new Token(type, word));
                continue;
            }
            // Two-char operators
            if (i + 1 < n) {
                String two = s.substring(i, i + 2);
                TokenType twoType = switch (two) {
                    case "==" -> TokenType.EQ;
                    case "!=" -> TokenType.NEQ;
                    case ">=" -> TokenType.GTE;
                    case "<=" -> TokenType.LTE;
                    case "&&" -> TokenType.AND;
                    case "||" -> TokenType.OR;
                    default -> null;
                };
                if (twoType != null) {
                    tokens.add(new Token(twoType, two));
                    i += 2;
                    continue;
                }
            }
            TokenType oneType = switch (c) {
                case '.' -> TokenType.DOT;
                case '(' -> TokenType.LPAREN;
                case ')' -> TokenType.RPAREN;
                case '?' -> TokenType.QUESTION;
                case ':' -> TokenType.COLON;
                case '+' -> TokenType.PLUS;
                case '-' -> TokenType.MINUS;
                case '*' -> TokenType.STAR;
                case '/' -> TokenType.SLASH;
                case '>' -> TokenType.GT;
                case '<' -> TokenType.LT;
                case '!' -> TokenType.NOT;
                default -> throw new IllegalArgumentException("Unexpected char '" + c + "' in expression: " + s);
            };
            tokens.add(new Token(oneType, String.valueOf(c)));
            i++;
        }
        tokens.add(new Token(TokenType.EOF, ""));
        return tokens;
    }

    // ---- Recursive-Descent Parser ----

    private static final class Parser<T> {
        private final List<Token> tokens;
        private final IdentifierResolver<T> resolver;
        private int pos = 0;

        Parser(List<Token> tokens, IdentifierResolver<T> resolver) {
            this.tokens = tokens;
            this.resolver = resolver;
        }

        ExprNode<T> parseFull() {
            ExprNode<T> expr = parseTernary();
            if (current().type != TokenType.EOF) {
                throw new IllegalArgumentException("Unexpected token '" + current().text + "'");
            }
            return expr;
        }

        private ExprNode<T> parseTernary() {
            ExprNode<T> cond = parseOr();
            if (match(TokenType.QUESTION)) {
                ExprNode<T> thenBranch = parseTernary();
                expect(TokenType.COLON);
                ExprNode<T> elseBranch = parseTernary();
                return t -> isTruthy(cond.eval(t)) ? thenBranch.eval(t) : elseBranch.eval(t);
            }
            return cond;
        }

        private ExprNode<T> parseOr() {
            ExprNode<T> left = parseAnd();
            while (match(TokenType.OR)) {
                ExprNode<T> right = parseAnd();
                ExprNode<T> l = left;
                left = t -> isTruthy(l.eval(t)) || isTruthy(right.eval(t));
            }
            return left;
        }

        private ExprNode<T> parseAnd() {
            ExprNode<T> left = parseEquality();
            while (match(TokenType.AND)) {
                ExprNode<T> right = parseEquality();
                ExprNode<T> l = left;
                left = t -> isTruthy(l.eval(t)) && isTruthy(right.eval(t));
            }
            return left;
        }

        private ExprNode<T> parseEquality() {
            ExprNode<T> left = parseComparison();
            while (current().type == TokenType.EQ || current().type == TokenType.NEQ) {
                TokenType op = advance().type;
                ExprNode<T> right = parseComparison();
                ExprNode<T> l = left;
                left = t -> {
                    boolean eq = smartEquals(l.eval(t), right.eval(t));
                    return op == TokenType.EQ ? eq : !eq;
                };
            }
            return left;
        }

        private ExprNode<T> parseComparison() {
            ExprNode<T> left = parseAdditive();
            while (current().type == TokenType.GT || current().type == TokenType.GTE
                    || current().type == TokenType.LT || current().type == TokenType.LTE) {
                TokenType op = advance().type;
                ExprNode<T> right = parseAdditive();
                ExprNode<T> l = left;
                left = t -> smartCompare(l.eval(t), right.eval(t), op);
            }
            return left;
        }

        private ExprNode<T> parseAdditive() {
            ExprNode<T> left = parseMultiplicative();
            while (current().type == TokenType.PLUS || current().type == TokenType.MINUS) {
                TokenType op = advance().type;
                ExprNode<T> right = parseMultiplicative();
                ExprNode<T> l = left;
                left = t -> op == TokenType.PLUS
                        ? smartAdd(l.eval(t), right.eval(t))
                        : arithmetic(l.eval(t), right.eval(t), TokenType.MINUS);
            }
            return left;
        }

        private ExprNode<T> parseMultiplicative() {
            ExprNode<T> left = parseUnary();
            while (current().type == TokenType.STAR || current().type == TokenType.SLASH) {
                TokenType op = advance().type;
                ExprNode<T> right = parseUnary();
                ExprNode<T> l = left;
                left = t -> arithmetic(l.eval(t), right.eval(t), op);
            }
            return left;
        }

        private ExprNode<T> parseUnary() {
            if (match(TokenType.NOT)) {
                ExprNode<T> operand = parseUnary();
                return t -> !isTruthy(operand.eval(t));
            }
            if (match(TokenType.MINUS)) {
                ExprNode<T> operand = parseUnary();
                return t -> {
                    BigDecimal d = toBigDecimal(operand.eval(t));
                    return d == null ? null : d.negate();
                };
            }
            return parsePrimary();
        }

        private ExprNode<T> parsePrimary() {
            Token tok = current();
            return switch (tok.type) {
                case NUMBER -> {
                    advance();
                    BigDecimal num = new BigDecimal(tok.text);
                    yield t -> num;
                }
                case STRING -> {
                    advance();
                    String str = tok.text;
                    yield t -> str;
                }
                case TRUE -> {
                    advance();
                    yield t -> Boolean.TRUE;
                }
                case FALSE -> {
                    advance();
                    yield t -> Boolean.FALSE;
                }
                case NULL -> {
                    advance();
                    yield t -> null;
                }
                case LPAREN -> {
                    advance();
                    ExprNode<T> inner = parseTernary();
                    expect(TokenType.RPAREN);
                    yield inner;
                }
                case IDENT -> {
                    advance();
                    if (match(TokenType.DOT)) {
                        Token attrTok = expect(TokenType.IDENT);
                        yield resolver.resolve(tok.text, attrTok.text);
                    }
                    yield resolver.resolve(null, tok.text);
                }
                default -> throw new IllegalArgumentException("Unexpected token in expression: '" + tok.text + "'");
            };
        }

        private Token current() {
            return tokens.get(pos);
        }

        private Token advance() {
            return tokens.get(pos++);
        }

        private boolean match(TokenType type) {
            if (current().type == type) {
                pos++;
                return true;
            }
            return false;
        }

        private Token expect(TokenType type) {
            if (current().type != type) {
                throw new IllegalArgumentException("Expected " + type + " but found '" + current().text + "'");
            }
            return advance();
        }
    }

    // ---- Value Semantics ----

    private static boolean isTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return !s.isEmpty() && !"false".equalsIgnoreCase(s);
        if (v instanceof Number n) return n.doubleValue() != 0.0;
        return true;
    }

    private static boolean smartEquals(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (Objects.equals(a, b)) return true;
        if (a instanceof Number || b instanceof Number) {
            BigDecimal da = toBigDecimal(a);
            BigDecimal db = toBigDecimal(b);
            if (da != null && db != null) {
                return da.compareTo(db) == 0;
            }
        }
        return a.toString().equals(b.toString());
    }

    private static boolean smartCompare(Object a, Object b, TokenType op) {
        if (a == null || b == null) return false;
        BigDecimal da = toBigDecimal(a);
        BigDecimal db = toBigDecimal(b);
        int cmp = (da != null && db != null)
                ? da.compareTo(db)
                : a.toString().compareTo(b.toString());
        return switch (op) {
            case GT -> cmp > 0;
            case GTE -> cmp >= 0;
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
            default -> false;
        };
    }

    private static Object smartAdd(Object a, Object b) {
        if (a == null || b == null) return null;
        BigDecimal da = toBigDecimal(a);
        BigDecimal db = toBigDecimal(b);
        if (da != null && db != null) {
            return da.add(db);
        }
        return a.toString() + b.toString();
    }

    private static Object arithmetic(Object a, Object b, TokenType op) {
        BigDecimal da = toBigDecimal(a);
        BigDecimal db = toBigDecimal(b);
        if (da == null || db == null) return null;
        return switch (op) {
            case MINUS -> da.subtract(db);
            case STAR -> da.multiply(db);
            case SLASH -> db.compareTo(BigDecimal.ZERO) == 0 ? null : da.divide(db, MathContext.DECIMAL64);
            default -> null;
        };
    }

    public static BigDecimal toBigDecimal(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
