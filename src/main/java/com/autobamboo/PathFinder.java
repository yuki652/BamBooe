package com.autobamboo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** A* search over block columns, so the player walks around obstacles. */
final class PathFinder {
	private static final int MARGIN = 6;
	/** Keeps a hopeless search in a huge region from freezing the game. */
	private static final int MAX_NODES = 20_000;
	private static final int STEP_COST = 1000;
	private static final int TURN_COST = 1;
	private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

	private record Node(int x, int z, int feetY, Node previous, int cost, int remaining) {
		int total() {
			return cost + remaining;
		}
	}

	private PathFinder() { }

	/** Corner points from the player to the target as {x, z}, or null when no way was found. */
	static List<int[]> find(Body body, Region region, int targetX, int targetZ) {
		int startX = (int) Math.floor(body.x());
		int startZ = (int) Math.floor(body.z());
		int minX = Math.min(Math.min(region.minX(), startX), targetX) - MARGIN;
		int maxX = Math.max(Math.max(region.maxX(), startX), targetX) + MARGIN;
		int minZ = Math.min(Math.min(region.minZ(), startZ), targetZ) - MARGIN;
		int maxZ = Math.max(Math.max(region.maxZ(), startZ), targetZ) + MARGIN;

		Map<Long, Integer> bestCost = new HashMap<>();
		PriorityQueue<Node> queue = new PriorityQueue<>(
				Comparator.comparingInt(Node::total).thenComparingInt(Node::remaining));
		queue.add(new Node(startX, startZ, (int) Math.floor(body.y() + 0.2), null, 0,
				remaining(startX, startZ, targetX, targetZ)));
		bestCost.put(key(startX, startZ), 0);

		for (int visited = 0; !queue.isEmpty() && visited < MAX_NODES; visited++) {
			Node node = queue.poll();

			if (node.x == targetX && node.z == targetZ) {
				return corners(node);
			}

			if (node.cost > bestCost.get(key(node.x, node.z))) {
				continue; // a cheaper way here was found meanwhile
			}

			for (int[] side : SIDES) {
				int x = node.x + side[0];
				int z = node.z + side[1];

				if (x < minX || x > maxX || z < minZ || z > maxZ) {
					continue;
				}

				boolean turns = node.previous != null
						&& (node.x - node.previous.x != side[0] || node.z - node.previous.z != side[1]);
				int cost = node.cost + STEP_COST + (turns ? TURN_COST : 0);

				if (cost >= bestCost.getOrDefault(key(x, z), Integer.MAX_VALUE)) {
					continue;
				}

				int feetY = body.feetLevel(x, z, node.feetY);

				if (feetY != Body.NO_FLOOR) {
					bestCost.put(key(x, z), cost);
					queue.add(new Node(x, z, feetY, node, cost, remaining(x, z, targetX, targetZ)));
				}
			}
		}

		return null;
	}

	private static int remaining(int x, int z, int targetX, int targetZ) {
		return (Math.abs(targetX - x) + Math.abs(targetZ - z)) * STEP_COST;
	}

	private static List<int[]> corners(Node end) {
		List<int[]> points = new ArrayList<>();
		points.add(new int[] {end.x, end.z});

		for (Node node = end.previous; node != null && node.previous != null; node = node.previous) {
			int[] last = points.getLast();

			// Keep a point only where the walk changes direction.
			if (node.previous.x != last[0] && node.previous.z != last[1]) {
				points.add(new int[] {node.x, node.z});
			}
		}

		return points.reversed();
	}

	private static long key(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}
}
