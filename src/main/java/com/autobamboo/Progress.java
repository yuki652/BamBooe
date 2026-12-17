package com.autobamboo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/** Knows which blocks of the whole region still need bamboo. Unloaded chunks keep their last known answer. */
final class Progress {
	/** Neighbouring blocks along x that still need bamboo, all at the same height. */
	record Strip(int x, int y, int z, int length) { }

	private static final byte NOT_SEEN = 0;
	private static final byte FINISHED = 1;
	/** This value and up: still to plant, at the region's lowest height plus the difference. */
	private static final byte PENDING = 2;

	private final Region region;
	private final BiFunction<Integer, Integer, Cell> scanner;
	private final byte[] known;
	private final List<List<Strip>> rows = new ArrayList<>();
	private int left;

	Progress(Region region, BiFunction<Integer, Integer, Cell> scanner) {
		this.region = region;
		this.scanner = scanner;
		this.known = new byte[(int) region.area()];
		this.left = known.length;

		for (int z = region.minZ(); z <= region.maxZ(); z++) {
			rows.add(List.of());
		}
	}

	/** Blocks still to plant, counting those that were never loaded yet. */
	int left() {
		return left;
	}

	void scanAll() {
		scan(region.minX(), region.maxX(), region.minZ(), region.maxZ());
	}

	/** A quick look at the blocks being planted right now. */
	void scanAround(int x, int z, int radius) {
		scan(Math.max(region.minX(), x - radius), Math.min(region.maxX(), x + radius),
				Math.max(region.minZ(), z - radius), Math.min(region.maxZ(), z + radius));
	}

	/** Everything still to plant, in the whole region. */
	List<Strip> strips() {
		List<Strip> all = new ArrayList<>();
		rows.forEach(all::addAll);
		return all;
	}

	private void scan(int fromX, int toX, int fromZ, int toZ) {
		for (int z = fromZ; z <= toZ; z++) {
			boolean changed = false;

			for (int x = fromX; x <= toX; x++) {
				changed |= look(x, z);
			}

			if (changed) {
				rows.set(z - region.minZ(), findStrips(z));
			}
		}
	}

	/** Returns whether the answer for this block is different from before. */
	private boolean look(int x, int z) {
		Cell cell = scanner.apply(x, z);

		if (cell.status() == Cell.Status.UNKNOWN) {
			return false;
		}

		int index = index(x, z);
		byte before = known[index];
		byte now = cell.status() == Cell.Status.PENDING ? (byte) (PENDING + cell.y() - region.minY()) : FINISHED;

		if (before != FINISHED && now == FINISHED) {
			left--;
		} else if (before == FINISHED && now != FINISHED) {
			left++;
		}

		known[index] = now;
		return before != now;
	}

	private List<Strip> findStrips(int z) {
		List<Strip> strips = new ArrayList<>();
		int start = region.minX();

		while (start <= region.maxX()) {
			byte value = known[index(start, z)];
			int end = start + 1;

			while (end <= region.maxX() && known[index(end, z)] == value) {
				end++;
			}

			if (value != NOT_SEEN && value != FINISHED) {
				strips.add(new Strip(start, region.minY() + value - PENDING, z, end - start));
			}

			start = end;
		}

		return strips;
	}

	private int index(int x, int z) {
		return (z - region.minZ()) * region.sizeX() + x - region.minX();
	}
}
