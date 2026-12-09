package com.demo.xmlconsumerv2.expr;

import com.demo.xmlconsumerv2.planner.SlotKind;
import com.demo.xmlconsumerv2.schema.FieldType;
import com.demo.xmlconsumerv2.schema.IndexedRow;
import com.demo.xmlconsumerv2.schema.SourceSchemaCatalog;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Type-safe, scope-validated pre-compiled AST expression engine (L2 layer).
 *
 * <p>Key V2 fixes over V1's {@code SimpleExprEngine}:</p>
 * <ul>
 *   <li><strong>Exact 64-bit integer precision</strong>: {@code Long}/{@code Integer}/{@code BigInteger}
 *       convert via {@code BigDecimal.valueOf(long)} / {@code new BigDecimal(BigInteger)}, preserving
 *       19-digit Snowflake IDs without {@code doubleValue()} truncation.</li>
 *   <li><strong>String vs Number safety</strong>: {@code "0012" == "12"} and {@code "1E2" == "100"}
 *       evaluate to {@code false}; {@code "0012" + "0034"} and string-literal {@code '+'} concatenate
 *       without destroying leading zeros; built-in functions {@code concat(...)}, {@code coalesce(...)},
 *       {@code num(...)}, {@code str(...)}, {@code trim(...)}, {@code upper(...)}, {@code lower(...)},
 *       {@code empty(...)} eliminate ambiguity.</li>
 *   <li><strong>Compile-time scope &amp; schema validation</strong>: record filters reject foreign
 *       {@code otherAlias.attr} prefixes instead of silently ignoring {@code otherAlias}; slot expressions
 *       reject {@code LIST} slots and undeclared schema fields at startup.</li>
 *   <li><strong>Pre-seeded {@code colIdx} fast field access</strong>: reads {@link IndexedRow} slots via
 *       integer index {@code getPreseeded} rather than {@code HashMap.get}.</li>
 * </ul>
 */
public final class TypedExprEngine {

    public record AttrRef(String alias, String attr) {}

    private TypedExprEngine() {}

    /**
     * Extracts all {@code alias.attr} references (and bare {@code attr} references when {@code defaultAlias}
     * is supplied), ignoring function identifiers followed by {@code '('}.
     */
    public static List<AttrRef> extractAttrRefs(String expression, String defaultAlias) {
        List<Token> tokens = tokenize(expression);
        List<AttrRef> refs = new ArrayList<>();
        int i = 0;
        while (i < tokens.size()) {
            Token t = tokens.get(i);
            if (t.type == TokenType.IDENT) {
                if (i + 2 < tokens.size()
                        && tokens.get(i + 1).type == TokenType.DOT
                        && tokens.get(i + 2).type == TokenType.IDENT) {
                    refs.add(new AttrRef(t.text, tokens.get(i + 2).text));
                    i += 3;
                    continue;
                }
                // Ignore function call names: ident '('
                if (i + 1 < tokens.size() && tokens.get(i + 1).type == TokenType.LPAREN) {
                    i++;
                    continue;
                }
                if (defaultAlias != null) {
                    refs.add(new AttrRef(defaultAlias, t.text));
                }
            }
            i++;
        }
        return refs;
    }

    public static Set<String> extractReferencedAliases(String expression) {
        Set<String> aliases = new LinkedHashSet<>();
        for (AttrRef ref : extractAttrRefs(expression, null)) {
            if (ref.alias() != null) {
                aliases.add(ref.alias());
            }
        }
        return aliases;
    }

    /**
     * Compiles a record-level filter predicate with strict alias scope and schema validation.
     */
    public static Predicate<Map<String, Object>> compileRecordPredicate(
            String expression,
            String selfAlias,
            String targetCategory,
            SourceSchemaCatalog schemaCatalog) {
        SourceSchemaCatalog catalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        List<Token> tokens = tokenize(expression);
        Parser<Map<String, Object>> parser = new Parser<>(tokens, (alias, attr) -> {
            if (alias != null && selfAlias != null && !alias.equals(selfAlias)) {
                throw new IllegalArgumentException(
                        "Invalid cross-alias reference '" + alias + "." + attr + "' inside record filter on '"
                                + selfAlias + "' (filter only sees fields of '" + selfAlias + "'): " + expression);
            }
            if (targetCategory != null) {
                catalog.validateField(targetCategory, attr, "filter '" + expression + "'");
            }
            final int preseededIdx = catalog.preseededColumnIndex(targetCategory, attr);
            return new TypedNode<>(
                    record -> {
                        if (record == null) return null;
                        if (record instanceof IndexedRow ir) {
                            return ir.getPreseeded(targetCategory, preseededIdx, attr);
                        }
                        return record.get(attr);
                    },
                    false);
        });
        TypedNode<Map<String, Object>> ast = parser.parseFull();
        return record -> isTruthy(ast.eval.eval(record));
    }

