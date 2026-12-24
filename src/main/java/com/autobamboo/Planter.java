package com.autobamboo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Walks the region in lanes nine blocks wide. At the start of a lane: step one block past the first
 * row, turn around and plant the middle block plus four on each side in one sweep. From then on keep
 * facing that way and step backwards, planting row after row.
 */
public final class Planter {
	public enum State { RUNNING, DONE, OUT_OF_BAMBOO, STUCK }

	private static final int LANE_WIDTH = 9;
	private static final int MAX_TRIES = 6;
	private static final int RETRY_TICKS = 5;
	/** How long after placing to check that the bamboo is really there. */
	private static final int VERIFY_TICKS = 30;
	/** Finished rows to skip in one tick, so a huge region does not freeze the game. */
	private static final int MAX_ROWS_PER_TICK = 500;
	private static final int MAX_PASSES = 5;
	private static final int STUCK_TICKS = 40;
	private static final int MAX_REROUTES = 3;
	private static final int MAX_FAILED_ROWS = 3;
	/** Wait before the final check, so that placements refused by the server have been rolled back. */
	private static final int SETTLE_TICKS = 30;

	private static final double ARRIVE = 0.3;
	private static final double DRIFTED = 0.7;
	/** Longer gaps in a lane are walked forwards. */
	private static final double MAX_STEP_BACK = 4.0;

	/** a = coordinate along the walking direction, b = coordinate across it. */
	private record Row(int a, int dir, int minB, int maxB) {
		int centerB() {
			return (minB + maxB) / 2;
		}
	}

	/** Rows of one lane, in walking order. */
	private record Lane(List<Row> rows) { }

	/** Planting while running: only rows at least this far behind the player, so it never runs into them. */
	private static final double RUN_BEHIND = 0.9;
	/** One game tick is 0.05 seconds: gaps like 0.07 alternate between 0.05 and 0.1 and average out. */
	private static final double SECONDS_PER_TICK = 0.05;
	/** Gaps below one tick place several blocks in the same tick, up to one row. */
	private static final int MAX_PLACES_PER_TICK = 5;
	/** Let go of "forward" for a moment when this many blocks behind are still waiting. */
	private static final int RUN_BACKLOG = 3;
	/** ...or when a waiting block is about to get out of reach. */
	private static final double RUN_LAST_CHANCE = 2.6;
	/** Blocks ahead checked for danger while running. */
	private static final int RUN_LOOK_AHEAD = 2;
	private static final double RUN_ARRIVE = 1.0;
	private static final double RUN_SIDEWAYS = 0.3;

	private final Region region;
	private final Body body;
	private final boolean alongX;
	/** Placed a moment ago, waiting to be checked. */
	private record Placed(Cell cell, int row, long tick) { }

	private final Deque<Placed> placed = new ArrayDeque<>();
	private final Map<Long, Integer> tries = new HashMap<>();

	private List<Row> rows;
	private int index;
	private int pass = 1;
	private State state = State.RUNNING;

	private boolean planting;
	private final List<Lane> lanes = new ArrayList<>();
	private int laneIndex;
	private boolean laneStarted;
	/** Set once every lane was run through, or running is not possible; leftovers are then planted the normal way. */
	private boolean runDone;
	private boolean inRun;
	/** Tick from which the next block may be placed at speed 11. */
	private double nextPlaceAt;
	/** Running direction in the current lane. */
	private int runDir;
	/** The row planted last, while the player still stands behind it facing it; otherwise null. */
	private Row facingRow;
	private int timer;
	private long ticks;

	/** Corner points still to visit, as {x, z}; null when a route has to be worked out. */
	private Deque<int[]> route;
	private double bestDistance = Double.MAX_VALUE;
	private int ticksWithoutProgress;
	private int reroutes;
	private int failedRows;

