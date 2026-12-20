package com.synsenetwork.sunflower.client.scene.section;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Full-detail positions in this frame's TLAS, counted once per section mesh across all its BLASes. Replacing a
 * section at the same position cancels its removal. Compaction changes only the address, never the coverage.
 */
public final class SectionCoverage {
    private final Long2IntOpenHashMap counts = new Long2IntOpenHashMap();
    private final LongSet changes = new LongOpenHashSet();
    private final LongSet positions = LongSets.unmodifiable(this.counts.keySet());
    private final LongSet changed = LongSets.unmodifiable(this.changes);

    /** All positions as {@link SectionPos#asLong}, valid until the next section update. */
    public LongSet positions() {
        return this.positions;
    }

    /** Positions that arrived or left in this update. */
    public LongSet changed() {
        return this.changed;
    }

    void beginFrame() {
        this.changes.clear();
    }

    void add(BlockPos origin) {
        long pos = SectionPos.asLong(origin);
        if (this.counts.addTo(pos, 1) == 0) {
            this.toggle(pos);
        }
    }

    void remove(BlockPos origin) {
        long pos = SectionPos.asLong(origin);
        if (this.counts.addTo(pos, -1) == 1) {
            this.counts.remove(pos);
            this.toggle(pos);
        }
    }

    private void toggle(long pos) {
        if (!this.changes.add(pos)) {
            this.changes.remove(pos);
        }
    }

    void clear() {
        this.counts.clear();
        this.changes.clear();
    }
}
