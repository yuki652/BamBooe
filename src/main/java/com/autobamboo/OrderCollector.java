package com.autobamboo;

/**
 * Collects bamboo through the server's order menu: /order, the minecart with chest, the bamboo,
 * the chest, then shift-click a stack. Free of Minecraft types so it can be simulated.
 */
final class OrderCollector implements Restock {
	enum Icon { MINECART, BAMBOO, CHEST }

	interface Port {
		int NONE = -1;

		void command(String command);

		/** Id of the open menu, or {@link #NONE}. */
		int menuId();

		/** First slot of the open menu (not the player's inventory) showing this icon, or {@link #NONE}. */
		int find(Icon icon);

		boolean shows(int slot, Icon icon);

		/** Is an item stuck to the cursor? True for a moment after every click, until the server answers. */
		boolean isHoldingItem();

		void click(int slot, boolean shift);

		void closeMenu();

		int bambooCount();
	}

	private enum Phase { COMMAND, OPENING, MINECART, BAMBOO, CHEST, COLLECT, CHECK, CLOSE }

	/** Give up when the expected menu or icon has not shown up after this long. */
	private static final int TIMEOUT = 100;
	/** Pause after a menu appears, so its contents have arrived. */
	private static final int SETTLE_TICKS = 2;
	private static final int SHIFT_CHEST_TICKS = 50;
	private static final int CHECK_TIMEOUT = 30;
	private static final int CLOSE_EVERY = 4;
	/** The server may open the previous page again after closing one; wait until nothing comes back. */
	private static final int CLOSED_TICKS = 10;

	private final Port port;
	private final int stacks;

	private Phase phase = Phase.COMMAND;
	private int ticks;
	private int settled;
	private int taken;
	private int countBefore;
	private int countAtStart;
	private int closedFor;
	private String problem;
	private Result result = Result.RUNNING;

	private int clickedMenu = Port.NONE;
	private int clickedSlot = Port.NONE;
	private Icon clickedIcon;
	private boolean shiftedChest;

	OrderCollector(Port port, int stacks) {
		this.port = port;
		this.stacks = stacks;
	}

	@Override
	public String problem() {
		return problem;
	}

	@Override
	public Result tick() {
		if (result != Result.RUNNING) {
			return result;
		}

		ticks++;

		switch (phase) {
			case COMMAND -> {
				countBefore = port.bambooCount();
				countAtStart = countBefore;
				port.command("order");
				enter(Phase.OPENING);
			}
			case OPENING -> {
				if (port.menuId() != Port.NONE) {
					enter(Phase.MINECART);
				} else if (ticks > TIMEOUT) {
					giveUp("/order ไม่เปิดเมนูขึ้นมา");
				}
			}
			case MINECART -> step(Icon.MINECART, Phase.BAMBOO, "ไม่เจอรูป minecart with chest ในเมนู /order");
			case BAMBOO -> step(Icon.BAMBOO, Phase.CHEST, "ไม่เจอไผ่ในเมนูออเดอร์");
			case CHEST -> step(Icon.CHEST, Phase.COLLECT, "ไม่เจอรูปกล่องในเมนูออเดอร์ไผ่");
			case COLLECT -> collect();
			case CHECK -> check();
			case CLOSE -> closeAll();
		}

		return result;
	}

	private void step(Icon icon, Phase next, String missing) {
		int slot = menuReady() ? port.find(icon) : Port.NONE;

		if (slot != Port.NONE) {
			click(slot, icon, false);
			enter(next);
		} else if (ticks > TIMEOUT) {
			giveUp(missing);
		}
	}

	private void collect() {
		// Some servers hand the items over as soon as the chest is clicked.
		if (port.bambooCount() > countBefore) {
			taken++;
			enter(Phase.CLOSE);
			return;
		}

		int slot = menuReady() ? port.find(Icon.BAMBOO) : Port.NONE;

		if (slot != Port.NONE) {
			port.click(slot, true);
			enter(Phase.CHECK);
		} else if (ticks > TIMEOUT) {
			giveUp("ยังไม่มีไผ่ให้เก็บในออเดอร์");
		} else if (ticks > SHIFT_CHEST_TICKS && !shiftedChest && !menuMoved() && port.menuId() != Port.NONE) {
			// A plain click did nothing: the chest itself wants a shift-click.
			shiftedChest = true;
			port.click(clickedSlot, true);
		}
	}

	private void check() {
		if (port.bambooCount() <= countBefore) {
			if (ticks > CHECK_TIMEOUT) {
				giveUp("หยิบไผ่ไม่ได้ (ช่องเก็บของเต็ม?)");
			}

			return;
		}

		taken++;
		countBefore = port.bambooCount();

		if (taken < stacks && port.menuId() != Port.NONE && port.find(Icon.BAMBOO) != Port.NONE) {
			port.click(port.find(Icon.BAMBOO), true);
			enter(Phase.CHECK);
		} else {
			enter(Phase.CLOSE);
		}
	}

	/** Like pressing E again and again until every page is gone. */
	private void closeAll() {
		if (port.menuId() != Port.NONE) {
			closedFor = 0;

			if (ticks % CLOSE_EVERY == 1) {
				port.closeMenu();
			}

			if (ticks > TIMEOUT) {
				problem = "ปิดเมนูไม่หมด";
				result = Result.FAILED;
			}
		} else if (++closedFor >= CLOSED_TICKS) {
			// Count again: the server may have taken back what seemed to be picked up.
			if (port.bambooCount() > countAtStart) {
				result = Result.READY;
			} else {
				problem = problem != null ? problem : "เซิร์ฟเวอร์ไม่ให้หยิบไผ่";
				result = Result.FAILED;
			}
		}
	}

	private void click(int slot, Icon icon, boolean shift) {
		clickedMenu = port.menuId();
		clickedSlot = slot;
		clickedIcon = icon;
		port.click(slot, shift);
	}

	/** The page after the last click is showing, and has been for a moment. */
	private boolean menuReady() {
		settled = port.menuId() != Port.NONE && menuMoved() ? settled + 1 : 0;
		return settled >= SETTLE_TICKS;
	}

	/** Either a new menu opened, or the same one was refilled and the clicked icon is gone. */
	private boolean menuMoved() {
		return clickedIcon == null || port.menuId() != clickedMenu
				|| !port.isHoldingItem() && !port.shows(clickedSlot, clickedIcon);
	}

	private void giveUp(String reason) {
		problem = reason;
		enter(Phase.CLOSE);
	}

	private void enter(Phase next) {
		phase = next;
		ticks = 0;
		settled = 0;
	}
}
