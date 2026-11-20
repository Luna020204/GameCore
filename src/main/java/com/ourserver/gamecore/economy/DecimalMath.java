package com.ourserver.gamecore.economy;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * The natural logarithm on {@link BigDecimal}, because the economy never uses binary floating point.
 *
 * <p>Range reduction by powers of two, then {@code ln(x) = 2 atanh((x - 1) / (x + 1))}, whose series
 * converges by a factor of at least 9 per term once {@code x} is in [1, 2].
 */
final class DecimalMath {

    /** Precision of every intermediate value: far more digits than the largest amount has. */
    static final MathContext CONTEXT = new MathContext(50, RoundingMode.HALF_EVEN);

    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    // Stop once a term is below this; well under the last of the 50 digits.
    private static final BigDecimal EPSILON = new BigDecimal("1e-60");
    private static final BigDecimal LN_2 = atanhTimesTwo(BigDecimal.ONE.divide(BigDecimal.valueOf(3), CONTEXT));

    private DecimalMath() {
    }

    /**
     * {@code ln(x)} to {@link #CONTEXT}'s precision.
     *
     * @throws IllegalArgumentException if {@code x} is not positive
     */
    static BigDecimal ln(BigDecimal x) {
        Objects.requireNonNull(x, "x");
        if (x.signum() <= 0) {
            throw new IllegalArgumentException("ln is only defined for positive values, got " + x);
        }
        BigDecimal m = x;
        int powersOfTwo = 0;
        while (m.compareTo(TWO) > 0) {
            m = m.divide(TWO, CONTEXT);
            powersOfTwo++;
        }
        while (m.compareTo(BigDecimal.ONE) < 0) {
            m = m.multiply(TWO, CONTEXT);
            powersOfTwo--;
        }
        BigDecimal y = m.subtract(BigDecimal.ONE).divide(m.add(BigDecimal.ONE), CONTEXT);
        return atanhTimesTwo(y).add(LN_2.multiply(BigDecimal.valueOf(powersOfTwo), CONTEXT), CONTEXT);
    }

    // 2 * (y + y^3/3 + y^5/5 + ...), for 0 <= y <= 1/3.
    private static BigDecimal atanhTimesTwo(BigDecimal y) {
        BigDecimal ySquared = y.multiply(y, CONTEXT);
        BigDecimal power = y;
        BigDecimal sum = BigDecimal.ZERO;
        for (int n = 1; ; n += 2) {
            BigDecimal term = power.divide(BigDecimal.valueOf(n), CONTEXT);
            sum = sum.add(term, CONTEXT);
            if (term.abs().compareTo(EPSILON) < 0) {
                return sum.multiply(TWO, CONTEXT);
            }
            power = power.multiply(ySquared, CONTEXT);
        }
    }
}