    public static Predicate<Map<String, Object>> compileRecordPredicate(String expression) {
        return compileRecordPredicate(expression, null, null, SourceSchemaCatalog.permissive());
    }

    /**
     * Compiles a multi-slot expression evaluated against {@code Object[] slots}, validating slot kinds
     * ({@code RECORD} vs {@code LIST}) and schema fields at compile time.
     */
    public static Function<Object[], Object> compileSlotExpression(
            String expression,
            Map<String, Integer> aliasToSlot,
            Map<String, SlotKind> slotKinds,
            Map<String, String> slotCategories,
            Map<String, Set<String>> derivedFields,
            SourceSchemaCatalog schemaCatalog) {
        SourceSchemaCatalog catalog = schemaCatalog == null ? SourceSchemaCatalog.permissive() : schemaCatalog;
        Map<String, SlotKind> kinds = slotKinds == null ? Collections.emptyMap() : slotKinds;
        Map<String, String> categories = slotCategories == null ? Collections.emptyMap() : slotCategories;
        Map<String, Set<String>> derived = derivedFields == null ? Collections.emptyMap() : derivedFields;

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
            SlotKind kind = kinds.get(alias);
            if (kind == SlotKind.LIST) {
                throw new IllegalArgumentException(
                        "Cannot access '" + alias + "." + attr + "' directly in expression because '"
                                + alias + "' is a LIST slot (use fromList/fromSlot instead): " + expression);
            }
            String category = categories.get(alias);
            if (category != null) {
                catalog.validateField(category, attr, "expr '" + expression + "'");
            } else if (derived.containsKey(alias)) {
                Set<String> allowed = derived.get(alias);
                if (!allowed.isEmpty() && !allowed.contains(attr)) {
                    throw new IllegalArgumentException(
                            "Unknown derived field '" + alias + "." + attr + "' (declared producedFields: "
                                    + allowed + ") in expression: " + expression);
                }
            }
            final int idx = slotIdx;
            final int preseededColIdx = catalog.preseededColumnIndex(category, attr);
            return new TypedNode<>(
                    slots -> {
                        Object node = slots[idx];
                        if (node instanceof IndexedRow ir) {
                            return ir.getPreseeded(category, preseededColIdx, attr);
                        }
                        if (node instanceof Map<?, ?> map) {
                            return map.get(attr);
                        }
                        return null;
                    },
                    false);
        });
        TypedNode<Object[]> ast = parser.parseFull();
        return ast.eval::eval;
    }

    // ---- AST ----

    @FunctionalInterface
    private interface ExprNode<T> {
        Object eval(T target);
    }

    private record TypedNode<T>(ExprNode<T> eval, boolean isStringExpr) {}

    @FunctionalInterface
    private interface IdentifierResolver<T> {
        TypedNode<T> resolve(String alias, String attr);
    }

    // ---- Lexer ----

    private enum TokenType {
        IDENT, NUMBER, STRING, TRUE, FALSE, NULL,
        DOT, COMMA, LPAREN, RPAREN, QUESTION, COLON,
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
                    if (s.charAt(i) == '\\') {
                        if (i + 1 >= n) {
                            throw new IllegalArgumentException("Unterminated escape in expression: " + s);
                        }
                        char esc = s.charAt(i + 1);
                        char mapped = switch (esc) {
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            case 't' -> '\t';
                            case '\\' -> '\\';
                            case '\'' -> '\'';
                            case '"' -> '"';
                            default -> esc;
                        };
                        sb.append(mapped);
                        i += 2;
                        continue;
                    }
                    sb.append(s.charAt(i++));
                }
                if (i >= n) {
                    throw new IllegalArgumentException("Unterminated string in expression: " + s);
                }
                i++;
                tokens.add(new Token(TokenType.STRING, sb.toString()));
                continue;
            }
            if (Character.isDigit(c)) {
                int start = i;
                while (i < n && Character.isDigit(s.charAt(i))) i++;
                if (i < n && s.charAt(i) == '.') {
                    i++;
                    if (i >= n || !Character.isDigit(s.charAt(i))) {
                        throw new IllegalArgumentException(
                                "Invalid numeric literal near '" + s.substring(start, i) + "' in: " + s);
                    }
                    while (i < n && Character.isDigit(s.charAt(i))) i++;
                }
                if (i < n && s.charAt(i) == '.') {
                    throw new IllegalArgumentException(
                            "Malformed number with multiple decimal points in expression: " + s);
                }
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
                case ',' -> TokenType.COMMA;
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

        TypedNode<T> parseFull() {
            TypedNode<T> expr = parseTernary();
            if (current().type != TokenType.EOF) {
                throw new IllegalArgumentException("Unexpected token '" + current().text + "'");
            }
            return expr;
        }

        private TypedNode<T> parseTernary() {
            TypedNode<T> cond = parseOr();
            if (match(TokenType.QUESTION)) {
                TypedNode<T> thenBranch = parseTernary();
                expect(TokenType.COLON);
                TypedNode<T> elseBranch = parseTernary();
                boolean strOut = thenBranch.isStringExpr && elseBranch.isStringExpr;
                return new TypedNode<>(
                        t -> isTruthy(cond.eval.eval(t)) ? thenBranch.eval.eval(t) : elseBranch.eval.eval(t),
                        strOut);
            }
            return cond;
        }

        private TypedNode<T> parseOr() {
            TypedNode<T> left = parseAnd();
            while (match(TokenType.OR)) {
                TypedNode<T> right = parseAnd();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                left = new TypedNode<>(t -> isTruthy(l.eval(t)) || isTruthy(r.eval(t)), false);
            }
            return left;
        }

        private TypedNode<T> parseAnd() {
            TypedNode<T> left = parseEquality();
            while (match(TokenType.AND)) {
                TypedNode<T> right = parseEquality();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                left = new TypedNode<>(t -> isTruthy(l.eval(t)) && isTruthy(r.eval(t)), false);
            }
            return left;
        }

        private TypedNode<T> parseEquality() {
            TypedNode<T> left = parseComparison();
            while (current().type == TokenType.EQ || current().type == TokenType.NEQ) {
                TokenType op = advance().type;
                TypedNode<T> right = parseComparison();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                left = new TypedNode<>(t -> {
                    boolean eq = typedEquals(l.eval(t), r.eval(t));
                    return op == TokenType.EQ ? eq : !eq;
                }, false);
            }
            return left;
        }

        private TypedNode<T> parseComparison() {
            TypedNode<T> left = parseAdditive();
            while (current().type == TokenType.GT || current().type == TokenType.GTE
                    || current().type == TokenType.LT || current().type == TokenType.LTE) {
                TokenType op = advance().type;
                TypedNode<T> right = parseAdditive();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                left = new TypedNode<>(t -> typedCompare(l.eval(t), r.eval(t), op), false);
            }
            return left;
        }

        private TypedNode<T> parseAdditive() {
            TypedNode<T> left = parseMultiplicative();
            while (current().type == TokenType.PLUS || current().type == TokenType.MINUS) {
                TokenType op = advance().type;
                TypedNode<T> right = parseMultiplicative();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                boolean forceStringConcat = (op == TokenType.PLUS) && (left.isStringExpr || right.isStringExpr);
                left = new TypedNode<>(
                        t -> op == TokenType.PLUS
                                ? typedAdd(l.eval(t), r.eval(t), forceStringConcat)
                                : arithmetic(l.eval(t), r.eval(t), TokenType.MINUS),
                        forceStringConcat);
            }
            return left;
        }

        private TypedNode<T> parseMultiplicative() {
            TypedNode<T> left = parseUnary();
            while (current().type == TokenType.STAR || current().type == TokenType.SLASH) {
                TokenType op = advance().type;
                TypedNode<T> right = parseUnary();
                ExprNode<T> l = left.eval;
                ExprNode<T> r = right.eval;
                left = new TypedNode<>(t -> arithmetic(l.eval(t), r.eval(t), op), false);
            }
            return left;
        }

        private TypedNode<T> parseUnary() {
            if (match(TokenType.NOT)) {
                TypedNode<T> operand = parseUnary();
                return new TypedNode<>(t -> !isTruthy(operand.eval.eval(t)), false);
            }
            if (match(TokenType.MINUS)) {
                TypedNode<T> operand = parseUnary();
                return new TypedNode<>(t -> {
                    BigDecimal d = toBigDecimal(operand.eval.eval(t));
                    return d == null ? null : d.negate();
                }, false);
            }
            return parsePrimary();
        }

        private TypedNode<T> parsePrimary() {
            Token tok = current();
            return switch (tok.type) {
                case NUMBER -> {
                    advance();
                    BigDecimal num = new BigDecimal(tok.text);
                    yield new TypedNode<>(t -> num, false);
                }
                case STRING -> {
                    advance();
                    String str = tok.text;
                    yield new TypedNode<>(t -> str, true);
                }
                case TRUE -> {
                    advance();
                    yield new TypedNode<>(t -> Boolean.TRUE, false);
                }
                case FALSE -> {
                    advance();
                    yield new TypedNode<>(t -> Boolean.FALSE, false);
                }
                case NULL -> {
                    advance();
                    yield new TypedNode<>(t -> null, false);
                }
                case LPAREN -> {
                    advance();
                    TypedNode<T> inner = parseTernary();
                    expect(TokenType.RPAREN);
                    yield inner;
                }
                case IDENT -> {
                    advance();
                    if (match(TokenType.LPAREN)) {
                        yield parseFunctionCall(tok.text);
                    }
                    if (match(TokenType.DOT)) {
                        Token attrTok = expect(TokenType.IDENT);
                        yield resolver.resolve(tok.text, attrTok.text);
                    }
                    yield resolver.resolve(null, tok.text);
                }
                default -> throw new IllegalArgumentException("Unexpected token in expression: '" + tok.text + "'");
            };
        }

        private TypedNode<T> parseFunctionCall(String fnName) {
            List<TypedNode<T>> args = new ArrayList<>();
            if (!match(TokenType.RPAREN)) {
                do {
                    args.add(parseTernary());
                } while (match(TokenType.COMMA));
                expect(TokenType.RPAREN);
            }
            return switch (fnName) {
                case "concat" -> new TypedNode<>(t -> {
                    StringBuilder sb = new StringBuilder();
                    for (TypedNode<T> arg : args) {
                        Object v = arg.eval.eval(t);
                        if (v != null) sb.append(v);
                    }
                    return sb.toString();
                }, true);
                case "coalesce", "nvl" -> new TypedNode<>(t -> {
                    for (TypedNode<T> arg : args) {
                        Object v = arg.eval.eval(t);
                        if (v != null && !(v instanceof String s && s.isEmpty())) {
                            return v;
                        }
                    }
                    return null;
                }, false);
                case "num" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("num(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> toBigDecimal(inner.eval(t)), false);
                }
                case "str" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("str(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> {
                        Object v = inner.eval(t);
                        return v == null ? null : v.toString();
                    }, true);
                }
                case "trim" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("trim(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> {
                        Object v = inner.eval(t);
                        return v == null ? null : v.toString().trim();
                    }, true);
                }
                case "upper" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("upper(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> {
                        Object v = inner.eval(t);
                        return v == null ? null : v.toString().toUpperCase();
                    }, true);
                }
                case "lower" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("lower(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> {
                        Object v = inner.eval(t);
                        return v == null ? null : v.toString().toLowerCase();
                    }, true);
                }
                case "empty" -> {
                    if (args.size() != 1) throw new IllegalArgumentException("empty(x) requires 1 argument");
                    ExprNode<T> inner = args.get(0).eval;
                    yield new TypedNode<>(t -> {
                        Object v = inner.eval(t);
                        return v == null || v.toString().trim().isEmpty();
                    }, false);
                }
                default -> throw new IllegalArgumentException("Unknown built-in expression function: '" + fnName + "'");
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

    // ---- Type-Safe Value Semantics ----

    public static boolean isTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) {
            String trimmed = s.trim();
            return !trimmed.isEmpty() && !"false".equalsIgnoreCase(trimmed);
        }
        if (v instanceof BigDecimal bd) return bd.compareTo(BigDecimal.ZERO) != 0;
        if (v instanceof Number n) return n.longValue() != 0L || n.doubleValue() != 0.0;
        return true;
    }

    public static boolean typedEquals(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        // String == String is ALWAYS exact string equality ("0012" != "12", "1E2" != "100")
        if (a instanceof String sa && b instanceof String sb) {
            return sa.equals(sb);
        }
        if (a instanceof Boolean ba) {
            return ba == Boolean.parseBoolean(b.toString().trim());
        }
        if (b instanceof Boolean bb) {
            return bb == Boolean.parseBoolean(a.toString().trim());
        }
        if (a instanceof Number || b instanceof Number) {
            BigDecimal da = toBigDecimalForComparison(a);
            BigDecimal db = toBigDecimalForComparison(b);
            if (da != null && db != null) {
                return da.compareTo(db) == 0;
            }
            return false;
        }
        return Objects.equals(a, b);
    }

    public static boolean typedCompare(Object a, Object b, TokenType op) {
        int cmp = compareValues(a, b, FieldType.ANY);
        if (cmp == Integer.MIN_VALUE) {
            return false;
        }
        return switch (op) {
            case GT -> cmp > 0;
            case GTE -> cmp >= 0;
            case LT -> cmp < 0;
            case LTE -> cmp <= 0;
            default -> false;
        };
    }

    /**
     * Compares two non-null values respecting explicit {@link FieldType} when known, and refusing
     * to coerce leading-zero codes ({@code "0012"}) or scientific-notation strings ({@code "1E2"})
     * into numbers when both values are strings.
     */
    public static int compareValues(Object a, Object b, FieldType hintedType) {
        if (a == null || b == null) {
            return Integer.MIN_VALUE;
        }
        if (hintedType != null && hintedType.isNumeric()) {
            BigDecimal da = toBigDecimal(a);
            BigDecimal db = toBigDecimal(b);
            if (da != null && db != null) {
                return da.compareTo(db);
            }
        } else if (hintedType == FieldType.STRING || hintedType == FieldType.DATE || hintedType == FieldType.DATETIME) {
            return a.toString().compareTo(b.toString());
        }

        if (a instanceof Number || b instanceof Number) {
            BigDecimal da = toBigDecimalForComparison(a);
            BigDecimal db = toBigDecimalForComparison(b);
            if (da != null && db != null) {
                return da.compareTo(db);
            }
        }
        String sa = a.toString();
        String sb = b.toString();
        if (isPlainDecimalWithoutLeadingZero(sa) && isPlainDecimalWithoutLeadingZero(sb)) {
            return new BigDecimal(sa).compareTo(new BigDecimal(sb));
        }
        return sa.compareTo(sb);
    }

    private static Object typedAdd(Object a, Object b, boolean forceStringConcat) {
        if (forceStringConcat) {
            return (a == null ? "" : a.toString()) + (b == null ? "" : b.toString());
        }
        if (a == null || b == null) {
            return null;
        }
        if (a instanceof Number || b instanceof Number) {
            BigDecimal da = toBigDecimal(a);
            BigDecimal db = toBigDecimal(b);
            if (da != null && db != null) {
                return da.add(db);
            }
        }
        String sa = a.toString();
        String sb = b.toString();
        if (isPlainDecimalWithoutLeadingZero(sa) && isPlainDecimalWithoutLeadingZero(sb)) {
            return new BigDecimal(sa).add(new BigDecimal(sb));
        }
        return sa + sb;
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

    private static BigDecimal toBigDecimalForComparison(Object v) {
        if (v instanceof String s) {
            String trimmed = s.trim();
            if (!isPlainDecimalWithoutLeadingZero(trimmed)) {
                return null;
            }
            return new BigDecimal(trimmed);
        }
        return toBigDecimal(v);
    }

    /**
     * Matches canonical decimal strings like {@code "0"}, {@code "-12.50"}, {@code "100"} while
     * REJECTING leading-zero codes ({@code "0012"}) and scientific notation ({@code "1E2"}).
     */
    public static boolean isPlainDecimalWithoutLeadingZero(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        int i = 0;
        int n = s.length();
        if (s.charAt(0) == '-') {
            if (n == 1) return false;
            i = 1;
        }
        char firstDigit = s.charAt(i);
        if (!Character.isDigit(firstDigit)) {
            return false;
        }
        if (firstDigit == '0' && i + 1 < n && s.charAt(i + 1) != '.') {
            return false; // leading zero code such as "0012"
        }
        while (i < n && Character.isDigit(s.charAt(i))) {
            i++;
        }
        if (i < n && s.charAt(i) == '.') {
            i++;
            if (i >= n) return false;
            while (i < n && Character.isDigit(s.charAt(i))) {
                i++;
            }
        }
        return i == n;
    }

    /**
     * Lossless conversion to {@link BigDecimal} preserving full 64-bit {@code Long} and {@link BigInteger} precision.
     */
    public static BigDecimal toBigDecimal(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte) {
            return BigDecimal.valueOf(((Number) v).longValue());
        }
        if (v instanceof BigInteger bi) {
            return new BigDecimal(bi);
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return null;
            return new BigDecimal(v.toString());
        }
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        String s = v.toString().trim();
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Strict conversion throwing {@link NumberFormatException} on malformed non-empty strings
     * (used by {@code scale:N} converter so dirty data obeys {@code ErrorPolicy}).
     */
    public static BigDecimal toBigDecimalStrict(Object v) {
        if (v == null) return null;
        BigDecimal bd = toBigDecimal(v);
        if (bd == null) {
            String s = v.toString().trim();
            if (s.isEmpty()) return null;
            throw new NumberFormatException("Invalid numeric value: '" + v + "'");
        }
        return bd;
    }
}