	public Planter(Region region, Body body, boolean alongX) {
		this.region = region;
		this.body = body;
		this.alongX = alongX;
		this.rows = planRows();

		for (Row row : rows) {
			Lane last = lanes.isEmpty() ? null : lanes.getLast();

			if (last == null || last.rows.getFirst().minB != row.minB || last.rows.getFirst().dir != row.dir) {
				lanes.add(new Lane(new ArrayList<>()));
			}

			lanes.getLast().rows.add(row);
		}
	}

	public State state() {
		return state;
	}

	/** Carries on from the row where it stopped. */
	public void resume() {
		state = State.RUNNING;
		planting = false;
		facingRow = null;
		laneStarted = false;
		timer = 0;
		failedRows = 0;
		tries.clear();
		resetWalk();
	}

	public void tick() {
		if (state != State.RUNNING) {
			return;
		}

		ticks++;

		if (timer > 0) {
			timer--;
			return;
		}

		if (!runDone && body.plantsWhileRunning()) {
			runTick();
			return;
		}

		for (int looked = 0; index < rows.size(); looked++) {
			if (looked >= MAX_ROWS_PER_TICK) {
				return;
			}

			Row row = rows.get(index);
			List<Cell> todo = new ArrayList<>();
			boolean unknown = false;

			for (int b : plantingOrder(row)) {
				Cell cell = scan(row.a, b);
				// Later rounds only fix what is known to be missing.
				unknown |= pass == 1 && cell.status() == Cell.Status.UNKNOWN;

				if (cell.status() == Cell.Status.PENDING && !gaveUp(cell)) {
					todo.add(cell);
				}
			}

			if (todo.isEmpty() && !unknown) {
				nextRow();
				goBackForMissed();
				continue;
			}

			int standA = unknown ? row.a + row.dir : chooseStand(row, todo.getFirst().y() + 1);

			if (standA == Body.NO_FLOOR) {
				todo.forEach(this::giveUp);
				continue;
			}

			work(row, todo, standA);
			return;
		}

		finishPass();
	}

	/**
	 * Speed 11: run through each lane once, planting the rows that were just passed. The player never
	 * stands still: when planting falls behind, "forward" is let go for a moment and the player coasts.
	 */
	private void runTick() {
		inRun = true;

		if (laneIndex >= lanes.size()) {
			endRun();
			return;
		}

		List<Row> lane = lanes.get(laneIndex).rows;
		int dir = lane.getFirst().dir;
		int center = lane.getFirst().centerB();

		if (!laneStarted) {
			Row first = null;

			for (Row row : lane) {
				if (hasWork(row, true, true)) {
					first = row;
					break;
				}
			}

			if (first == null) {
				nextLane();
				return;
			}

			int startA = first.a - dir;

			// Run there too, and carry straight on without stopping.
			// Close to the middle column: from there the outer blocks of a nine-wide row are just in reach.
			if (Math.hypot(startA + 0.5 - posA(), center + 0.5 - posB()) > RUN_ARRIVE
					|| Math.abs(center + 0.5 - posB()) > RUN_SIDEWAYS) {
				body.setSprinting(true);
				walk(first, List.of(), startA, center);
				return;
			}

			resetWalk();
			laneStarted = true;
			runDir = dir;
		}

		if (!plantBehind(lane)) {
			return; // out of bamboo
		}

		int backlog = 0;
		boolean lastChance = false;

		for (Row row : lane) {
			double behind = (posA() - (row.a + 0.5)) * runDir;

			if (behind < RUN_BEHIND || behind > 5.0) {
				continue;
			}

			for (int b = row.minB; b <= row.maxB; b++) {
				Cell cell = scan(row.a, b);

				if (cell.status() == Cell.Status.PENDING && !gaveUp(cell) && body.canReach(cell)) {
					backlog++;
					lastChance |= behind >= RUN_LAST_CHANCE;
				}
			}
		}

		int endA = lane.getLast().a + 2 * runDir;

		if ((posA() - (endA + 0.5)) * runDir >= -RUN_ARRIVE) {
			if (backlog > 0) {
				body.stopWalking(); // end of the lane: plant what is left behind first
			} else {
				nextLane();
			}

			return;
		}

		// Lava, a drop or a wall just ahead: leave this lane to the careful walking at the end.
		for (int step = 1; step <= RUN_LOOK_AHEAD; step++) {
			int aheadA = (int) Math.floor(posA()) + step * runDir;

			if ((endA - aheadA) * runDir > 0 && body.feetLevel(alongX ? aheadA : center, alongX ? center : aheadA,
					(int) Math.floor(body.y() + 0.2)) == Body.NO_FLOOR) {
				body.stopWalking();

				if (backlog == 0) {
					nextLane();
				}

				return;
			}
		}

		if (lastChance || backlog >= RUN_BACKLOG) {
			body.stopWalking(); // coast: the player keeps sliding forward, just slower
			return;
		}

		body.setSprinting(true);
		walk(lane.getFirst(), List.of(), endA, center);
	}

