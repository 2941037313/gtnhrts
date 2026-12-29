package com.rtsforeman.legacy.ui.screen;

import java.math.BigInteger;

/** 下单数量只接受整数和四则运算。按分数计算中间值，避免先整除或浮点舍入改变订单。 */
final class QuantityExpression {
    static final int MAX_LENGTH = 64;

    enum Error { SYNTAX, DIVIDE_BY_ZERO, FRACTION, RANGE, TOO_LONG }

    record Result(int amount, Error error) {
        boolean valid() { return error == null; }
    }

    private final String input;
    private int pos;

    private QuantityExpression(String input) {
        this.input = input;
    }

    static Result evaluate(String input, int max) {
        if (input == null || input.isEmpty()) return new Result(0, Error.SYNTAX);
        if (input.length() > MAX_LENGTH) return new Result(0, Error.TOO_LONG);
        QuantityExpression parser = new QuantityExpression(input);
        try {
            Fraction value = parser.sum();
            if (parser.pos != input.length()) return new Result(0, Error.SYNTAX);
            BigInteger[] result = value.n.divideAndRemainder(value.d);
            if (result[1].signum() != 0) return new Result(0, Error.FRACTION);
            if (result[0].signum() <= 0 || result[0].compareTo(BigInteger.valueOf(max)) > 0) {
                return new Result(0, Error.RANGE);
            }
            return new Result(result[0].intValue(), null);
        } catch (NumberFormatException e) {
            return new Result(0, Error.SYNTAX);
        } catch (ArithmeticException e) {
            return new Result(0, Error.DIVIDE_BY_ZERO);
        }
    }

    static char normalize(char c) {
        if (c >= '！' && c <= '～') c -= 0xFEE0;
        return switch (c) {
            case '×', 'x', 'X' -> '*';
            case '÷' -> '/';
            case '−' -> '-';
            default -> c;
        };
    }

    private boolean take(char token) {
        while (pos < input.length() && Character.isWhitespace(input.charAt(pos))) pos++;
        if (pos == input.length() || normalize(input.charAt(pos)) != token) return false;
        pos++;
        return true;
    }

    // 表达式长度同时限制递归深度和中间分数的位数，无需逐步约分。
    private record Fraction(BigInteger n, BigInteger d) {}

    private Fraction sum() {
        Fraction left = product();
        while (true) {
            boolean add = take('+');
            if (!add && !take('-')) return left;
            Fraction right = product();
            BigInteger a = left.n.multiply(right.d);
            BigInteger b = right.n.multiply(left.d);
            left = new Fraction(add ? a.add(b) : a.subtract(b), left.d.multiply(right.d));
        }
    }

    private Fraction product() {
        Fraction left = factor();
        while (true) {
            boolean multiply = take('*');
            if (!multiply && !take('/')) return left;
            Fraction right = factor();
            if (!multiply && right.n.signum() == 0) throw new ArithmeticException();
            left = multiply
                    ? new Fraction(left.n.multiply(right.n), left.d.multiply(right.d))
                    : new Fraction(left.n.multiply(right.d), left.d.multiply(right.n));
        }
    }

    private Fraction factor() {
        if (take('+')) return factor();
        if (take('-')) {
            Fraction value = factor();
            return new Fraction(value.n.negate(), value.d);
        }
        if (take('(')) {
            Fraction value = sum();
            if (!take(')')) throw new NumberFormatException();
            return value;
        }
        int start = pos;
        while (pos < input.length()) {
            char c = normalize(input.charAt(pos));
            if (c < '0' || c > '9') break;
            pos++;
        }
        if (start == pos) throw new NumberFormatException();
        return new Fraction(new BigInteger(input.substring(start, pos)), BigInteger.ONE);
    }
}
