package com.ourserver.gamecore.terminal;

import com.ourserver.gamecore.economy.MarketResource;
import com.ourserver.gamecore.economy.TransactionId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.TreeMap;

/** Immutable sale intent stored alongside the still-reserved stacks in one barrel. */
record ReservedSale(UUID id, UUID recipient, Map<Integer, String> slots, Map<MarketResource, Long> quantities) {
    ReservedSale {
        slots = Map.copyOf(slots);
        quantities = Map.copyOf(quantities);
        if (slots.isEmpty() || quantities.isEmpty()
                || slots.entrySet().stream().anyMatch(e -> e.getKey() < 0 || e.getKey() >= 27
                        || !e.getValue().matches("[0-9a-f]{64}"))
                || quantities.values().stream().anyMatch(n -> n <= 0)) {
            throw new IllegalArgumentException("Invalid terminal sale reservation");
        }
    }

    TransactionId transaction() {
        return TransactionId.of("terminal:" + id);
    }

    String encode() {
        return "1|" + id + "|" + recipient + "|" + entries(slots) + "|" + entries(quantities);
    }

    private static String entries(Map<?, ?> map) {
        return map.entrySet().stream().map(e -> (e.getKey() instanceof MarketResource resource ? resource.code() : e.getKey()) + ":" + e.getValue()).sorted()
                .collect(Collectors.joining(","));
    }

    static ReservedSale decode(String encoded) {
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != 5 || !fields[0].equals("1")) {
            throw new IllegalArgumentException("Unknown reservation format");
        }
        Map<Integer, String> slots = new HashMap<>();
        for (String entry : fields[3].split(",")) {
            String[] pair = entry.split(":", 2);
            slots.put(Integer.parseInt(pair[0]), pair[1]);
        }
        Map<MarketResource, Long> quantities = new TreeMap<>();
        for (String entry : fields[4].split(",")) {
            String[] pair = entry.split(":", 2);
            quantities.put(MarketResource.fromCode(pair[0]).orElseGet(() -> MarketResource.block(pair[0])),
                    Long.parseLong(pair[1]));
        }
        return new ReservedSale(UUID.fromString(fields[1]), UUID.fromString(fields[2]), slots, quantities);
    }
}
