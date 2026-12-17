package com.autobamboo;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Carries out {@link Restocker}'s steps with the real player. */
final class RestockPort implements Restocker.Port {
	private static final double REACH = 4.4;
	private static final int SEARCH = 5;
	private static final double SAME_PLACE = 3.0;
	private static final int MAIN_INVENTORY_SIZE = 36;

	private final Minecraft client;
	private final PlayerBody body;
	private final ClientLevel startLevel;
	private final double startX;
	private final double startY;
	private final double startZ;
	private final Set<BlockPos> usedBarrels = new HashSet<>();
	private BlockPos barrel;

	RestockPort(Minecraft client, PlayerBody body) {
		this.client = client;
		this.body = body;
		this.startLevel = client.level;
		this.startX = client.player.getX();
		this.startY = client.player.getY();
		this.startZ = client.player.getZ();
	}

	@Override
	public void command(String command) {
		client.player.connection.sendCommand(command);
	}

	@Override
	public boolean isAway() {
		LocalPlayer player = client.player;
		double dx = player.getX() - startX;
		double dy = player.getY() - startY;
		double dz = player.getZ() - startZ;
		// Compare the dimension, not the level object: that one is new after every dimension change.
		return client.level.dimension() != startLevel.dimension()
				|| dx * dx + dy * dy + dz * dz > SAME_PLACE * SAME_PLACE;
	}

	@Override
	public boolean findBarrel() {
		Vec3 eye = client.player.getEyePosition();
		BlockPos center = BlockPos.containing(eye.x, eye.y, eye.z);
		BlockPos best = null;
		double bestDistance = REACH;

		for (int x = -SEARCH; x <= SEARCH; x++) {
			for (int y = -SEARCH; y <= SEARCH; y++) {
				for (int z = -SEARCH; z <= SEARCH; z++) {
					BlockPos pos = new BlockPos(center.getX() + x, center.getY() + y, center.getZ() + z);

					if (!client.level.getBlockState(pos).is(Blocks.BARREL) || usedBarrels.contains(pos)) {
						continue;
					}

					double distance = eye.distanceTo(hitOn(pos).getLocation());

					if (distance <= bestDistance) {
						bestDistance = distance;
						best = pos;
					}
				}
			}
		}

		if (best == null) {
			return false;
		}

		barrel = best;
		usedBarrels.add(best);
		return true;
	}

	@Override
	public boolean lookAtBarrel() {
		return body.lookAt(hitOn(barrel).getLocation());
	}

	@Override
	public void openBarrel() {
		client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, hitOn(barrel));
	}

	@Override
	public boolean isBarrelOpen() {
		return client.player.containerMenu != client.player.inventoryMenu;
	}

	@Override
	public boolean takeStack() {
		LocalPlayer player = client.player;
		AbstractContainerMenu menu = player.containerMenu;

		for (int i = 0; i < menu.slots.size(); i++) {
			Slot slot = menu.slots.get(i);

			// Only the barrel's own slots, not the player's inventory shown below them.
			if (slot.container != player.getInventory() && slot.getItem().is(Items.BAMBOO)) {
				client.gameMode.handleContainerInput(menu.containerId, i, 0, ContainerInput.QUICK_MOVE, player);
				return true;
			}
		}

		return false;
	}

	@Override
	public void closeBarrel() {
		if (isBarrelOpen()) {
			client.player.closeContainer();
		}
	}

	@Override
	public int bambooCount() {
		return countBamboo(client.player.getInventory());
	}

	static int countBamboo(Inventory inventory) {
		int count = 0;

		for (int i = 0; i < MAIN_INVENTORY_SIZE; i++) {
			if (inventory.getItem(i).is(Items.BAMBOO)) {
				count += inventory.getItem(i).getCount();
			}
		}

		return count;
	}

	/** The middle of the barrel's side that faces the player most. */
	private BlockHitResult hitOn(BlockPos pos) {
		Vec3 eye = client.player.getEyePosition();
		double cx = pos.getX() + 0.5;
		double cy = pos.getY() + 0.5;
		double cz = pos.getZ() + 0.5;
		double dx = eye.x - cx;
		double dy = eye.y - cy;
		double dz = eye.z - cz;

		if (Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) >= Math.abs(dz)) {
			double side = Math.signum(dy) * 0.5;
			return new BlockHitResult(new Vec3(cx, cy + side, cz), dy > 0 ? Direction.UP : Direction.DOWN, pos, false);
		}

		if (Math.abs(dx) >= Math.abs(dz)) {
			double side = Math.signum(dx) * 0.5;
			return new BlockHitResult(new Vec3(cx + side, cy, cz), dx > 0 ? Direction.EAST : Direction.WEST, pos, false);
		}

		double side = Math.signum(dz) * 0.5;
		return new BlockHitResult(new Vec3(cx, cy, cz + side), dz > 0 ? Direction.SOUTH : Direction.NORTH, pos, false);
	}
}
