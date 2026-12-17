package com.autobamboo;

import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Carries out {@link OrderCollector}'s clicks in the real menus. */
final class OrderPort implements OrderCollector.Port {
	private final Minecraft client;

	OrderPort(Minecraft client) {
		this.client = client;
	}

	@Override
	public void command(String command) {
		client.player.connection.sendCommand(command);
	}

	@Override
	public int menuId() {
		LocalPlayer player = client.player;
		return player.containerMenu == player.inventoryMenu ? NONE : player.containerMenu.containerId;
	}

	@Override
	public int find(OrderCollector.Icon icon) {
		AbstractContainerMenu menu = client.player.containerMenu;

		for (int i = 0; i < menu.slots.size(); i++) {
			if (shows(i, icon)) {
				return i;
			}
		}

		return NONE;
	}

	@Override
	public boolean shows(int index, OrderCollector.Icon icon) {
		AbstractContainerMenu menu = client.player.containerMenu;

		if (index < 0 || index >= menu.slots.size()) {
			return false;
		}

		Slot slot = menu.slots.get(index);

		if (slot.container == client.player.getInventory()) {
			return false;
		}

		ItemStack stack = slot.getItem();
		return switch (icon) {
			case MINECART -> stack.is(Items.CHEST_MINECART);
			case BAMBOO -> stack.is(Items.BAMBOO);
			case CHEST -> stack.is(Items.CHEST) || stack.is(Items.BARREL) || stack.is(Items.ENDER_CHEST);
		};
	}

	@Override
	public int findBamboo(Set<Integer> except, boolean realOnly) {
		AbstractContainerMenu menu = client.player.containerMenu;
		int best = NONE;
		int bestCount = 0;

		for (int i = 0; i < menu.slots.size(); i++) {
			if (except.contains(i) || !shows(i, OrderCollector.Icon.BAMBOO)) {
				continue;
			}

			ItemStack stack = menu.slots.get(i).getItem();
			boolean button = stack.has(DataComponents.LORE) || stack.has(DataComponents.CUSTOM_NAME);

			if (stack.getCount() > bestCount && !(realOnly && button)) {
				best = i;
				bestCount = stack.getCount();
			}
		}

		return best;
	}

	@Override
	public boolean isHoldingItem() {
		return !client.player.containerMenu.getCarried().isEmpty();
	}

	@Override
	public void click(int slot, boolean shift) {
		client.gameMode.handleContainerInput(client.player.containerMenu.containerId, slot, 0,
				shift ? ContainerInput.QUICK_MOVE : ContainerInput.PICKUP, client.player);
	}

	@Override
	public void closeMenu() {
		if (menuId() != NONE) {
			client.player.closeContainer();
		}
	}

	@Override
	public int bambooCount() {
		return RestockPort.countBamboo(client.player.getInventory());
	}
}
