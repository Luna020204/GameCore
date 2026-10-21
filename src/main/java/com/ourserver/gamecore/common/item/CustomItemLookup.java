package com.ourserver.gamecore.common.item;

import java.util.Objects;

/**
 * Result of looking up a raw item ID, for example one read from an item's PDC.
 */
public sealed interface CustomItemLookup {

    /** The ID is well-formed and registered. */
    record Valid(CustomItemDefinition definition) implements CustomItemLookup {
        public Valid {
            Objects.requireNonNull(definition, "definition");
        }
    }

    /** The ID does not match the ID format, so it was not written by us. */
    record Malformed(String rawId) implements CustomItemLookup {
    }

    /** The ID is well-formed but no definition is registered for it. */
    record Unregistered(String id) implements CustomItemLookup {
        public Unregistered {
            Objects.requireNonNull(id, "id");
        }
    }
}