	private boolean hasWork(Row row, boolean withCenter, boolean unknownToo) {
		for (int b = row.minB; b <= row.maxB; b++) {
			if (b == row.centerB() && !withCenter) {
				continue;
			}

			Cell cell = scan(row.a, b);

			if (unknownToo && cell.status() == Cell.Status.UNKNOWN || cell.status() == Cell.Status.PENDING && !gaveUp(cell)) {
				return true;
			}
		}

		return false;
	}

	/** Places at most one block behind the player; false when the bamboo ran out. */
	private boolean plantBehind(List<Row> lane) {
		if (ticks < nextPlaceAt) {
			return true;
		}

		int placedThisTick = 0;

		// The row furthest behind first: it is the next to get out of reach.
		for (int i = 0; i < lane.size(); i++) {
			Row row = runDir == lane.getFirst().dir ? lane.get(i) : lane.get(lane.size() - 1 - i);
			double behind = (posA() - (row.a + 0.5)) * runDir;

			if (behind < RUN_BEHIND || behind > 5.0) {
				continue;
			}

			for (int b = row.minB; b <= row.maxB; b++) {
				Cell cell = scan(row.a, b);

				if (cell.status() != Cell.Status.PENDING || gaveUp(cell) || !body.canReach(cell)) {
					continue;
				}

				switch (body.holdBamboo()) {
					case EMPTY -> {
						finish(State.OUT_OF_BAMBOO);
						return false;
					}
					case WAIT -> {
						return true;
					}
					case READY -> {
						tries.merge(key(cell), 1, Integer::sum);
						body.place(cell);
						placedNow();

						if (ticks < nextPlaceAt || ++placedThisTick >= MAX_PLACES_PER_TICK) {
							return true;
						}
					}
				}
			}
		}

		return true;
	}

	/** Next block at speed 11 in 0.07 seconds on average; never two in the same tick. */
	private void placedNow() {
		double gap = body.placeSeconds() / SECONDS_PER_TICK;
		// From one tick up, never two blocks in the same tick.
		nextPlaceAt = Math.max(nextPlaceAt + gap, ticks + (gap >= 1.0 ? Math.max(gap - 1.0, 1.0e-6) : gap - 1.0));
	}

	private void nextLane() {
		laneIndex++;
		laneStarted = false;
		resetWalk();
	}

	/** Everything was run through; what is still missing is planted the normal way. */
	private void endRun() {
		runDone = true;
		inRun = false;
		index = 0;
		body.setSprinting(false);
		body.stopWalking();
		resetWalk();
	}

