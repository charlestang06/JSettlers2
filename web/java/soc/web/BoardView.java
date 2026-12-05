// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import static soc.web.Json.object;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import soc.game.SOCBoard;
import soc.game.SOCGame;
import soc.game.SOCPlayingPiece;

/** Relates the classic board's native coordinates to the drawing's pointy hex grid. */
final class BoardView {
    private final Map<Integer, int[]> nodes = new LinkedHashMap<>();
    private final Map<Integer, int[]> edges = new LinkedHashMap<>();
    private final List<Map<String, Object>> tiles = new ArrayList<>();
    private final List<Map<String, Object>> ports = new ArrayList<>();
    private final int[] land;

    BoardView(SOCBoard board) {
        land = board.getLandHexCoords();
        int[] dx = {0, 1, 1, 0, -1, -1};
        int[] dy = {-2, -1, 1, 2, 1, -1};
        for (int hex : land) {
            int a = hex >> 4;
            int b = hex & 15;
            // One x unit is half a hex width. One y unit is half a hex radius.
            int x = (a + b - 14) / 2;
            int y = (a - b) * 3 / 2;
            int[] adjacent = board.getAdjacentNodesToHex_arr(hex);
            tiles.add(object("id", hex, "x", x, "y", y,
                    "type", board.getHexTypeFromCoord(hex), "number", board.getNumberOnHexFromCoord(hex)));
            for (int i = 0; i < 6; i++) {
                int first = adjacent[i];
                int second = adjacent[(i + 1) % 6];
                nodes.putIfAbsent(first, new int[] {first, x + dx[i], y + dy[i]});
                int edge = board.getEdgeBetweenAdjacentNodes(first, second);
                edges.putIfAbsent(edge, new int[] {edge, first, second});
            }
        }
        int[] portEdges = board.getPortsEdges();
        for (int portEdge : portEdges) {
            int[] pair = edges.get(portEdge);
            if (pair != null)
                ports.add(object("edge", portEdge, "type", board.getPortTypeFromNodeCoord(pair[1])));
        }
    }

    Map<String, Object> geometry() {
        return object("tiles", tiles, "nodes", nodes.values(), "edges", edges.values(), "ports", ports);
    }

    int[] nodes() {
        return nodes.keySet().stream().mapToInt(Integer::intValue).toArray();
    }

    int[] edges() {
        return edges.keySet().stream().mapToInt(Integer::intValue).toArray();
    }

    int[] land() {
        return land;
    }

    static List<int[]> pieces(SOCGame game) {
        return java.util.Arrays.stream(game.getPlayers()).flatMap(player -> player.getPieces().stream())
                .map(BoardView::piece).collect(Collectors.toList());
    }

    private static int[] piece(SOCPlayingPiece piece) {
        return new int[] {piece.getType(), piece.getCoordinates(), piece.getPlayerNumber()};
    }
}
