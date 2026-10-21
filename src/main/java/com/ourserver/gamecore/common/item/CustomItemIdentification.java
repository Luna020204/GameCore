package com.ourserver.gamecore.common.item;

import org.bukkit.Material;
import java.util.Objects;

/**
 * Result of identifying an {@code ItemStack} from its PDC. Only {@link Valid}
 * means the item may be used as the custom item; what to do with
 * {@link Outdated} items is up to the caller.
 */
public sealed interface CustomItemIdentification {

    /** The item carries no custom item ID. Renamed vanilla items end up here. */
    record NotCustom() implements CustomItemIdentification {
    }

    /** Registered ID, matching material and the current version. */
    record Valid(CustomItemDefinition definition) implements CustomItemIdentification {
        public Valid {
            Objects.requireNonNull(definition, "definition");
        }
    }

    /** Registered ID and matching material, created under an older definition version. */
    record Outdated(CustomItemDefinition definition, int storedVersion) implements CustomItemIdentification {
        public Outdated {
            Objects.requireNonNull(definition, "definition");
        }
    }

    /**
     * The ID is not a string or does not match the ID format, so we did not
     * write it. {@code rawId} is null when the stored value is not a string.
     */
    record Malformed(String rawId) implements CustomItemIdentification {
    }

    /** The ID is well-formed but no definition is registered for it. */
    record Unregistered(String id) implements CustomItemIdentification {
        public Unregistered {
            Objects.requireNonNull(id, "id");
        }
    }

    /** The ID is registered, but the item's material is not the definition's base material. */
    record MaterialMismatch(CustomItemDefinition definition, Material actual) implements CustomItemIdentification {
        public MaterialMismatch {
            Objects.requireNonNull(definition, "definition");
            Objects.requireNonNull(actual, "actual");
        }
    }

    /**
     * The ID is registered, but the stored version is missing, below 1, or
     * newer than the definition. {@code storedVersion} is null when missing.
     */
    record InvalidVersion(CustomItemDefinition definition, Integer storedVersion) implements CustomItemIdentification {
        public InvalidVersion {
            Objects.requireNonNull(definition, "definition");
        }
    }
}
