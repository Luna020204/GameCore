package com.ourserver.gamecore.claims;

import com.ourserver.gamecore.identity.permission.PermissionAction;

/** The protected actions inside an active claim (GC-103), checked through the GC-003 permission service. */
public enum ClaimAction implements PermissionAction {
    /** Break or place blocks, empty or fill buckets, light fires. */
    BUILD("claim.build"),
    /** Open a block with an inventory: chests, barrels, furnaces, Auto-Sell Terminals and so on. */
    OPEN_CONTAINER("claim.open_container"),
    /** Use a block without building: doors, trapdoors, gates, buttons, levers, beds and the like. */
    USE_BLOCK("claim.use_block");

    private final String id;

    ClaimAction(String id) {
        this.id = id;
    }

    @Override
    public String id() {
        return id;
    }
}
