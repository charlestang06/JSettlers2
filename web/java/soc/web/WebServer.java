// SPDX-License-Identifier: GPL-3.0-only
package soc.web;

import static soc.web.Json.object;
import static soc.web.WebSeat.check;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import soc.game.SOCBoard4p;
import soc.server.SOCServer;
import soc.util.SOCGameList;

/** Small HTTP adapter around a stock JSettlers practice server and its ordinary Java clients. */
public final class WebServer {
    private static final String SOCKET = SOCServer.PRACTICE_STRINGPORT;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final long IDLE_LIMIT = TimeUnit.MINUTES.toMillis(30);
    private static final Map<String, String> ASSETS = Map.of(
            "index.html", "text/html; charset=UTF-8", "app.js", "text/javascript; charset=UTF-8",
            "board.js", "text/javascript; charset=UTF-8", "style.css", "text/css; charset=UTF-8");
    private final Map<String, Room> rooms = new HashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final SOCServer gameServer;
    private final TradeConfirmation trades;
    private final Path assets;
    private final String tableInfo;
    private final boolean tabletop = Boolean.getBoolean("jsettlers.tabletopPractice");

    private WebServer(Path assets, Properties settings, String tableInfo) throws ReflectiveOperationException {
        this.assets = assets;
        this.tableInfo = tableInfo;
        String factory = System.getProperty("jsettlers.web.server");
        if (tabletop) {
            // The tabletop referee collects replies and settles the buyer's chosen price.
            // Native observers must be attached to that same server before the first move.
            gameServer = factory == null || factory.isBlank()
                    ? new SOCServer(SOCKET, settings)
                    : SOCServer.class.cast(Class.forName(factory).getMethod("practice", Properties.class)
                            .invoke(null, settings));
            trades = null;
        } else if (factory == null || factory.isBlank()) {
            TradeConfirmation.Server server = new TradeConfirmation.Server(SOCKET, settings);
            gameServer = server;
            trades = server.confirmations();
        } else {
            // Optional extension for local replay or instrumentation. It uses the same game handler.
            gameServer = Class.forName(factory).asSubclass(SOCServer.class)
                    .getConstructor(String.class, Properties.class).newInstance(SOCKET, settings);
            trades = (TradeConfirmation) gameServer.getClass().getMethod("confirmations").invoke(gameServer);
        }
        gameServer.start();
        Executors.newSingleThreadScheduledExecutor().scheduleAtFixedRate(this::expire, 1, 1, TimeUnit.MINUTES);
    }

