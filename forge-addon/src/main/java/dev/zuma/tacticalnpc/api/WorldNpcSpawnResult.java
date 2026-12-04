package dev.zuma.tacticalnpc.api;

import java.util.UUID;
import javax.annotation.Nullable;

public record WorldNpcSpawnResult(Status status, @Nullable UUID npcId, String diagnostic) {
    public enum Status {
        SUCCESS, INVALID_REQUEST, INVALID_WEAPON, NO_SPACE, POSITION_DENIED, ENTITY_REJECTED
    }

    public boolean success() {
        return status == Status.SUCCESS;
    }

    static WorldNpcSpawnResult failure(Status status, String diagnostic) {
        return new WorldNpcSpawnResult(status, null, diagnostic);
    }
}
