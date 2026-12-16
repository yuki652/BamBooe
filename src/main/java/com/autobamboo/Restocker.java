package com.autobamboo;

/**
 * One trip for more bamboo: /home stock, wait, open a barrel, shift-click bamboo, /back, wait.
 * Free of Minecraft types, like {@link Planter}, so it can be simulated.
 */
final class Restocker {
	/** What the trip needs from the game. */
	interface Port {
		void command(String command);

		/** Has the player been moved away from where the trip started? */
		boolean isAway();

		/** Picks the nearest barrel in reach that was not picked before on this trip. */
		boolean findBarrel();

		/** Turns towards the barrel; true once looking at it. */
		boolean lookAtBarrel();

		void openBarrel();

		boolean isBarrelOpen();

		/** Shift-clicks one stack of bamboo; false when the barrel has none. */
		boolean takeStack();

		void closeBarrel();

		int bambooCount();
	}

	enum Result { RUNNING, READY, FAILED }

	private enum Phase { GO_HOME, ARRIVE, AIM, OPENING, TAKE, TAKEN, CLOSE, GO_BACK, RETURN }

	private static final int TELEPORT_TICKS = 60;
	/** Extra patience after the three seconds, for a slow server or a teleport countdown. */
	private static final int EXTRA_TICKS = 140;
	private static final int AIM_TIMEOUT = 100;
	private static final int OPEN_TIMEOUT = 40;
	private static final int OPEN_ATTEMPTS = 3;
	private static final int CONTENTS_TICKS = 10;
	private static final int CLICK_TICKS = 8;

	private final Port port;
	private final int stacks;

	private Phase phase = Phase.GO_HOME;
	private int ticks;
	private int taken;
	private int attempts;
	private int countBefore;
	private String problem;
	private Result result = Result.RUNNING;

	Restocker(Port port, int stacks) {
		this.port = port;
		this.stacks = stacks;
	}

	/** Why it failed, for the player. */
	String problem() {
		return problem;
	}

	Result tick() {
		if (result != Result.RUNNING) {
			return result;
		}

		ticks++;

		switch (phase) {
			case GO_HOME -> {
				port.command("home stock");
				enter(Phase.ARRIVE);
			}
			case ARRIVE -> arrive();
			case AIM -> {
				if (port.lookAtBarrel() || ticks > AIM_TIMEOUT) {
					port.openBarrel();
					enter(Phase.OPENING);
				}
			}
			case OPENING -> opening();
			case TAKE -> take();
			case TAKEN -> checkTaken();
			case CLOSE -> {
				if (ticks == 1) {
					port.closeBarrel();
				} else if (ticks > CLICK_TICKS) {
					nextBarrelOrBack();
				}
			}
			case GO_BACK -> {
				port.command("back");
				enter(Phase.RETURN);
			}
			case RETURN -> {
				if (ticks >= TELEPORT_TICKS && !port.isAway()) {
					result = taken > 0 ? Result.READY : Result.FAILED;
				} else if (ticks >= TELEPORT_TICKS + EXTRA_TICKS) {
					fail("/back แล้วไม่ได้กลับมาที่เดิม");
				}
			}
		}

		return result;
	}

	private void arrive() {
		if (ticks < TELEPORT_TICKS) {
			return;
		}

		boolean away = port.isAway();

		if (away && port.findBarrel()) {
			enter(Phase.AIM);
		} else if (ticks >= TELEPORT_TICKS + EXTRA_TICKS) {
			if (away) {
				problem = "ไม่เจอ barrel ใกล้จุด /home stock (ต้องห่างไม่เกิน 4 บล็อก)";
				enter(Phase.GO_BACK);
			} else {
				fail("/home stock ไม่ได้พาไปไหน");
			}
		}
	}

	private void opening() {
		if (port.isBarrelOpen()) {
			attempts = 0;
			enter(Phase.TAKE);
		} else if (ticks > OPEN_TIMEOUT) {
			if (++attempts < OPEN_ATTEMPTS) {
				enter(Phase.AIM);
			} else {
				attempts = 0;
				problem = "เปิด barrel ไม่ได้";
				nextBarrelOrBack();
			}
		}
	}

	private void take() {
		if (!port.isBarrelOpen()) {
			problem = "barrel ถูกปิดก่อนหยิบไผ่";
			enter(Phase.GO_BACK);
			return;
		}

		// The contents arrive a moment after the barrel opens.
		if (ticks < CONTENTS_TICKS) {
			return;
		}

		countBefore = port.bambooCount();

		if (port.takeStack()) {
			enter(Phase.TAKEN);
		} else {
			problem = "ไม่มีไผ่ใน barrel";
			enter(Phase.CLOSE);
		}
	}

	private void checkTaken() {
		if (ticks < CLICK_TICKS) {
			return;
		}

		if (port.bambooCount() <= countBefore) {
			problem = "หยิบไผ่ไม่ได้ (ช่องเก็บของเต็ม?)";
			attempts = OPEN_ATTEMPTS; // another barrel will not help
			enter(Phase.CLOSE);
			return;
		}

		taken++;
		enter(taken < stacks ? Phase.TAKE : Phase.CLOSE);
	}

	private void nextBarrelOrBack() {
		boolean noRoom = attempts >= OPEN_ATTEMPTS;
		enter(!noRoom && taken < stacks && port.findBarrel() ? Phase.AIM : Phase.GO_BACK);
	}

	private void enter(Phase next) {
		phase = next;
		ticks = 0;
	}

	private void fail(String reason) {
		problem = reason;
		result = Result.FAILED;
	}
}
