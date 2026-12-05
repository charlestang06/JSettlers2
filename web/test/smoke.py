"""Integration check for the real JSettlers engine through the browser API."""
# SPDX-License-Identifier: GPL-3.0-only

import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

URL = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8765"


def request(path, token=None, status=200, **fields):
    headers = {"X-JSettlers-Client": "JSettlers Web"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = urllib.parse.urlencode(fields).encode() if fields else None
    req = urllib.request.Request(URL.rstrip("/") + "/api/" + path, data, headers)
    try:
        response = urllib.request.urlopen(req, timeout=8)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = json.load(response)
        assert response.code == status, (path, fields, response.code, body)
        return body


def wait_for(get, condition, seconds=9):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = get()
        if condition(value):
            return value
        time.sleep(0.075)
    raise AssertionError(f"State did not reach the expected condition: {value}")


def place_opening(tokens):
    def snapshot():
        return [request("state", token) for token in tokens]

    for _ in range(16):
        states = wait_for(
            snapshot,
            lambda states: any(
                s["phase"] in {"initial-settlement", "initial-road", "roll", "play"} for s in states
            ),
        )
        if next((s for s in states if s["phase"] in {"roll", "play"}), None):
            return states
        position = next(s for s in states if s["phase"].startswith("initial-"))
        piece = position["phase"].split("-")[1]
        choices = position["targets"][piece]
        assert choices, position["phase"]
        node = choices[-1]
        if piece == "road":
            settlement = [
                coord
                for kind, coord, seat in position["pieces"]
                if kind == 1 and seat == position["seat"]
            ][-1]
            ends = {edge: (a, b) for edge, a, b in position["board"]["edges"]}
            assert all(settlement in ends[edge] for edge in choices), (settlement, choices)
        request("action", tokens[position["seat"]], action="place", type=piece, coord=node)
        wait_for(
            lambda seat=position["seat"]: request("state", tokens[seat]),
            lambda new, phase=position["phase"]: new["phase"] != phase,
        )
    return wait_for(snapshot, lambda states: any(s["phase"] == "roll" for s in states))


def trade_pairs(states, proposer):
    for partner, state in enumerate(states):
        if partner == proposer:
            continue
        for give, available in enumerate(states[proposer]["hand"]):
            if not available:
                continue
            for get, in_partner in enumerate(state["hand"]):
                if in_partner and get != give:
                    return partner, give, get
    raise AssertionError(
        "Opening should give players at least two different resources to exchange."
    )


def verify_trade(tokens, states):
    proposer = next(i for i, s in enumerate(states) if s["phase"] == "roll")
    request("action", tokens[proposer], action="roll")
    active = wait_for(
        lambda: request("state", tokens[proposer]), lambda s: s["phase"] in {"play", "robber"}
    )
    if active["phase"] == "robber":
        # At the first roll nobody can be required to discard.
        request("action", tokens[proposer], action="robber", coord=active["targets"]["robber"][0])
        active = wait_for(
            lambda: request("state", tokens[proposer]), lambda s: s["phase"] in {"play", "steal"}
        )
        if active["phase"] == "steal":
            request("action", tokens[proposer], action="steal", seat=active["victims"].index(True))
            wait_for(lambda: request("state", tokens[proposer]), lambda s: s["phase"] == "play")
    states = [request("state", token) for token in tokens]
    partner, give, get = trade_pairs(states, proposer)
    for viewer, state in enumerate(states):
        assert state["seat"] == viewer
        for player in state["players"]:
            assert "hand" not in player
            assert player["cards"] == sum(states[player["seat"]]["hand"]), (viewer, player)

    def bundle(index):
        return ",".join(str(int(i == index)) for i in range(5))

    def offer():
        request(
            "action",
            tokens[proposer],
            action="offer",
            give=bundle(give),
            get=bundle(get),
            to=1 << partner,
        )
        view = wait_for(lambda: request("state", tokens[partner]), lambda s: len(s["offers"]) == 1)
        assert view["offers"][0]["requiresConfirmation"]
        return view["offers"][0]["id"]

    def accept(offer_id):
        request("action", tokens[partner], action="accept", **{"from": proposer}, id=offer_id)
        response = wait_for(
            lambda: request("state", tokens[proposer]),
            lambda s: s["offers"] and s["offers"][0]["choices"],
        )
        assert response["hand"] == states[proposer]["hand"]
        response_partner = request("state", tokens[partner])
        assert response_partner["hand"] == states[partner]["hand"]
        assert response_partner["offers"][0]["accepted"]
        return response["offers"][0]["choices"][0]["id"]

    stale = accept(offer())
    request("action", tokens[proposer], action="withdraw")
    wait_for(lambda: request("state", tokens[partner]), lambda s: not s["offers"])
    request("action", tokens[proposer], status=409, action="confirm", id=stale)
    reply = accept(offer())
    request("action", tokens[partner], status=409, action="confirm", id=reply)
    request("action", tokens[proposer], action="confirm", id=reply)
    request("action", tokens[proposer], status=409, action="confirm", id=reply)

    for seat, outgoing, incoming in [(proposer, give, get), (partner, get, give)]:
        expected = states[seat]["hand"].copy()
        expected[outgoing] -= 1
        expected[incoming] += 1
        wait_for(
            lambda seat=seat: request("state", tokens[seat]),
            lambda s, expected=expected: s["hand"] == expected and not s["offers"],
        )


def main():
    geometry = request("info")["board"]
    nodes = {node: (x, y) for node, x, y in geometry["nodes"]}
    assert (len(geometry["tiles"]), len(nodes), len(geometry["edges"]), len(geometry["ports"])) == (
        19,
        54,
        72,
        9,
    )
    for _, a, b in geometry["edges"]:
        dx, dy = abs(nodes[a][0] - nodes[b][0]), abs(nodes[a][1] - nodes[b][1])
        assert (dx, dy) in {(1, 1), (0, 2)}, (a, b, dx, dy)
    request("state", status=401)
    sessions = []
    try:
        suffix = time.monotonic_ns() % 1_000_000
        host = request("room", status=201, name=f"WebTest A{suffix}", mode="friends")
        sessions.append(host["token"])
        room = host["state"]["room"]
        for player in "BCD":
            session = request(
                "room", status=201, name=f"WebTest {player}{suffix}", mode="join", code=room
            )
            sessions.append(session["token"])
        request("action", sessions[1], status=409, action="start")
        request("action", sessions[0], action="start")
        states = place_opening(sessions)
        assert len(states[0]["pieces"]) == 16
        verify_trade(sessions, states)
    finally:
        for session in sessions:
            request("action", session, action="leave")
    print("Classic geometry, opening placements, resource visibility, and two-step trade passed.")


if __name__ == "__main__":
    main()
