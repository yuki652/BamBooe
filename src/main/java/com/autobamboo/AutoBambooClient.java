package com.autobamboo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.loader.api.FabricLoader;

public final class AutoBambooClient implements ClientModInitializer {
	private static final double MARK_DISTANCE = 20.0;
	/** Only a memory safeguard (2000 x 2000 blocks). */
	private static final int MAX_AREA = 4_000_000;
	/** The whole region is scanned at least this many ticks apart, and less often the larger it is. */
	private static final int MIN_SCAN_TICKS = 20;
	private static final int AREA_PER_SCAN_TICK = 4000;
	private static final int NEAR_SCAN_RADIUS = 8;
	private static final int MAX_HEIGHT = 16;
	private static final int DEFAULT_SPEED = 5;
	private static final int DEFAULT_RESTOCK = 1;
	private static final int MAX_RESTOCK = 27;
	private static final double MAX_START_DISTANCE = 100.0;
	private static final String SPEED_FILE = "autobamboo-speed.txt";
	private static final int MODE_STOCK = 1;
	private static final int MODE_ORDER = 2;
	private static final int DEFAULT_ORDER_AMOUNT = 640;
	private static final int MAX_ORDER_AMOUNT = 2304;
	private static final int STACK_ITEMS = 64;
	private static final String AMOUNT_FILE = "autobamboo-order-amount.txt";
	private static final String MODE_FILE = "autobamboo-restock-mode.txt";
	private static final String RESTOCK_FILE = "autobamboo-restock.txt";
	private static final int CLOSE_MENUS_TICKS = 100;
	private static final int CLOSE_EVERY = 4;
	private static final int REFRESH_TICKS = 5;

	private final BlockPos[] marks = new BlockPos[2];

	private ClientLevel markedLevel;
	private Region region;
	private Progress progress;
	private int scanTimer;
	private PlayerBody body;
	private Planter planter;
	/** The planter is kept while stopped, so /plant start can carry on from the same place. */
	private boolean running;
	private int speed = DEFAULT_SPEED;
	/** Stacks to take per trip; 0 switches restocking off. */
	private int restockStacks = DEFAULT_RESTOCK;
	private int restockMode = MODE_STOCK;
	/** How much bamboo to ask for through /order. */
	private int orderAmount = DEFAULT_ORDER_AMOUNT;
	/** Set only while fetching bamboo. */
	private Restock restocker;
	/** While above zero, a late menu from /order is closed again instead of waited for. */
	private int closeMenusFor;
	private int refreshTimer;

