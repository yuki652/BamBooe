package com.autobamboo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.sdl.SDLKeyboard;

import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Carries out {@link OrderCollector}'s clicks and typing in the real menus. */
final class OrderPort implements OrderCollector.Port {
	private static final int ANVIL_RESULT_SLOT = 2;
	private static final int MAIN_INVENTORY_SIZE = 36;
	private static final int STACK_SIZE = 64;
	private static final List<String> YES = List.of("confirm", "accept", "submit", "done", "ยืนยัน", "ตกลง");
	private static final List<String> NO = List.of("cancel", "back", "close", "exit", "ยกเลิก", "กลับ", "ปิด");
	/** Many servers write their menus in small capitals. */
	private static final String SMALL_CAPITALS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ";
	private static final String NORMAL_LETTERS = "abcdefghijklmnoprstuvwyz";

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
			case NAME_TAG -> stack.is(Items.NAME_TAG);
			case CONFIRM -> !stack.isEmpty() && mentions(stack.getHoverName().getString(), YES);
		};
	}

	@Override
	public boolean isHoldingItem() {
		return !client.player.containerMenu.getCarried().isEmpty();
	}

	@Override
	public void click(int slot) {
		client.gameMode.handleContainerInput(client.player.containerMenu.containerId, slot, 0,
				ContainerInput.PICKUP, client.player);
	}

	@Override
	public boolean canType() {
		return isSign() || findEditBox() != null;
	}

	@Override
	public void backspace() {
		if (isSign()) {
			int key = InputConstants.KEY_BACKSPACE;
			screen().keyPressed(new KeyEvent(key, SDLKeyboard.SDL_GetKeyFromScancode(key, (short) 0, false), 0));
		} else if (findEditBox() != null) {
			EditBox box = findEditBox();
			String value = box.getValue();

			if (!value.isEmpty()) {
				box.setValue(value.substring(0, value.length() - 1));
			}
		}
	}

	@Override
	public void typeLetter(char letter) {
		if (isSign()) {
			screen().charTyped(new CharacterEvent(letter));
		} else if (findEditBox() != null) {
			EditBox box = findEditBox();
			box.setValue(box.getValue() + letter);
		}
	}

	@Override
	public boolean confirm() {
		if (isSign()) {
			screen().onClose(); // the same as its "Done" button: sends the text
			return true;
		}

		if (client.player.containerMenu instanceof AnvilMenu) {
			click(ANVIL_RESULT_SLOT);
			return true;
		}

		Button button = findConfirmButton();

		if (button == null) {
			return false;
		}

		button.onPress(new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0));
		return true;
	}

	@Override
	public boolean isAnythingOpen() {
		return menuId() != NONE || canType();
	}

	@Override
	public void closeTop() {
		if (menuId() != NONE) {
			client.player.closeContainer();
		} else if (canType()) {
			screen().onClose();
		}
	}

	@Override
	public int bambooCount() {
		return RestockPort.countBamboo(client.player.getInventory());
	}

	@Override
	public int bambooRoom() {
		Inventory inventory = client.player.getInventory();
		int room = 0;

		for (int i = 0; i < MAIN_INVENTORY_SIZE; i++) {
			ItemStack stack = inventory.getItem(i);

			if (stack.isEmpty()) {
				room += STACK_SIZE;
			} else if (stack.is(Items.BAMBOO)) {
				room += Math.max(0, STACK_SIZE - stack.getCount());
			}
		}

		return room;
	}

	@Override
	public String describeScreen() {
		Screen screen = screen();

		if (screen == null) {
			return "ไม่มีหน้าต่างเปิดอยู่";
		}

		List<String> buttons = new ArrayList<>();

		for (GuiEventListener part : parts(screen)) {
			if (part instanceof Button button) {
				buttons.add(button.getMessage().getString());
			}
		}

		return "หน้าต่าง: " + screen.getTitle().getString() + ", ปุ่ม: " + buttons;
	}

	private Screen screen() {
		return client.gui.screen();
	}

	private boolean isSign() {
		return screen() instanceof AbstractSignEditScreen;
	}

	private EditBox findEditBox() {
		// The chat also has a text field, but the player may simply be chatting.
		if (screen() == null || screen() instanceof ChatScreen) {
			return null;
		}

		for (GuiEventListener part : parts(screen())) {
			if (part instanceof EditBox box) {
				return box;
			}
		}

		return null;
	}

	private Button findConfirmButton() {
		if (screen() == null) {
			return null;
		}

		Button other = null;

		for (GuiEventListener part : parts(screen())) {
			if (part instanceof Button button && button.active) {
				String text = button.getMessage().getString();

				if (mentions(text, YES)) {
					return button;
				}

				if (other == null && !mentions(text, NO)) {
					other = button;
				}
			}
		}

		return other;
	}

	/** Everything on the screen, including what sits inside scrolling areas. */
	private static List<GuiEventListener> parts(ContainerEventHandler parent) {
		List<GuiEventListener> parts = new ArrayList<>();

		for (GuiEventListener child : parent.children()) {
			parts.add(child);

			if (child instanceof ContainerEventHandler container) {
				parts.addAll(parts(container));
			}
		}

		return parts;
	}

	static boolean mentions(String text, List<String> words) {
		StringBuilder plain = new StringBuilder();

		for (char letter : text.toLowerCase(Locale.ROOT).toCharArray()) {
			int index = SMALL_CAPITALS.indexOf(letter);
			plain.append(index < 0 ? letter : NORMAL_LETTERS.charAt(index));
		}

		return words.stream().anyMatch(word -> plain.indexOf(word) >= 0);
	}
}
