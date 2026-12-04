package edu.recursoshumanos.server;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class ReadOnlySqlValidator {
    private static final Set<String> TABLES = Set.of(
            "paises", "ciudades", "localizaciones", "departamentos",
            "cargos", "empleados", "historico");
    private static final Set<String> RESERVED = Set.of(
            "AND", "AS", "ASC", "BY", "DESC", "FROM", "INNER", "IS", "JOIN",
            "LIKE", "NOT", "NULL", "ON", "OR", "ORDER", "SELECT", "WHERE");
    private static final Set<String> DENIED = Set.of(
            "ALTER", "ANALYZE", "CALL", "COMMENT", "COPY", "CREATE", "DELETE",
            "DO", "DROP", "EXECUTE", "EXPLAIN", "FETCH", "GRANT", "INSERT",
            "INTERSECT", "INTO", "LOCK", "MERGE", "OFFSET", "RETURNING",
            "REVOKE", "SET", "SHOW", "TABLE", "TRUNCATE", "UNION",
            "UPDATE", "VACUUM", "WITH");

    private ReadOnlySqlValidator() {
    }

    static void validate(String sql, List<String> expectedOrder, int expectedParameters) {
        if (sql == null || sql.isBlank() || sql.length() > 16_384) {
            throw invalid("La consulta debe tener entre 1 y 16384 caracteres.");
        }
        Parser parser = new Parser(tokenize(sql));
        parser.parse();
        if (parser.parameterCount != expectedParameters) {
            throw invalid("La cantidad de marcadores SQL no coincide con los parámetros configurados.");
        }
        if (!parser.orderColumns.equals(normalizeOrder(expectedOrder))) {
            throw invalid("El orden SQL no coincide con el orden estable configurado.");
        }
    }

    private static List<String> normalizeOrder(List<String> columns) {
        List<String> normalized = new ArrayList<>();
        for (String column : columns) {
            if (column == null || !column.matches("[A-Za-z_][A-Za-z0-9_]*\\.[A-Za-z_][A-Za-z0-9_]*")) {
                throw invalid("La configuración del orden estable no es válida.");
            }
            normalized.add(column.toUpperCase(Locale.ROOT));
        }
        if (normalized.isEmpty()) {
            throw invalid("La consulta debe declarar un orden estable.");
        }
        return normalized;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static List<Token> tokenize(String sql) {
        List<Token> tokens = new ArrayList<>();
        for (int i = 0; i < sql.length();) {
            char current = sql.charAt(i);
            if (Character.isWhitespace(current)) {
                i++;
                continue;
            }
            if (current == ';' || (current == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-')
                    || (current == '/' && i + 1 < sql.length()
                    && (sql.charAt(i + 1) == '*' || sql.charAt(i + 1) == '/'))) {
                throw invalid("No se permiten separadores de sentencia ni comentarios SQL.");
            }
            if (current == '\'') {
                int start = i++;
                boolean closed = false;
                while (i < sql.length()) {
                    if (sql.charAt(i++) == '\'') {
                        if (i < sql.length() && sql.charAt(i) == '\'') {
                            i++;
                        } else {
                            closed = true;
                            break;
                        }
                    }
                }
                if (!closed) {
                    throw invalid("Literal SQL sin cerrar.");
                }
                tokens.add(new Token(sql.substring(start, i), TokenType.LITERAL));
                continue;
            }
            if (current == '?') {
                tokens.add(new Token("?", TokenType.PARAMETER));
                i++;
                continue;
            }
            if (isIdentifierStart(current)) {
                int start = i++;
                while (i < sql.length() && isIdentifierPart(sql.charAt(i))) {
                    i++;
                }
                String text = sql.substring(start, i);
                String upper = text.toUpperCase(Locale.ROOT);
                if (DENIED.contains(upper)) {
                    throw invalid("La consulta contiene una construcción SQL no permitida.");
                }
                tokens.add(new Token(text, TokenType.IDENTIFIER));
                continue;
            }
            if (Character.isDigit(current)) {
                int start = i++;
                while (i < sql.length() && Character.isDigit(sql.charAt(i))) {
                    i++;
                }
                if (i < sql.length() && sql.charAt(i) == '.') {
                    i++;
                    int fractionalStart = i;
                    while (i < sql.length() && Character.isDigit(sql.charAt(i))) {
                        i++;
                    }
                    if (fractionalStart == i) {
                        throw invalid("Literal numérico SQL no válido.");
                    }
                }
                tokens.add(new Token(sql.substring(start, i), TokenType.LITERAL));
                continue;
            }
            if (current == '.' || current == ',' || current == '=' || current == '<'
                    || current == '>' || current == '!') {
                int start = i++;
                if (i < sql.length() && (sql.charAt(i) == '='
                        || (current == '<' && sql.charAt(i) == '>'))) {
                    i++;
                }
                String symbol = sql.substring(start, i);
                if ("!".equals(symbol)) {
                    throw invalid("Operador SQL no permitido.");
                }
                tokens.add(new Token(symbol, TokenType.SYMBOL));
                continue;
            }
            throw invalid("La consulta contiene un carácter o una construcción SQL no permitida.");
        }
        return List.copyOf(tokens);
    }

    private static boolean isIdentifierStart(char value) {
        return value >= 'A' && value <= 'Z' || value >= 'a' && value <= 'z' || value == '_';
    }

    private static boolean isIdentifierPart(char value) {
        return isIdentifierStart(value) || value >= '0' && value <= '9';
    }

    private enum TokenType {
        IDENTIFIER, LITERAL, PARAMETER, SYMBOL
    }

    private record Token(String text, TokenType type) {
        boolean is(String value) {
            return text.equalsIgnoreCase(value);
        }
    }

    private static final class Parser {
        private final List<Token> tokens;
        private final Set<String> aliases = new HashSet<>();
        private final List<String> projectedColumns = new ArrayList<>();
        private final List<String> orderColumns = new ArrayList<>();
        private final List<String> columnReferences = new ArrayList<>();
        private int index;
        private int parameterCount;

        private Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        private void parse() {
            expect("SELECT");
            parseColumnList(projectedColumns);
            expect("FROM");
            parseTable();
            while (accept("INNER")) {
                expect("JOIN");
                parseTable();
                expect("ON");
                parseJoinCondition();
            }
            if (accept("WHERE")) {
                parseWhereConditions();
            }
            expect("ORDER");
            expect("BY");
            parseOrderList();
            if (index != tokens.size()) {
                throw invalid("La consulta contiene tokens fuera de la forma SELECT autorizada.");
            }
            if (projectedColumns.isEmpty() || orderColumns.isEmpty()) {
                throw invalid("La consulta debe proyectar columnas y tener orden estable.");
            }
            if (columnReferences.stream().anyMatch(reference ->
                    !aliases.contains(reference.substring(0, reference.indexOf('.'))))) {
                throw invalid("La consulta usa un alias de tabla no declarado.");
            }
        }

        private void parseColumnList(List<String> output) {
            do {
                String reference = parseColumnReference();
                output.add(reference);
                if (accept("AS")) {
                    expectIdentifier();
                }
            } while (acceptSymbol(","));
        }

        private void parseTable() {
            expect("datos");
            expectSymbol(".");
            String table = expectIdentifier().text().toLowerCase(Locale.ROOT);
            if (!TABLES.contains(table)) {
                throw invalid("Solo se permiten tablas autorizadas del esquema datos.");
            }
            if (accept("AS")) {
                // AS is accepted only for an explicit table alias.
            }
            String alias = expectIdentifier().text().toUpperCase(Locale.ROOT);
            if (RESERVED.contains(alias) || !aliases.add(alias)) {
                throw invalid("Alias de tabla no válido o duplicado.");
            }
        }

        private void parseJoinCondition() {
            do {
                parseColumnReference();
                if (!acceptSymbol("=")) {
                    throw invalid("Los JOIN deben usar igualdades explícitas.");
                }
                parseColumnReference();
            } while (accept("AND"));
        }

        private void parseWhereConditions() {
            do {
                parseColumnReference();
                if (accept("IS")) {
                    accept("NOT");
                    expect("NULL");
                } else {
                    Token operator = next();
                    if (operator == null || operator.type() != TokenType.SYMBOL
                            || !Set.of("=", "!=", "<>", "<", "<=", ">", ">=")
                                    .contains(operator.text())) {
                        if (operator == null || !operator.is("LIKE")) {
                            throw invalid("Operador WHERE no permitido.");
                        }
                    }
                    parseValue();
                }
            } while (accept("AND"));
        }

        private void parseValue() {
            Token value = next();
            if (value == null) {
                throw invalid("Falta un valor en la condición WHERE.");
            }
            if (value.type() == TokenType.PARAMETER) {
                parameterCount++;
                return;
            }
            if (value.type() == TokenType.LITERAL) {
                return;
            }
            if (value.type() == TokenType.IDENTIFIER
                    && Set.of("NULL", "TRUE", "FALSE").contains(value.text().toUpperCase(Locale.ROOT))) {
                return;
            }
            throw invalid("El valor WHERE debe ser literal o parámetro preparado.");
        }

        private void parseOrderList() {
            do {
                orderColumns.add(parseColumnReference());
                if (!accept("ASC")) {
                    accept("DESC");
                }
            } while (acceptSymbol(","));
        }

        private String parseColumnReference() {
            String alias = expectIdentifier().text().toUpperCase(Locale.ROOT);
            expectSymbol(".");
            String column = expectIdentifier().text().toUpperCase(Locale.ROOT);
            columnReferences.add(alias + "." + column);
            return alias + "." + column;
        }

        private Token expectIdentifier() {
            Token token = next();
            if (token == null || token.type() != TokenType.IDENTIFIER
                    || RESERVED.contains(token.text().toUpperCase(Locale.ROOT))) {
                throw invalid("Se esperaba un identificador SQL.");
            }
            return token;
        }

        private void expect(String keyword) {
            if (!accept(keyword)) {
                throw invalid("La consulta no cumple la gramática SELECT permitida.");
            }
        }

        private boolean accept(String keyword) {
            Token token = peek();
            if (token != null && token.type() == TokenType.IDENTIFIER && token.is(keyword)) {
                index++;
                return true;
            }
            return false;
        }

        private void expectSymbol(String symbol) {
            if (!acceptSymbol(symbol)) {
                throw invalid("La consulta no cumple la gramática SELECT permitida.");
            }
        }

        private boolean acceptSymbol(String symbol) {
            Token token = peek();
            if (token != null && token.type() == TokenType.SYMBOL && token.text().equals(symbol)) {
                index++;
                return true;
            }
            return false;
        }

        private Token peek() {
            return index < tokens.size() ? tokens.get(index) : null;
        }

        private Token next() {
            return index < tokens.size() ? tokens.get(index++) : null;
        }
    }
}