	private void work(Row row, List<Cell> todo, int standA) {
		double targetA = standA + 0.5;
		double targetB = row.centerB() + 0.5;
		double distance = Math.hypot(targetA - posA(), targetB - posB());

		if (planting && distance > DRIFTED) {
			planting = false;
		}

		if (!planting) {
			if (distance > ARRIVE) {
				walk(row, todo, standA, row.centerB());
				return;
			}

			body.stopWalking();
			resetWalk();
			failedRows = 0;
			planting = true;
			facingRow = row;
			// Turn round towards the row straight away.
			if (!todo.isEmpty()) {
				body.lookAtTop(todo.getFirst());
			}
			return;
		}

		if (todo.isEmpty()) {
			return; // standing next to a chunk that is still loading
		}

		Cell cell = todo.getFirst();

		if (!body.canReach(cell)) {
			giveUp(cell);
			return;
		}

		body.lookAtTop(cell);

		if (!body.isLookingAtTop(cell)) {
			return;
		}

		// No turning in between at speed 11: keep the same pace as when running.
		if (body.plantsWhileRunning() && ticks < nextPlaceAt) {
			return;
		}

		switch (body.holdBamboo()) {
			case EMPTY -> finish(State.OUT_OF_BAMBOO);
			case WAIT -> timer = 1;
			case READY -> {
				tries.merge(key(cell), 1, Integer::sum);
				body.place(cell);
				placed.add(new Placed(cell, index, ticks));

				placedNow();

				if (body.scan(cell.x(), cell.z()).status() == Cell.Status.PENDING) {
					timer = RETRY_TICKS; // nothing happened: don't use up all tries at once
				}
			}
		}
	}

	private void walk(Row row, List<Cell> todo, int targetA, int targetB) {
		int targetX = alongX ? targetA : targetB;
		int targetZ = alongX ? targetB : targetA;

		if (route == null) {
			List<int[]> found = PathFinder.find(body, region, targetX, targetZ);
			// No known way (unloaded chunks, big steps...): just try the straight line.
			route = new ArrayDeque<>(found != null ? found : List.of(new int[] {targetX, targetZ}));
			bestDistance = Double.MAX_VALUE;
			ticksWithoutProgress = 0;
		}

		while (route.size() > 1 && distanceTo(route.getFirst()) <= ARRIVE) {
			route.removeFirst();
			bestDistance = Double.MAX_VALUE;
		}

		int[] point = route.getFirst();
		double distance = distanceTo(point);

		if (distance < bestDistance - 0.2) {
			bestDistance = distance;
			ticksWithoutProgress = 0;
		} else {
			ticksWithoutProgress++;
		}

		if (ticksWithoutProgress <= STUCK_TICKS && !body.dangerTowards(point[0] + 0.5, point[1] + 0.5)) {
			if (canStepBack(row, todo, targetA, targetB)) {
				body.stepBack(point[0] + 0.5, point[1] + 0.5, todo.getFirst());
			} else if (!body.walkTowards(point[0] + 0.5, point[1] + 0.5)) {
				ticksWithoutProgress = 0; // turning on the spot is not being stuck
			}

			return;
		}

		body.stopWalking();
		route = null;

		if (inRun && ++reroutes > MAX_REROUTES) {
			endRun(); // something is in the way: give up running and walk instead
			return;
		}

		if (!inRun && ++reroutes > MAX_REROUTES) {
			// Leave this row; several in a row means the player is really stuck.
			todo.forEach(this::giveUp);

			if (++failedRows >= MAX_FAILED_ROWS || todo.isEmpty()) {
				finish(State.STUCK);
			} else {
				nextRow();
			}
		}
	}

	/** Is the next place to stand straight behind the player, in the same lane as the row just planted? */
	private boolean canStepBack(Row row, List<Cell> todo, int targetA, int targetB) {
		if (facingRow == null || facingRow.dir != row.dir || facingRow.minB != row.minB
				|| todo.isEmpty() || route.size() != 1 || reroutes > 0) {
			return false;
		}

		double behind = (targetA + 0.5 - posA()) * row.dir;
		return behind > 0 && behind <= MAX_STEP_BACK && Math.abs(targetB + 0.5 - posB()) <= DRIFTED;
	}

	private double distanceTo(int[] point) {
		return Math.hypot(point[0] + 0.5 - body.x(), point[1] + 0.5 - body.z());
	}

	private void resetWalk() {
		route = null;
		reroutes = 0;
	}

	private void nextRow() {
		index++;
		planting = false;
		resetWalk();
	}