    public static void main(String[] args) throws Exception {
        Path assets = Path.of(System.getProperty("jsettlers.web.assets", "web/public")).toAbsolutePath();
        if (!Files.isRegularFile(assets.resolve("index.html")))
            throw new IllegalArgumentException("Web assets not found at " + assets);
        boolean smoke = args.length == 1 && "--smoke".equals(args[0]);
        String bind = smoke ? "127.0.0.1" : System.getProperty("jsettlers.web.bind", "127.0.0.1");
        int port = smoke ? 0 : Integer.getInteger("jsettlers.web.port", 8765);
        HttpServer http = HttpServer.create(new InetSocketAddress(bind, port), 16);
        Properties settings = new Properties();
        String bots = System.getProperty(SOCServer.PROP_JSETTLERS_BOTS_START3P, "");
        settings.setProperty(SOCServer.PROP_JSETTLERS_STARTROBOTS, bots.isEmpty() ? "3" : "0");
        if (!bots.isEmpty()) settings.setProperty(SOCServer.PROP_JSETTLERS_BOTS_START3P, bots);
        settings.setProperty(SOCServer.PROP_JSETTLERS_BOTS_TIMEOUT_TURN, "180");
        settings.setProperty(SOCServer.PROP_JSETTLERS_GAME_DISALLOW_6PLAYER, "Y");
        settings.setProperty(SOCServer.PROP_JSETTLERS_GAME_DISALLOW_SEA__BOARD, "Y");
        WebServer app = new WebServer(assets, settings, robotLabel(bots));
        http.setExecutor(Executors.newFixedThreadPool(12));
        http.createContext("/", app::serve);
        http.start();
        String address = bind.equals("0.0.0.0") ? "127.0.0.1" : bind;
        URI url = new URI("http", null, address, http.getAddress().getPort(), "/", null, null);
        System.out.println("JSettlers Web is ready at " + url);
        if (smoke) {
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (app.gameServer.getRobotCount() < 3 && System.nanoTime() < deadline)
                    Thread.sleep(25);
                check(app.gameServer.getRobotCount() == 3, "Expected three connected Practice opponents.");
                try (java.io.InputStream info = url.resolve("/api/info").toURL().openStream()) {
                    String lobby = new String(info.readAllBytes(), StandardCharsets.UTF_8);
                    check(lobby.contains("\"bots\":" + Json.encode(app.tableInfo))
                            && lobby.contains("\"tabletop\":" + app.tabletop),
                            "The browser lobby did not report the configured opponents and rules.");
                }
                System.out.println("Browser lobby ready with three opponents: " + app.tableInfo);
            } catch (Exception error) {
                error.printStackTrace();
                System.exit(1);
            }
            app.gameServer.stopServer();
            System.exit(0);
        }
        if (Boolean.getBoolean("jsettlers.web.open") && Desktop.isDesktopSupported()) {
            try {
                Desktop.getDesktop().browse(url);
            } catch (IOException | UnsupportedOperationException e) {
                System.err.println("Open " + url + " in your browser.");
            }
        }
    }

    private static String robotLabel(String bots) {
        String configured = System.getProperty("jsettlers.web.botLabel");
        if (configured != null && !configured.isBlank()) return configured;
        if (bots.isEmpty()) return "JSettlers bots";
        try {
            String type = bots.split(",")[1];
            return (String) Class.forName(type).getMethod("opponentLabel").invoke(null);
        } catch (ReflectiveOperationException | IndexOutOfBoundsException e) {
            return "Custom JSettlers bots";
        }
    }

    private void serve(HttpExchange http) throws IOException {
        try {
            http.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            http.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            http.getResponseHeaders().set("Content-Security-Policy",
                    "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
                    + "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            String path = http.getRequestURI().getPath();
            boolean get = http.getRequestMethod().equals("GET");
            boolean post = http.getRequestMethod().equals("POST");
            try {
                if (get && path.equals("/api/info")) {
                    send(http, 200, object("bots", tableInfo, "tabletop", tabletop, "board", Preview.GEOMETRY));
                } else if (post && path.equals("/api/room")) {
                    if (!"JSettlers Web".equals(http.getRequestHeaders().getFirst("X-JSettlers-Client"))) {
                        send(http, 403, object("error", "Open this page to start a game."));
                        return;
                    }
                    Session session = enter(form(http));
                    send(http, 201, object("token", session.token, "state", state(session)));
                } else if ((get && path.equals("/api/state")) || (post && path.equals("/api/action"))) {
                    Session session = sessions.get(http.getRequestHeaders().getFirst("Authorization") == null
                            ? "" : http.getRequestHeaders().getFirst("Authorization").replaceFirst("^Bearer ", ""));
                    if (session == null) {
                        send(http, 401, object("error", "This seat has expired. Join a new game."));
                        return;
                    }
                    session.lastSeen = System.currentTimeMillis();
                    if (get) send(http, 200, state(session));
                    else send(http, 200, act(session, form(http)));
                } else if (get) {
                    String file = path.equals("/") ? "index.html" : path.substring(1);
                    if (ASSETS.containsKey(file)) bytes(http, 200, ASSETS.get(file), Files.readAllBytes(assets.resolve(file)));
                    else send(http, 404, object("error", "Page not found."));
                } else {
                    send(http, 404, object("error", "Action not found."));
                }
            } catch (NumberFormatException e) {
                send(http, 400, object("error", "Invalid action value."));
            } catch (IllegalArgumentException e) {
                send(http, 409, object("error", e.getMessage()));
            } catch (IOException e) {
                throw e; // Client closed the request
            } catch (Exception e) {
                e.printStackTrace(System.err);
                send(http, 500, object("error", "JSettlers couldn’t complete that action. Try again."));
            }
        } finally {
            http.close();
        }
    }

    private synchronized Session enter(Map<String, String> input) throws Exception {
        String name = input.getOrDefault("name", "").strip();
        check(name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N}_ .-]{0,17}"), "Use 1–18 letters, numbers, spaces, or dashes for your name.");
        String mode = input.getOrDefault("mode", "");
        boolean joining = mode.equals("join");
        check(joining || mode.equals("practice") || mode.equals("friends"), "Choose a game mode.");
        check(sessions.size() < 48, "This server has no free seats.");
        Room room;
        if (joining) {
            String code = input.getOrDefault("code", "").strip().toUpperCase(Locale.ROOT);
            room = rooms.get(code);
            check(room != null, "That room code isn’t on this server.");
            check(!room.started && room.startRequested == 0 && !room.practice, "This game has already started.");
            check(room.members.size() < 4, "This room is full.");
        } else {
            check(rooms.size() < 12, "This server has no free tables.");
            String code;
            do {
                code = String.format(Locale.ROOT, "%06X", RANDOM.nextInt(0x1000000));
            } while (SOCGameList.REGEX_ALL_DIGITS_OR_PUNCT.matcher(code).matches()
                    || rooms.containsKey(code) || gameServer.getGame(code) != null);
            room = new Room(code, mode.equals("practice"));
        }
        int index = 0;
        while (room.members.containsKey(index)) index++;
        if (room.members.isEmpty()) room.host = index;
        WebSeat client = new WebSeat(SOCKET, room.code, name, trades);
        try {
            client.enter(index);
            if (trades != null) trades.register(room.code, name);
            byte[] secret = new byte[24];
            RANDOM.nextBytes(secret);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
            Session session = new Session(token, index, room, client);
            room.members.put(index, session);
            sessions.put(token, session);
            rooms.put(room.code, room);
            if (room.practice) {
                room.startRequested = System.currentTimeMillis();
                client.begin();
            }
            return session;
        } catch (Exception e) {
            client.close();
            throw e;
        }
    }

    private synchronized Map<String, Object> state(Session session) {
        Room room = session.room;
        if (!room.started && room.startRequested > 0 && System.currentTimeMillis() - room.startRequested > 8_000)
            room.startRequested = 0;
        Map<String, Object> state = session.client.snapshot(session.index == room.host, room.practice, room.startRequested > 0);
        if (!"lobby".equals(state.get("phase"))) {
            room.started = true;
            room.startRequested = 0;
        }
        return state;
    }

    private Map<String, Object> act(Session session, Map<String, String> input) throws Exception {
        String action = input.get("action");
        if ("leave".equals(action)) {
            leave(session);
            return object("ok", true);
        }
        if ("start".equals(action)) {
            start(session);
        } else {
            session.client.action(input);
        }
        return object("ok", true);
    }

    private synchronized void start(Session session) {
        Room room = session.room;
        check(room.members.get(session.index) == session && session.index == room.host && !room.started
                && room.startRequested == 0, "Only the host can start an open room.");
        room.startRequested = System.currentTimeMillis();
        session.client.begin();
    }

    private synchronized void leave(Session session) {
        if (sessions.remove(session.token) == null) return;
        Room room = session.room;
        room.members.remove(session.index);
        session.client.close();
        if (trades != null) trades.unregister(room.code, session.client.getNickname());
        if (room.members.isEmpty()) {
            rooms.remove(room.code);
            gameServer.inQueue.post(() -> {
                if (gameServer.getGame(room.code) != null)
                    gameServer.destroyGameAndBroadcast(room.code, "Web room closed");
            });
        } else if (room.host == session.index) {
            room.host = room.members.keySet().iterator().next();
        }
    }

    private void expire() {
        long now = System.currentTimeMillis();
        for (Session session : sessions.values())
            if (now - session.lastSeen > IDLE_LIMIT) leave(session);
    }

    private static Map<String, String> form(HttpExchange http) throws IOException {
        String type = http.getRequestHeaders().getFirst("Content-Type");
        check(type != null && type.startsWith("application/x-www-form-urlencoded"), "Invalid request format.");
        byte[] bytes = http.getRequestBody().readNBytes(4097);
        check(bytes.length <= 4096, "Request is too large.");
        Map<String, String> fields = new HashMap<>();
        for (String entry : new String(bytes, StandardCharsets.UTF_8).split("&")) {
            String[] keyValue = entry.split("=", 2);
            if (keyValue.length == 2)
                fields.put(URLDecoder.decode(keyValue[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(keyValue[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private static void send(HttpExchange exchange, int status, Map<String, Object> content) throws IOException {
        bytes(exchange, status, "application/json; charset=UTF-8", Json.encode(content).getBytes(StandardCharsets.UTF_8));
    }

    private static void bytes(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static final class Preview {
        static final Map<String, Object> GEOMETRY = create();

        private static Map<String, Object> create() {
            SOCBoard4p board = new SOCBoard4p(null);
            board.makeNewBoard(null);
            return new BoardView(board).geometry();
        }
    }

    private static final class Room {
        final String code;
        final boolean practice;
        final Map<Integer, Session> members = new LinkedHashMap<>();
        int host;
        long startRequested;
        boolean started;

        Room(String code, boolean practice) {
            this.code = code;
            this.practice = practice;
        }
    }

    private static final class Session {
        final String token;
        final int index;
        final Room room;
        final WebSeat client;
        volatile long lastSeen = System.currentTimeMillis();

        Session(String token, int index, Room room, WebSeat client) {
            this.token = token;
            this.index = index;
            this.room = room;
            this.client = client;
        }
    }
}
