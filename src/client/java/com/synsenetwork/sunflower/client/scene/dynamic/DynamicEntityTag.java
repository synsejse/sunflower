package com.synsenetwork.sunflower.client.scene.dynamic;

/** What Sunflower remembers about the entity behind an {@code EntityRenderState}; every state implements it. */
public interface DynamicEntityTag extends OutOfViewTag {
    /** The entity's network id, stable across frames, or 0 if the state was not extracted from the level. */
    int sunflower$entityId();

    void sunflower$setEntityId(int entityId);
}
