package com.autobamboo;

import java.util.List;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

/** Draws a translucent blue square on top of every block that still has to be planted. */
final class HighlightRenderer {
	private static final int COLOR = 0x60208CFF; // ARGB
	private static final double LIFT = 0.02;
	private static final double INSET = 0.04;
	/** Up to this far every block gets its own square; beyond that a row is drawn as one piece, which is much faster. */
	private static final int SINGLE_SQUARES = 32;

	/** Immutable snapshot: rendering must not read live game data. */
	private static volatile List<Progress.Strip> strips = List.of();

	private HighlightRenderer() { }

	static void register() {
		LevelRenderEvents.COLLECT_SUBMITS.register(HighlightRenderer::render);
	}

	static void show(List<Progress.Strip> newStrips) {
		strips = List.copyOf(newStrips);
	}

	private static void render(LevelRenderContext context) {
		List<Progress.Strip> snapshot = strips;

		if (snapshot.isEmpty()) {
			return;
		}

		Vec3 camera = context.levelState().cameraRenderState.pos;
		context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.debugFilledBox(), (pose, buffer) -> {
			for (Progress.Strip strip : snapshot) {
				int end = strip.x() + strip.length();
				int nearFrom = end;
				int nearTo = end;

				if (Math.abs(strip.z() - camera.z) <= SINGLE_SQUARES) {
					int cameraX = (int) Math.floor(camera.x);
					nearFrom = Math.clamp(cameraX - SINGLE_SQUARES, strip.x(), end);
					nearTo = Math.clamp(cameraX + SINGLE_SQUARES, strip.x(), end);
				}

				piece(pose, buffer, camera, strip, strip.x(), nearFrom);

				for (int x = nearFrom; x < nearTo; x++) {
					piece(pose, buffer, camera, strip, x, x + 1);
				}

				piece(pose, buffer, camera, strip, nearTo, end);
			}
		});
	}

	private static void piece(PoseStack.Pose pose, VertexConsumer buffer, Vec3 camera, Progress.Strip strip, int fromX, int toX) {
		if (fromX < toX) {
			double z = strip.z() - camera.z;
			square(pose, buffer, (float) (fromX + INSET - camera.x), (float) (strip.y() + 1 + LIFT - camera.y), (float) (z + INSET),
					(float) (toX - INSET - camera.x), (float) (z + 1 - INSET));
		}
	}

	private static void square(PoseStack.Pose pose, VertexConsumer buffer, float x1, float y, float z1, float x2, float z2) {
		// Both windings, so it is visible whether or not the render type culls back faces.
		vertex(pose, buffer, x1, y, z1);
		vertex(pose, buffer, x1, y, z2);
		vertex(pose, buffer, x2, y, z2);
		vertex(pose, buffer, x2, y, z1);

		vertex(pose, buffer, x1, y, z1);
		vertex(pose, buffer, x2, y, z1);
		vertex(pose, buffer, x2, y, z2);
		vertex(pose, buffer, x1, y, z2);
	}

	private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, float x, float y, float z) {
		buffer.addVertex(pose, x, y, z).setColor(COLOR);
	}
}
