package com.ourserver.gamecore.quarry;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.Money;
import com.ourserver.gamecore.economy.PriceCurve;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * The quarry's rules from {@code config.yml}:
 *
 * <pre>
 * quarry:
 *   enabled: true
 *   size: 200            # the quarry world's border, blocks across
 *   regrow-seconds: 300  # mined stone grows back after this long
 *   gems:
 *     quartz_gem: {chance-percent: 0.1, price: 30}
 * </pre>
 *
 * Each stone mined with a condensed pickaxe rolls once for a gem, rarest first. A gem sells to the
 * server at a fixed price that never changes.
 */
public record QuarrySettings(boolean enabled, int size, Duration regrow, Map<QuarryGems, Rule> gems) {

    public static final String PREFIX = "quarry.";

    /** One gem's chance per stone, in percent, and its price in minor units. */
    public record Rule(BigDecimal chancePercent, Money price) {
        public Rule {
            if (chancePercent.signum() < 0 || chancePercent.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new IllegalArgumentException("A gem's chance-percent must be 0-100, got " + chancePercent);
            }
            if (price.isZero()) {
                throw new IllegalArgumentException("A gem's price must be above 0");
            }
        }
    }

    public QuarrySettings {
        if (size < 32 || size > 10_000) {
            throw new IllegalArgumentException(PREFIX + "size must be 32-10000, got " + size);
        }
        if (regrow.isNegative() || regrow.isZero()) {
            throw new IllegalArgumentException(PREFIX + "regrow-seconds must be above 0");
        }
        Map<QuarryGems, Rule> copy = new EnumMap<>(QuarryGems.class);
        copy.putAll(gems);
        gems = Collections.unmodifiableMap(copy);
        BigDecimal total = gems.values().stream().map(Rule::chancePercent).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("The gem chances add up to more than 100%: " + total);
        }
    }

    public static QuarrySettings parse(Function<String, Object> config) {
        Map<QuarryGems, Rule> gems = new EnumMap<>(QuarryGems.class);
        for (QuarryGems gem : QuarryGems.values()) {
            String path = PREFIX + "gems." + gem.id() + ".";
            BigDecimal chance = decimal(config.apply(path + "chance-percent"), gem.defaultChancePercent(), path + "chance-percent");
            BigDecimal coins = decimal(config.apply(path + "price"), gem.defaultPrice(), path + "price");
            gems.put(gem, new Rule(chance, Money.parse(coins.setScale(2, java.math.RoundingMode.DOWN).toPlainString())));
        }
        Object enabled = config.apply(PREFIX + "enabled");
        return new QuarrySettings(!Boolean.FALSE.equals(enabled), whole(config.apply(PREFIX + "size"), 200, PREFIX + "size"),
                Duration.ofSeconds(whole(config.apply(PREFIX + "regrow-seconds"), 300, PREFIX + "regrow-seconds")), gems);
    }

    /**
     * The gem a stone gives for a roll in [0, 1), rarest first: the rarest takes the lowest slice of
     * the range, so each gem keeps exactly its own chance.
     */
    public Optional<QuarryGems> roll(double random) {
        BigDecimal r = BigDecimal.valueOf(random).multiply(BigDecimal.valueOf(100));
        BigDecimal edge = BigDecimal.ZERO;
        List<QuarryGems> rarestFirst = List.of(QuarryGems.FLUXITE, QuarryGems.PRISMARINE, QuarryGems.AMETHYST, QuarryGems.QUARTZ);
        for (QuarryGems gem : rarestFirst) {
            Rule rule = gems.get(gem);
            if (rule == null) {
                continue;
            }
            edge = edge.add(rule.chancePercent());
            if (r.compareTo(edge) < 0) {
                return Optional.of(gem);
            }
        }
        return Optional.empty();
    }

    /** A fixed price curve for every gem, for {@code MarketSettings.with}: the same price at any volume. */
    public Map<MarketResource, PriceCurve> curves() {
        Map<MarketResource, PriceCurve> curves = new TreeMap<>();
        gems.forEach((gem, rule) -> {
            BigDecimal price = BigDecimal.valueOf(rule.price().minor());
            curves.put(gem.resource(), new PriceCurve(price, 1, price, price));
        });
        return curves;
    }

    private static BigDecimal decimal(Object value, String fallback, String path) {
        if (value == null) {
            return new BigDecimal(fallback);
        }
        if (!(value instanceof Number) && !(value instanceof String)) {
            throw new IllegalArgumentException(path + " must be a number, got: \"" + value + "\"");
        }
        try {
            return new BigDecimal(value.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(path + " must be a number, got: \"" + value + "\"");
        }
    }

    private static int whole(Object value, int fallback, String path) {
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Integer number)) {
            throw new IllegalArgumentException(path + " must be a whole number, got: \"" + value + "\"");
        }
        return number;
    }
}