	@Override
	public void onInitializeClient() {
		speed = loadNumber(SPEED_FILE, 1, PlayerBody.MAX_SPEED, DEFAULT_SPEED);
		restockMode = loadNumber(MODE_FILE, MODE_STOCK, MODE_ORDER, MODE_STOCK);
		orderAmount = loadNumber(AMOUNT_FILE, 1, MAX_ORDER_AMOUNT, DEFAULT_ORDER_AMOUNT);
		restockStacks = loadNumber(RESTOCK_FILE, 0, MAX_RESTOCK, DEFAULT_RESTOCK);
		HighlightRenderer.register();
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> registerCommands(dispatcher));
		LevelExtractionEvents.END_EXTRACTION.register(context -> {
			if (running) {
				body.updateTurn(); // once per frame, so the view turns smoothly
			}
		});
		ClientTickEvents.START_LEVEL_TICK.register(this::tick);
		ClientTickEvents.END_CLIENT_TICK.register(minecraft -> {
			// The trip to the stock may lead through another dimension and back.
			if (restocker != null && minecraft.level != null) {
				return;
			}

			// Left the world, or changed dimension: the marks no longer mean anything.
			if (markedLevel != null && minecraft.level != markedLevel) {
				clear();
			}
		});
	}

	private void registerCommands(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(ClientCommands.literal("mark")
				.then(ClientCommands.literal("1").executes(context -> mark(context.getSource(), 0)))
				.then(ClientCommands.literal("2").executes(context -> mark(context.getSource(), 1)))
				.then(ClientCommands.literal("clear").executes(context -> {
					clear();
					context.getSource().sendFeedback(Component.literal("[ไผ่] ล้างมาร์คแล้ว"));
					return 1;
				})));

		dispatcher.register(ClientCommands.literal("restock")
				.then(ClientCommands.literal("1").executes(context -> changeMode(context.getSource(), MODE_STOCK)))
				.then(ClientCommands.literal("2").executes(context -> changeMode(context.getSource(), MODE_ORDER))
						.then(ClientCommands.argument("amount", IntegerArgumentType.integer(1, MAX_ORDER_AMOUNT)).executes(context -> {
							orderAmount = IntegerArgumentType.getInteger(context, "amount");
							saveNumber(context.getSource(), AMOUNT_FILE, orderAmount);
							return changeMode(context.getSource(), MODE_ORDER);
						}))));

		dispatcher.register(ClientCommands.literal("plant")
				.then(ClientCommands.literal("start").executes(context -> start(context.getSource())))
				.then(ClientCommands.literal("stop").executes(context -> {
					boolean wasRunning = running;
					pause();
					context.getSource().sendFeedback(Component.literal(wasRunning
							? "[ไผ่] หยุดแล้ว พิมพ์ /plant start เพื่อปลูกต่อจากจุดเดิม" : "[ไผ่] ไม่ได้กำลังปลูกอยู่"));
					return 1;
				}))
				.then(ClientCommands.literal("restock")
						.then(ClientCommands.argument("stacks", IntegerArgumentType.integer(0, MAX_RESTOCK)).executes(context ->
								changeRestock(context.getSource(), IntegerArgumentType.getInteger(context, "stacks")))))
				.then(ClientCommands.literal("speed")
						.then(ClientCommands.argument("1-13", IntegerArgumentType.integer(1, PlayerBody.MAX_SPEED)).executes(context ->
								changeSpeed(context.getSource(), IntegerArgumentType.getInteger(context, "1-13"))))));
	}

	private int mark(FabricClientCommandSource source, int index) {
		stop();
		markedLevel = source.getLevel();
		marks[index] = findMarkedBlock(source.getPlayer());
		BlockPos pos = marks[index];
		source.sendFeedback(Component.literal("[ไผ่] มาร์คจุด " + (index + 1) + " ที่ "
				+ pos.getX() + " " + pos.getY() + " " + pos.getZ()));

		region = null;
		progress = null;

		if (marks[0] != null && marks[1] != null) {
			Region marked = Region.of(marks[0].getX(), marks[0].getY(), marks[0].getZ(),
					marks[1].getX(), marks[1].getY(), marks[1].getZ());

			if (marked.area() > MAX_AREA) {
				source.sendError(Component.literal("[ไผ่] พื้นที่ใหญ่เกินไป (" + marked.area() + " บล็อก สูงสุด " + MAX_AREA + ")"));
			} else if (marked.maxY() - marked.minY() >= MAX_HEIGHT) {
				source.sendError(Component.literal("[ไผ่] สองจุดสูงต่างกันเกินไป (สูงสุด " + MAX_HEIGHT + " บล็อก)"));
			} else {
				region = marked;
				progress = new Progress(region, (x, z) -> WorldScanner.scan(markedLevel, marked, x, z));
				scanWholeRegion();
				source.sendFeedback(Component.literal("[ไผ่] พื้นที่ " + region.sizeX() + " x " + region.sizeZ()
						+ " ต้องปลูก " + progress.left() + " บล็อก พิมพ์ /plant start เพื่อเริ่ม"));
			}
		}

		refreshHighlight();
		return 1;
	}

	/** The block in the crosshair, or the block under the player when not aiming at anything. */
	private BlockPos findMarkedBlock(LocalPlayer player) {
		BlockPos pos = player.pick(MARK_DISTANCE, 1.0F, false) instanceof BlockHitResult hit
				&& hit.getType() == HitResult.Type.BLOCK
				? hit.getBlockPos()
				: BlockPos.containing(player.getX(), player.getY() - 0.2, player.getZ());

		// Aiming at grass, a flower or bamboo means the ground below it.
		for (int i = 0; i < 16; i++) {
			BlockPos below = pos.below(i);

			if (WorldScanner.isGround(player.level(), below)) {
				return below;
			}
		}

		return pos;
	}

	private int start(FabricClientCommandSource source) {
		if (region == null) {
			source.sendError(Component.literal("[ไผ่] ต้อง /mark 1 และ /mark 2 ก่อน"));
			return 0;
		}

		if (running) {
			source.sendFeedback(Component.literal("[ไผ่] กำลังปลูกอยู่แล้ว"));
			return 1;
		}

		double awayX = Math.max(region.minX() - source.getPlayer().getX(), source.getPlayer().getX() - region.maxX());
		double awayZ = Math.max(region.minZ() - source.getPlayer().getZ(), source.getPlayer().getZ() - region.maxZ());

		if (Math.max(awayX, awayZ) > MAX_START_DISTANCE) {
			source.sendError(Component.literal("[ไผ่] อยู่ไกลจากพื้นที่ปลูกเกินไป กลับไปใกล้ ๆ ก่อน"));
			return 0;
		}

		if (planter != null) {
			planter.resume();
			running = true;
			source.sendFeedback(Component.literal("[ไผ่] ปลูกต่อจากจุดเดิม (เริ่มใหม่ทั้งหมด: /mark ใหม่)"));
			return 1;
		}

		// Walk along the axis the player is facing; the planter picks the nearest corner itself.
		double yaw = Math.toRadians(source.getPlayer().getYRot());
		boolean alongX = Math.abs(Math.sin(yaw)) > Math.abs(Math.cos(yaw));
		body = new PlayerBody(source.getClient(), region, speed);
		planter = new Planter(region, body, alongX);
		running = true;
		source.sendFeedback(Component.literal("[ไผ่] เริ่มปลูก (หยุดด้วย /plant stop)"));
		return 1;
	}

	private int changeSpeed(FabricClientCommandSource source, int newSpeed) {
		speed = newSpeed;

		if (body != null) {
			body.setSpeed(speed);
		}

		saveNumber(source, SPEED_FILE, speed);
		source.sendFeedback(Component.literal(speed >= PlayerBody.NO_LOOK_SPEED
				? "[ไผ่] ความเร็ว " + speed + ": วิ่งปลูกไม่หันกล้อง วางทุก "
						+ new String[] {"0.1", "0.07", "0.05"}[speed - PlayerBody.NO_LOOK_SPEED] + " วิ"
				: "[ไผ่] ความเร็วหันกล้อง: " + speed + " (1 = ช้านุ่ม, 10 = เร็ว, 11-13 = วิ่งปลูกไม่หัน)"));
		return 1;
	}

	private int changeMode(FabricClientCommandSource source, int mode) {
		restockMode = mode;
		saveNumber(source, MODE_FILE, mode);

		if (restockStacks == 0) {
			restockStacks = DEFAULT_RESTOCK; // it was switched off
			saveNumber(source, RESTOCK_FILE, restockStacks);
		}

		source.sendFeedback(Component.literal("[ไผ่] เติมไผ่แบบที่ " + mode + ": " + modeName()
				+ amountText()));
		return 1;
	}

	private String amountText() {
		return restockMode == MODE_ORDER ? " ครั้งละ " + orderAmount + " อัน (" + orderAmount / STACK_ITEMS + " สแตก)"
				: " ครั้งละ " + restockStacks + " สแตก";
	}

	private String modeName() {
		return restockMode == MODE_ORDER ? "/order" : "/home stock";
	}

	private int changeRestock(FabricClientCommandSource source, int stacks) {
		restockStacks = stacks;

		// The order menu asks for single items: the same number of stacks, as items.
		if (stacks > 0) {
			orderAmount = Math.min(stacks * STACK_ITEMS, MAX_ORDER_AMOUNT);
			saveNumber(source, AMOUNT_FILE, orderAmount);
		}
		saveNumber(source, RESTOCK_FILE, stacks);
		source.sendFeedback(Component.literal(stacks == 0 ? "[ไผ่] ปิดการเติมไผ่อัตโนมัติแล้ว"
				: "[ไผ่] ไผ่หมดแล้วจะใช้ " + modeName() + amountText()));
		return 1;
	}

	private static void saveNumber(FabricClientCommandSource source, String file, int value) {
		try {
			Files.writeString(configFile(file), Integer.toString(value));
		} catch (IOException e) {
			source.sendError(Component.literal("[ไผ่] บันทึกค่าไม่ได้ ใช้ได้แค่รอบนี้"));
		}
	}

	private static int loadNumber(String file, int min, int max, int fallback) {
		try {
			return Math.clamp(Integer.parseInt(Files.readString(configFile(file)).trim()), min, max);
		} catch (IOException | NumberFormatException e) {
			return fallback; // no setting saved yet
		}
	}

	private static Path configFile(String file) {
		return FabricLoader.getInstance().getConfigDir().resolve(file);
	}

	private void tick(ClientLevel level) {
		LocalPlayer player = Minecraft.getInstance().player;

		if (player == null) {
			return;
		}

		if (restocker != null) {
			tickRestock(level, player);
			return;
		}

		if (level != markedLevel) {
			return;
		}

		if (closeMenusFor > 0) {
			closeMenusFor--;
		}

		if (running) {
			if (!player.isAlive()) {
				pause();
			} else if (player.containerMenu != player.inventoryMenu) {
				body.stopWalking(); // a chest or similar is open: wait

				if (closeMenusFor % CLOSE_EVERY == 1) {
					player.closeContainer();
				}
			} else {
				body.updateTurn();
				planter.tick();
				reportIfFinished(player);

				if (restocker != null) {
					return;
				}
			}
		}

		if (progress != null && --scanTimer <= 0) {
			scanWholeRegion();
		}

		if (--refreshTimer <= 0) {
			int left = refreshHighlight();

			if (running) {
				player.sendOverlayMessage(Component.literal("ปลูกไผ่: เหลือ " + left + " บล็อก"));
			}
		}
	}

	private void tickRestock(ClientLevel level, LocalPlayer player) {
		if (!player.isAlive()) {
			pause();
			return;
		}

		body.updateTurn();
		Restock.Result result = restocker.tick();

		if (result == Restock.Result.RUNNING) {
			return;
		}

		closeMenusFor = restocker instanceof OrderCollector ? CLOSE_MENUS_TICKS : 0;
		String problem = restocker.problem();
		restocker = null;

		if (level.dimension() == markedLevel.dimension()) {
			markedLevel = level; // a new object after travelling through another dimension
		}

		if (result == Restock.Result.READY) {
			planter.resume();
			player.sendSystemMessage(Component.literal("[ไผ่] เติมไผ่แล้ว ปลูกต่อ"));
		} else {
			pause();
			player.sendSystemMessage(Component.literal("[ไผ่] เติมไผ่ไม่สำเร็จ: " + problem + " - หยุดไว้ก่อน พิมพ์ /plant start เพื่อทำต่อ"));
		}
	}

	private void reportIfFinished(LocalPlayer player) {
		Planter.State state = planter.state();

		if (state == Planter.State.RUNNING) {
			return;
		}

		if (state == Planter.State.OUT_OF_BAMBOO && restockStacks > 0) {
			HighlightRenderer.show(List.of()); // the squares would be meaningless while away
			restocker = restockMode == MODE_ORDER
					? new OrderCollector(new OrderPort(Minecraft.getInstance()), orderAmount)
					: new Restocker(new RestockPort(Minecraft.getInstance(), body), restockStacks);
			player.sendSystemMessage(Component.literal("[ไผ่] ไผ่หมด กำลังเติมด้วย " + modeName()));
			return;
		}

		if (state == Planter.State.DONE) {
			stop();
		} else {
			pause();
		}

		int left = refreshHighlight();
		player.sendSystemMessage(Component.literal(switch (state) {
			case OUT_OF_BAMBOO -> "[ไผ่] ไผ่หมด เหลืออีก " + left + " บล็อก เติมไผ่แล้วพิมพ์ /plant start เพื่อทำต่อ";
			case STUCK -> "[ไผ่] เดินต่อไม่ได้ (มีสิ่งกีดขวาง ลาวา หรือเหว) เหลืออีก " + left + " บล็อก";
			default -> left == 0 ? "[ไผ่] ปลูกเสร็จแล้ว!" : "[ไผ่] จบแล้ว แต่มี " + left + " บล็อกที่ปลูกไม่ได้ (ยังเป็นสีฟ้าอยู่)";
		}));
	}

	private void scanWholeRegion() {
		progress.scanAll();
		scanTimer = (int) Math.max(MIN_SCAN_TICKS, region.area() / AREA_PER_SCAN_TICK);
	}

	/** Redraws the blue squares from what is really in the world; returns how many are left in all. */
	private int refreshHighlight() {
		refreshTimer = REFRESH_TICKS;

		if (progress != null) {
			BlockPos player = Minecraft.getInstance().player.blockPosition();
			progress.scanAround(player.getX(), player.getZ(), NEAR_SCAN_RADIUS);
			HighlightRenderer.show(progress.strips());
			return progress.left();
		}

		// Only one corner so far: show just that block.
		List<Progress.Strip> squares = new ArrayList<>();

		for (BlockPos mark : marks) {
			if (mark != null) {
				squares.add(new Progress.Strip(mark.getX(), mark.getY(), mark.getZ(), 1));
			}
		}

		HighlightRenderer.show(squares);
		return squares.size();
	}

	private void pause() {
		if (body != null) {
			body.stopWalking();
		}

		restocker = null;
		closeMenusFor = 0;
		running = false;
	}

	/** Stops and forgets the position. */
	private void stop() {
		pause();
		body = null;
		planter = null;
	}

	private void clear() {
		stop();
		marks[0] = null;
		marks[1] = null;
		markedLevel = null;
		region = null;
		progress = null;
		HighlightRenderer.show(List.of());
	}
}
