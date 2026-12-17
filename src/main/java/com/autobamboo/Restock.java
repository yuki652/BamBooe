package com.autobamboo;

/** A way of getting more bamboo, advanced once per tick. */
interface Restock {
	enum Result { RUNNING, READY, FAILED }

	Result tick();

	/** Why it failed, for the player. */
	String problem();
}
