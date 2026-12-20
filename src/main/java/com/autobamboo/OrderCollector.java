package com.autobamboo;

/**
 * Collects bamboo through the server's order menu: /order, the minecart with chest, the bamboo, the
 * chest, the name tag, type an amount, confirm. Free of Minecraft types so it can be simulated.
 */
final class OrderCollector implements Restock {
	enum Icon { MINECART, BAMBOO, CHEST, NAME_TAG, CONFIRM }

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

		void click(int slot);

		/** Is there something on the screen to type into? */
		boolean canType();

		/** Like pressing Backspace once in the text input. */
		void backspace();

		/** Adds one letter to what is typed so far. */
		void typeLetter(char letter);

		/** Presses the confirm button that belongs to the text; false when there is none. */
		boolean confirm();

		/** Is any menu or text input open? */
		boolean isAnythingOpen();

		/** Closes the page on top, like pressing E or Esc. */
		void closeTop();

		int bambooCount();

		/** How much more bamboo fits in the inventory. */
		int bambooRoom();

		/** What is on the screen, to explain a problem. */
		String describeScreen();
	}

	private enum Phase { COMMAND, OPENING, MINECART, BAMBOO, CHEST, NAME_TAG, TYPE, CONFIRM, RECEIVE, CLOSE }

	/** Give up when the expected menu or icon has not shown up after this long. */
	private static final int TIMEOUT = 200;
	/** Pause after a menu appears, so its contents have arrived. */
	private static final int SETTLE_TICKS = 16;
	/** Wait this long after the input appears before typing. */
	private static final int TYPE_TICKS = 20;
	/** One letter every this many ticks. */
	private static final int LETTER_TICKS = 5;
	/** Wait this long after the last letter before confirming. */
	private static final int CONFIRM_TICKS = 20;
	/** Go on when the amount of bamboo has not changed for this long. */
	private static final int STEADY_TICKS = 10;
	private static final int CLOSE_EVERY = 8;
	/** The server may open the previous page again after closing one; wait until nothing comes back. */
	private static final int CLOSED_TICKS = 15;

	private final Port port;
	private final int wanted;

	private Phase phase = Phase.COMMAND;
	private int ticks;
	private int settled;
	private int amount;
	private String text = "";
	private int typedLetters;
	private int countAtStart;
	private int lastCount;
	private int steady;
	private int closedFor;
	private String problem;
	private Result result = Result.RUNNING;

	private int clickedMenu = Port.NONE;
	private int clickedSlot = Port.NONE;
	private Icon clickedIcon;

	OrderCollector(Port port, int wanted) {
		this.port = port;
		this.wanted = wanted;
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
				countAtStart = port.bambooCount();
				lastCount = countAtStart;
				amount = Math.min(wanted, port.bambooRoom());

				if (amount <= 0) {
					giveUp("ช่องเก็บของเต็ม");
				} else {
					port.command("order");
					enter(Phase.OPENING);
				}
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
			case CHEST -> step(Icon.CHEST, Phase.NAME_TAG, "ไม่เจอรูปกล่องในเมนูออเดอร์ไผ่");
			case NAME_TAG -> step(Icon.NAME_TAG, Phase.TYPE, "ไม่เจอ name tag หลังกดรูปกล่อง");
			case TYPE -> type();
			case CONFIRM -> {
				if (ticks >= CONFIRM_TICKS) {
					if (port.confirm()) {
						enter(Phase.RECEIVE);
					} else if (ticks > TIMEOUT) {
						giveUp("ไม่เจอปุ่มยืนยัน (" + port.describeScreen() + ")");
					}
				}
			}
			case RECEIVE -> receive();
			case CLOSE -> closeAll();
		}

		return result;
	}

	private void step(Icon icon, Phase next, String missing) {
		int slot = menuReady() ? port.find(icon) : Port.NONE;

		if (slot != Port.NONE) {
			click(slot, icon);
			enter(next);
		} else if (ticks > TIMEOUT) {
			giveUp(missing);
		}
	}

	private void type() {
		settled = port.canType() ? settled + 1 : 0;

		if (settled >= TYPE_TICKS) {
			int step = settled - TYPE_TICKS;

			if (step == 0) {
				if (typedLetters == 0) {
					text = Integer.toString(amount);
					port.backspace(); // clear what the server put there first
				}

				return;
			}

			if (step % LETTER_TICKS == 0) {
				port.typeLetter(text.charAt(typedLetters++));

				if (typedLetters == text.length()) {
					typedLetters = 0;
					enter(Phase.CONFIRM);
				}
			}
		} else if (ticks > TIMEOUT) {
			giveUp("กด name tag แล้วไม่เจอช่องพิมพ์จำนวน (" + port.describeScreen() + ")");
		}
	}

	private void receive() {
		int count = port.bambooCount();
		steady = count == lastCount ? steady + 1 : 0;
		lastCount = count;

		if (count > countAtStart) {
			if (steady >= STEADY_TICKS) {
				enter(Phase.CLOSE);
			}

			return;
		}

		// Some menus ask once more, with a confirm icon.
		int slot = menuReady() ? port.find(Icon.CONFIRM) : Port.NONE;

		if (slot != Port.NONE) {
			click(slot, Icon.CONFIRM);
		} else if (ticks > TIMEOUT) {
			giveUp("พิมพ์ " + amount + " แล้วยืนยันแล้ว แต่ไม่ได้ไผ่ (" + port.describeScreen() + ")");
		}
	}

	/** Like pressing E again and again until every page is gone. */
	private void closeAll() {
		if (port.isAnythingOpen()) {
			closedFor = 0;

			if (ticks % CLOSE_EVERY == 1) {
				port.closeTop();
			}

			if (ticks > TIMEOUT) {
				problem = "ปิดเมนูไม่หมด";
				result = Result.FAILED;
			}
		} else if (++closedFor >= CLOSED_TICKS) {
			if (port.bambooCount() > countAtStart) {
				result = Result.READY;
			} else {
				problem = problem != null ? problem : "เซิร์ฟเวอร์ไม่ให้ไผ่";
				result = Result.FAILED;
			}
		}
	}

	private void click(int slot, Icon icon) {
		clickedMenu = port.menuId();
		clickedSlot = slot;
		clickedIcon = icon;
		port.click(slot);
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