	/** Bamboo that vanished again was refused by the server: return to the earliest such row. */
	private void goBackForMissed() {
		int missedRow = index;

		while (!placed.isEmpty() && ticks - placed.getFirst().tick >= VERIFY_TICKS) {
			Placed check = placed.removeFirst();
			Cell now = body.scan(check.cell.x(), check.cell.z());

			if (now.status() == Cell.Status.PENDING && !gaveUp(now)) {
				missedRow = Math.min(missedRow, check.row);
			} else if (now.status() == Cell.Status.PLANTED) {
				tries.remove(key(now));
			}
		}

		// Finished rows in between are skipped, so it walks straight back here afterwards.
		index = missedRow;
	}

	private void finishPass() {
		body.stopWalking();

		if (index == rows.size()) {
			index++;
			timer = SETTLE_TICKS;
			return;
		}

		boolean left = false;

		for (Row row : rows) {
			for (int b = row.minB; b <= row.maxB && !left; b++) {
				Cell cell = scan(row.a, b);
				left = cell.status() == Cell.Status.PENDING && !gaveUp(cell);
			}
		}

		if (!left || pass >= MAX_PASSES) {
			finish(State.DONE);
			return;
		}

		pass++;
		index = 0;
		placed.clear();
		rows = planRows();
	}

	private void finish(State result) {
		body.stopWalking();
		state = result;
	}

	/** Lanes in a zig-zag, starting from the corner nearest to the player. */
	private List<Row> planRows() {
		int minA = alongX ? region.minX() : region.minZ();
		int maxA = alongX ? region.maxX() : region.maxZ();
		int minB = alongX ? region.minZ() : region.minX();
		int maxB = alongX ? region.maxZ() : region.maxX();

		List<int[]> lanes = new ArrayList<>();

		for (int b = minB; b <= maxB; b += LANE_WIDTH) {
			lanes.add(new int[] {b, Math.min(b + LANE_WIDTH - 1, maxB)});
		}

		if (posB() > (minB + maxB + 1) / 2.0) {
			lanes = lanes.reversed();
		}

		int dir = posA() > (minA + maxA + 1) / 2.0 ? -1 : 1;
		List<Row> result = new ArrayList<>();

		for (int[] lane : lanes) {
			for (int i = 0; i <= maxA - minA; i++) {
				result.add(new Row(dir > 0 ? minA + i : maxA - i, dir, lane[0], lane[1]));
			}

			dir = -dir;
		}

		return result;
	}

	/**
	 * From one end of the row to the other. The next row starts at the end where this one stopped, so
	 * the view can stay there while stepping back.
	 */
	private static List<Integer> plantingOrder(Row row) {
		List<Integer> order = new ArrayList<>();

		for (int b = row.minB; b <= row.maxB; b++) {
			order.add(b);
		}

		return (row.a & 1) == 0 ? order : order.reversed();
	}

	/** Normally one block past the row; on the row itself when there is a wall or water behind it. */
	private int chooseStand(Row row, int feetY) {
		for (int a : new int[] {row.a + row.dir, row.a, row.a - row.dir}) {
			if (body.feetLevel(alongX ? a : row.centerB(), alongX ? row.centerB() : a, feetY) != Body.NO_FLOOR) {
				return a;
			}
		}

		return Body.NO_FLOOR;
	}

	private Cell scan(int a, int b) {
		return alongX ? body.scan(a, b) : body.scan(b, a);
	}

	private double posA() {
		return alongX ? body.x() : body.z();
	}

	private double posB() {
		return alongX ? body.z() : body.x();
	}

	private boolean gaveUp(Cell cell) {
		return tries.getOrDefault(key(cell), 0) >= MAX_TRIES;
	}

	private void giveUp(Cell cell) {
		tries.put(key(cell), MAX_TRIES);
	}

	private static long key(Cell cell) {
		return ((long) cell.x() << 32) | (cell.z() & 0xFFFFFFFFL);
	}
}
