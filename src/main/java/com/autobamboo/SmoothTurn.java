package com.autobamboo;

/** Turns the head like a person would: speeds up, then slows down gently at the target. */
final class SmoothTurn {
	private static final double MAX_STEP_SECONDS = 0.1;

	private final double smoothSeconds;
	private final double maxDegreesPerSecond;

	private double targetYaw;
	private double targetPitch;
	private double yawSpeed;
	private double pitchSpeed;
	private boolean hasTarget;

	private float yaw;
	private float pitch;

	/** @param speed 1 (slow) to 10 (fast) */
	SmoothTurn(int speed) {
		smoothSeconds = 0.9 / speed;
		maxDegreesPerSecond = 60.0 * speed;
	}

	void aimAt(double newYaw, double newPitch) {
		targetYaw = newYaw;
		targetPitch = newPitch;
		hasTarget = true;
	}

	/** Moves on from the current rotation; returns false when there is nothing to do. */
	boolean advance(float currentYaw, float currentPitch, double seconds) {
		if (!hasTarget || seconds <= 0) {
			return false;
		}

		double dt = Math.min(seconds, MAX_STEP_SECONDS);
		double omega = 2.0 / smoothSeconds;
		// Limits the top speed, so that a half turn is a steady pan and never a flick.
		double maxOff = maxDegreesPerSecond * smoothSeconds;
		double decay = Math.exp(-omega * dt);

		// Critically damped spring: never overshoots, and looks the same at any frame rate.
		double yawOff = Math.clamp(-wrap(targetYaw - currentYaw), -maxOff, maxOff);
		double yawTemp = (yawSpeed + omega * yawOff) * dt;
		yawSpeed = (yawSpeed - omega * yawTemp) * decay;
		// Added to the current yaw so it never jumps by 360 degrees.
		yaw = (float) (currentYaw - yawOff + (yawOff + yawTemp) * decay);

		double pitchOff = Math.clamp(currentPitch - targetPitch, -maxOff, maxOff);
		double pitchTemp = (pitchSpeed + omega * pitchOff) * dt;
		pitchSpeed = (pitchSpeed - omega * pitchTemp) * decay;
		pitch = (float) Math.clamp(currentPitch - pitchOff + (pitchOff + pitchTemp) * decay, -90.0, 90.0);
		return true;
	}

	float yaw() {
		return yaw;
	}

	float pitch() {
		return pitch;
	}

	static double wrap(double degrees) {
		double wrapped = degrees % 360.0;
		return wrapped >= 180.0 ? wrapped - 360.0 : wrapped < -180.0 ? wrapped + 360.0 : wrapped;
	}
}
