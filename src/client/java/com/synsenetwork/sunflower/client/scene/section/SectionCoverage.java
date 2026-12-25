package com.synsenetwork.sunflower.client.scene.section;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Positions that distant terrain has to leave out: those in full detail in this frame's TLAS, counted once per section
 * mesh across all its BLASes, and those that have been cleared out. Replacing a section at the same position cancels
 * its removal. Compaction changes only the address, never the coverage.
 */
public final class SectionCoverage {
    private final Long2IntOpenHashMap counts = new Long2IntOpenHashMap();
    /** Sections whose last visible block is gone, which distant terrain may have saved. Counted too. */
    private final LongSet emptied = new LongOpenHashSet();
    private final LongSet newlyEmptied = new LongOpenHashSet();
    private final LongSet changes = new LongOpenHashSet();
    private final LongSet positions = LongSets.unmodifiable(this.counts.keySet());
    private final LongSet changed = LongSets.unmodifiable(this.changes);
    private final LongSet newlyEmptiedView = LongSets.unmodifiable(this.newlyEmptied);

    /** All positions as {@link SectionPos#asLong}, valid until the next section update. */
    public LongSet positions() {
        return this.positions;
    }

    /** Positions that arrived or left in this update. */
    public LongSet changed() {
        return this.changed;
    }

    /** Those whose last visible block has gone in this update. */
    public LongSet newlyEmptied() {
        return this.newlyEmptiedView;
    }

    void beginFrame() {
        this.changes.clear();
        this.newlyEmptied.clear();
    }

    void add(BlockPos origin) {
        long pos = SectionPos.asLong(origin);
        this.add(pos);
        this.left(pos);
    }

    void remove(BlockPos origin) {
        this.remove(SectionPos.asLong(origin));
    }

    /** Nothing is left to see of the section at this position. */
    void emptied(long pos) {
        if (this.emptied.add(pos)) {
            this.newlyEmptied.add(pos);
            this.add(pos);
        }
    }

    /** Vanilla no longer knows whether the section at this position is empty. */
    void left(long pos) {
        if (this.emptied.remove(pos)) {
            this.remove(pos);
        }
    }

    private void add(long pos) {
        if (this.counts.addTo(pos, 1) == 0) {
            this.toggle(pos);
        }
    }

    private void remove(long pos) {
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
        this.emptied.clear();
        this.newlyEmptied.clear();
        this.changes.clear();
    }
}
