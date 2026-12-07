"""Exercise both robber paths at a live four-seat JSettlers Web table."""
# SPDX-License-Identifier: GPL-3.0-only

import argparse
from contextlib import suppress
import json

from tabletop_browser import CORNERS, Error, NAMES, RESOURCES, all_states, expect, join, opening, sync_playwright, wait_for


def action(seat, name, **fields):
    response = seat.page.request.post(
        f"{seat.url}/api/action", headers=seat.headers, form={"action": name, **fields},
    )
    assert response.ok, response.json()


def after_roll(seats, owner):
    discarded = set()

    def states_after_discards():
        states = all_states(seats)
        for state in states:
            seat = state["seat"]
            if state["phase"] == "discard" and seat not in discarded:
                remaining = state["discard"]
                basket = []
                for count in state["hand"]:
                    amount = min(remaining, count)
                    basket.append(amount)
                    remaining -= amount
                assert remaining == 0
                action(seats[seat], "discard", give=",".join(map(str, basket)))
                discarded.add(seat)
        return states

    return wait_for(states_after_discards,
                    lambda states: states[owner]["phase"] in {"robber", "play"}
                    and all(state["phase"] != "discard" for state in states))


def target_victims(view):
    actor = view["seat"]
    tiles = {tile["id"]: (tile["x"], tile["y"]) for tile in view["board"]["tiles"]}
    nodes = {node: (x, y) for node, x, y in view["board"]["nodes"]}
    eligible = {p["seat"] for p in view["players"] if p["cards"] > 0 and p["seat"] != actor}
    return {
        tile: {seat for kind, node, seat in view["pieces"]
               if kind in (1, 2) and seat in eligible
               and (nodes[node][0] - tiles[tile][0], nodes[node][1] - tiles[tile][1]) in CORNERS}
        for tile in view["targets"]["robber"]
    }


def robber_move(seats, owner, states, cases):
    buyer = seats[owner]
    targets = target_victims(states[owner])
    # Multiple victims are the least frequent geometry, so check them first.
    modes = ("none", "single", "multiple")
    target, victims = next(
        ((tile, victims) for mode in reversed(modes) if mode not in cases
         for tile, victims in targets.items() if modes[min(2, len(victims))] == mode),
        next(iter(targets.items())),
    )
    phase_after = "steal" if len(victims) > 1 else "play"
    buyer.click(buyer.page.locator(f'#board-targets .target-robber[data-id="{target}"]'))
    view = wait_for(buyer.state, lambda state: state["robber"] == target and state["phase"] == phase_after
                    and (phase_after != "steal" or any(state["victims"] or ())))
    dialog = buyer.page.get_by_role("dialog", name="Choose a player to rob", exact=True)
    victim = min(victims, default=None)
    mode = modes[min(2, len(victims))]
    if mode == "multiple":
        assert {i for i, allowed in enumerate(view["victims"]) if allowed} == victims
        assert all(state["victims"] is None for i, state in enumerate(all_states(seats)) if i != owner)
        expect(dialog).to_be_visible()
        for i, name in enumerate(NAMES):
            expect(dialog.get_by_role("button", name=name, exact=True)).to_have_count(int(i in victims))
        dialog.get_by_role("button", name="Close", exact=True).click()
        expect(dialog).to_be_hidden()
        assert buyer.state()["phase"] == "steal"
        buyer.button("Choose player").click()
        expect(dialog).to_be_visible()
        buyer.click(dialog.get_by_role("button", name=NAMES[victim], exact=True))

    if mode not in cases:
        cases[mode] = check_receipt(seats, owner, victim, states)
    expect(dialog).to_be_hidden()


def check_receipt(seats, owner, victim, before):
    last = [max((event["id"] for event in state["activity"]), default=0) for state in before]

    def after_with_events():
        states = all_states(seats)
        events = [[item for item in state["activity"] if item["kind"] == "robbery" and item["id"] > last[i]]
                  for i, state in enumerate(states)]
        return states, events

    after, events = wait_for(after_with_events,
                             lambda found: found[0][owner]["phase"] == "play" and all(found[1]))
    delta = [b - a for a, b in zip(before[owner]["hand"], after[owner]["hand"], strict=True)]
    assert sorted(delta) == [0, 0, 0, 0, int(victim is not None)], delta
    material = RESOURCES[delta.index(1)].lower() if victim is not None else None
    ordered = [owner, *(i for i in range(4) if i != owner)]
    if victim is not None:
        ordered.remove(victim)
        ordered.insert(1, victim)
    for i in ordered:
        if i == victim:
            assert [a - d for a, d in zip(before[i]["hand"], delta, strict=True)] == after[i]["hand"]
        elif i != owner:
            assert before[i]["hand"] == after[i]["hand"]
        assert before[i]["bank"] == after[i]["bank"] and after[i]["victims"] is None
        (receipt,) = events[i]
        involved = i in {owner, victim}
        assert receipt["who"] == NAMES[owner] and (receipt.get("involved") is True) == involved
        if not involved:
            assert "involved" not in receipt
        if victim is None:
            assert receipt["text"] == "did not steal a card."
        else:
            word = material if involved else "card"
            assert receipt["text"] == f"stole 1 {word} from {NAMES[victim]}."
        seat = seats[i]
        toast = seat.page.locator("#toast")
        if involved:
            expect(toast).to_be_visible()
            expect(toast).to_contain_text(NAMES[owner] + " " + receipt["text"])
        else:
            expect(toast).not_to_contain_text(receipt["text"])
        expect(seat.page.locator("#activity-feed .feed-entry.robbery").last).to_contain_text(receipt["text"])
    return {"from": victim, "to": owner, "private_resource": material, "public_type_redacted": True}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url", help="An isolated JSettlers Web server")
    args = parser.parse_args()
    with sync_playwright() as play:
        browser = play.chromium.launch(channel="chrome")
        seats = []
        cases = {}
        room = None
        try:
            for name in NAMES:
                seat, room = join(browser, args.url.rstrip("/"), name, room)
                seats.append(seat)
            opening(seats)
            # Rolls come from the same ordinary referee as manual games.
            for turn in range(1, 81):
                views = wait_for(lambda: all_states(seats), lambda states: any(s["phase"] == "roll" for s in states))
                owner = next(state["seat"] for state in views if state["phase"] == "roll")
                seats[owner].click(seats[owner].button("Roll dice"))
                states = after_roll(seats, owner)
                if states[owner]["phase"] == "robber":
                    robber_move(seats, owner, states, cases)
                if len(cases) == 3:
                    break
                wait_for(seats[owner].state, lambda state: state["phase"] == "play")
                action(seats[owner], "end")
            assert set(cases) == {"none", "single", "multiple"}, cases
        finally:
            for seat in seats:
                with suppress(Error):
                    seat.leave()
            browser.close()
    print(json.dumps({"checked": cases, "ordinary_rolls": turn}, sort_keys=True))


if __name__ == "__main__":
    main()
