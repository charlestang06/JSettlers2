"""Drive the real JSettlers browser controls and independently verify referee receipts."""
# SPDX-License-Identifier: GPL-3.0-only

import argparse
from contextlib import suppress
from dataclasses import dataclass
import json
import time
from urllib.parse import parse_qs

from playwright.sync_api import Error, expect, sync_playwright


RESOURCES = ("Wood", "Brick", "Wool", "Grain", "Ore")
NAMES = ("Browser Ada", "Browser Bea", "Browser Cy", "Browser Dee")
CORNERS = {(0, -2), (1, -1), (1, 1), (0, 2), (-1, 1), (-1, -1)}


def wait_for(get, wanted, seconds=12):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        value = get()
        if wanted(value):
            return value
        time.sleep(0.075)
    raise AssertionError("The referee did not reach the expected state")


@dataclass
class Seat:
    page: object
    url: str
    token: str
    name: str

    @property
    def headers(self):
        return {"Authorization": f"Bearer {self.token}", "X-JSettlers-Client": "JSettlers Web"}

    def state(self):
        response = self.page.request.get(f"{self.url}/api/state", headers=self.headers)
        assert response.ok, response.json()
        return response.json()

    def button(self, name):
        return self.page.get_by_role("button", name=name, exact=True)

    def click(self, button, expected=200):
        with self.page.expect_response(lambda r: r.url.endswith("/api/action") and r.request.method == "POST") as action:
            button.click()
        response = action.value
        assert response.status == expected, (response.request.post_data, response.status, response.json())
        return response

    def stale(self, **form):
        result = self.page.request.post(f"{self.url}/api/action", headers=self.headers, form=form)
        assert result.status == 409, (form, result.status, result.json())

    def leave(self):
        self.page.request.post(f"{self.url}/api/action", headers=self.headers, form={"action": "leave"}, timeout=2500)


def join(browser, url, name, code=None):
    page = browser.new_context(viewport={"width": 1440, "height": 960}).new_page()
    page.goto(url)
    expect(page.locator("#preview")).to_be_visible()
    page.get_by_label("Your name").fill(name)
    if code is not None:
        page.get_by_role("button", name="Join room", exact=True).click()
        page.get_by_label("Room code").fill(code)
    with page.expect_response(lambda r: r.url.endswith("/api/room") and r.request.method == "POST") as created:
        page.get_by_role("button", name="Join game" if code else "Create room", exact=True).click()
    response = created.value
    assert response.status == 201, (name, response.json())
    initial = response.json()
    expect(page.locator("#game")).to_be_visible()
    return Seat(page, url, initial["token"], name), initial["state"]["room"]


def choose_settlement(state):
    # Prefer interior early sites so opening wallets have two or more distinct
    # resources and the live trade needs no fixture or resource injection.
    board = state["board"]
    nodes = {node: (x, y) for node, x, y in board["nodes"]}

    def rank(node):
        x, y = nodes[node]
        nearby = [t["type"] for t in board["tiles"] if (x - t["x"], y - t["y"]) in CORNERS and t["type"] != 6]
        return len(set(nearby)), len(nearby), -node

    return max(state["targets"]["settlement"], key=rank)


def all_states(seats):
    return [seat.state() for seat in seats]


def opening(seats):
    seats[0].click(seats[0].button("Start game"))
    for _ in range(16):
        states = wait_for(lambda: all_states(seats),
                          lambda views: sum(v["phase"].startswith("initial-") for v in views) == 1)
        (view,) = [v for v in states if v["phase"].startswith("initial-")]
        piece = view["phase"].split("-")[1]
        coord = choose_settlement(view) if piece == "settlement" else view["targets"][piece][0]
        seat = seats[view["seat"]]
        seat.click(seat.page.locator(f'#board-targets .target-{piece}[data-id="{coord}"]'))
        wait_for(seat.state, lambda observed: len(observed["pieces"]) > len(view["pieces"]))
    states = wait_for(lambda: all_states(seats), lambda views: any(v["phase"] == "roll" for v in views))
    assert all(len(state["pieces"]) == 16 for state in states)
    return states


def roll(seats, states):
    owner = next(view["seat"] for view in states if view["phase"] == "roll")
    buyer = seats[owner]
    buyer.click(buyer.button("Roll dice"))
    view = wait_for(buyer.state, lambda v: v["phase"] in {"play", "robber"})
    if view["phase"] == "robber":
        target = view["targets"]["robber"][0]
        buyer.click(buyer.page.locator(f'#board-targets .target-robber[data-id="{target}"]'))
        view = wait_for(buyer.state, lambda v: v["phase"] in {"play", "steal"})
        if view["phase"] == "steal":
            victim = next(player["name"] for player in view["players"] if view["victims"][player["seat"]])
            buyer.click(buyer.button(victim))
            wait_for(buyer.state, lambda v: v["phase"] == "play")
    return owner


def wallets(seats, tabletop=True):
    states = all_states(seats)
    hands = [state["hand"] for state in states]
    for viewer, state in enumerate(states):
        assert state["seat"] == viewer
        if tabletop:
            assert state["tabletop"] is True
            assert len(state["bank"]) == 5
            assert [n + sum(hand[i] for hand in hands) for i, n in enumerate(state["bank"])] == [19] * 5
        for player in state["players"]:
            assert "hand" not in player
            assert player["cards"] == sum(hands[player["seat"]])
    return hands, states[0].get("bank")


def trade_terms(hands, owner):
    """Choose a funded original and a genuinely different funded revision."""
    buyer = hands[owner]
    for seller, hand in enumerate(hands):
        if seller == owner:
            continue
        for give, count in enumerate(buyer):
            if not count:
                continue
            for get, have in enumerate(hand):
                if give == get or not have:
                    continue
                if count > 1:
                    return seller, give, get, give, 2
                alt = next((i for i, n in enumerate(buyer) if i not in {give, get} and n), None)
                if alt is not None:
                    return seller, give, get, alt, 1
    raise AssertionError("The real opening produced no affordable distinct revision")


def open_composer(seat):
    if seat.button("New offer").is_visible():
        seat.button("New offer").click()
    else:
        launch = seat.page.locator("#trade-launch")
        expect(launch).to_have_accessible_name("Offer trade")
        button = launch.bounding_box()
        strip = seat.page.locator(".turn-strip").bounding_box()
        assert button and strip and button["x"] <= strip["x"] + 24, "Offer trade left the left side of the turn strip"
        launch.click()
    return composer_region(seat)


def composer_region(seat):
    tray = seat.page.locator(".play-area .stage #trade-composer")
    expect(tray).to_be_visible()
    panel = tray.bounding_box()
    play = seat.page.locator(".play-area .stage").bounding_box()
    assert panel and play, "missing visible composer or play surface"
    assert play["x"] - 2 <= panel["x"] <= play["x"] + 24, "composer left the left side of the play surface"
    assert panel["y"] + panel["height"] / 2 > play["y"] + play["height"] / 2, "composer left the lower play surface"
    return tray


def verify_composer_end_guard(seat):
    end = seat.button("End turn")
    expect(end).to_be_enabled()
    before = seat.state()
    submitted = []

    def remember(request):
        if request.url.endswith("/api/action") and request.method == "POST":
            submitted.append(parse_qs(request.post_data or "").get("action"))

    seat.page.on("request", remember)
    try:
        tray = open_composer(seat)
        expect(end).to_be_disabled()
        end.evaluate("(button) => { button.focus(); button.click(); }")
        expect(end).not_to_be_focused()
        bounds = end.bounding_box()
        assert bounds
        seat.page.mouse.click(bounds["x"] + bounds["width"] / 2, bounds["y"] + bounds["height"] / 2)
        during = seat.state()
        assert (during["turn"], during["round"], during["phase"]) == (before["turn"], before["round"], "play")
        assert ["end"] not in submitted
        tray.get_by_role("button", name="Close", exact=True).click()
        expect(tray).to_be_hidden()
        expect(end).to_be_enabled()
        assert ["end"] not in submitted
    finally:
        seat.page.remove_listener("request", remember)


def compose(seat, give, get, recipients):
    tray = open_composer(seat)
    tray.get_by_role("button", name=f"Add {RESOURCES[give]} · You give", exact=True).click()
    tray.get_by_role("button", name=f"Add {RESOURCES[get]} · You get", exact=True).click()
    for name in NAMES:
        if name != seat.name:
            tray.get_by_role("checkbox", name=name, exact=True).set_checked(name in recipients)
    seat.click(tray.get_by_role("button", name="Send offer", exact=True))
    review = seat.page.locator('.sidebar #tabletop-market[data-view="review"]')
    expect(review).to_be_visible()
    panel = review.bounding_box()
    sidebar = seat.page.locator(".sidebar").bounding_box()
    assert panel and sidebar and panel["y"] <= sidebar["y"] + 24, "review left the top of the right sidebar"


def market(seat, ready=False):
    return wait_for(seat.state, lambda view: view["market"] and (not ready or view["market"]["choices"]))["market"]


def verify_payment(seats, before, owner, seller, pay, take):
    expected = [hand.copy() for hand in before]
    for i, (p, r) in enumerate(zip(pay, take, strict=True)):
        expected[owner][i] += r - p
        expected[seller][i] += p - r
    wait_for(lambda: all_states(seats),
             lambda views: all(view["market"] is None for view in views)
             and [view["hand"] for view in views] == expected)
    assert wallets(seats)[0] == expected


def one(resource, count=1):
    return [count if i == resource else 0 for i in range(5)]


def verify_phone_trade_layout(browser, buyer, give, get, seller):
    # Start at phone width with an actual open-market snapshot. Resizing a
    # desktop page would bypass the direct-load placement path.
    state = buyer.state()
    with browser.new_context(viewport={"width": 320, "height": 568}) as context:
        page = context.new_page()
        page.add_init_script("sessionStorage.setItem('jsettlersSeat', 'phone-layout-fixture');")
        page.route("**/api/state", lambda route: route.fulfill(json=state))
        page.goto(buyer.url)
        review = page.locator(".play-area > #tabletop-market")
        stage = page.locator(".play-area > .stage")
        end = page.get_by_role("button", name="End turn", exact=True)
        expect(review).to_be_visible()
        offer_box, board_box = review.bounding_box(), stage.bounding_box()
        assert offer_box["y"] + offer_box["height"] <= board_box["y"] + 2
        assert abs(offer_box["x"] + offer_box["width"] - board_box["x"] - board_box["width"]) <= 2
        expect(end).to_be_disabled()

        state.update(market=None, offers=[], lastMarket=None)
        expect(review).to_be_hidden()
        page.get_by_role("button", name="Offer trade", exact=True).click()
        composer = page.locator(".play-area > #trade-composer")
        composer.get_by_role("button", name=f"Add {RESOURCES[give]} · You give", exact=True).click()
        composer.get_by_role("button", name=f"Add {RESOURCES[get]} · You get", exact=True).click()
        composer.get_by_role("checkbox", name=seller, exact=True).check()
        send = composer.get_by_role("button", name="Send offer", exact=True)
        expect(send).to_be_enabled()
        board_box, draft_box, send_box = stage.bounding_box(), composer.bounding_box(), send.bounding_box()
        assert abs(draft_box["x"] - board_box["x"]) <= 2
        assert draft_box["y"] >= board_box["y"] + board_box["height"] - 2
        for axis, size in (("x", "width"), ("y", "height")):
            assert draft_box[axis] <= send_box[axis]
            assert send_box[axis] + send_box[size] <= draft_box[axis] + draft_box[size] + 1
        assert composer.evaluate("node => node.scrollHeight <= node.clientHeight + 1")
        expect(end).to_be_disabled()


def verify_trade(browser, seats, owner):
    hands, bank = wallets(seats)
    buyer = seats[owner]
    seller_i, give, get, changed, requested = trade_terms(hands, owner)
    seller = seats[seller_i]
    bystander = seats[next(i for i in range(4) if i not in {owner, seller_i})]
    for seat in seats:
        expect(seat.page.get_by_role("region", name="Resource bank", exact=True)).to_be_visible()

    verify_composer_end_guard(buyer)

    # Original willingness and decline are both visible and never move cash.
    compose(buyer, give, get, {seller.name, bystander.name})
    opened = market(seller)
    expect(seller.page.locator('.sidebar #tabletop-market[data-view="review"]')).to_contain_text(buyer.name)
    seller.click(seller.button("Accept original"))
    wait_for(buyer.state, lambda v: any(r["seat"] == seller_i and r["kind"] == "willing" for r in v["market"]["replies"]))
    assert market(buyer)["choices"] == []
    expect(buyer.button(f"Trade with {seller.name}")).to_have_count(0)
    assert wallets(seats) == (hands, bank)
    bystander.click(bystander.button("Decline"))
    accepted = market(buyer, ready=True)
    assert accepted["choices"][0]["kind"] == "willing"
    verify_phone_trade_layout(browser, buyer, give, get, seller.name)
    confirm_button = buyer.button(f"Trade with {seller.name}")
    expect(confirm_button).to_be_enabled()
    old_listener = confirm_button.element_handle()
    buyer.click(buyer.button("Withdraw offer"))
    wait_for(lambda: all_states(seats), lambda views: all(v["market"] is None for v in views))
    assert wallets(seats) == (hands, bank)

    # After a new original with the same terms, old actions still identify the old market.
    compose(buyer, give, get, {seller.name})
    replacement = market(seller)
    assert replacement["id"] != opened["id"]
    expect(buyer.page.locator("#tabletop-market")).to_contain_text("Original offer")
    buyer.stale(action="confirm", generation=opened["id"], id=accepted["choices"][0]["id"])
    seller.stale(action="counter", generation=opened["id"], give=",".join(map(str, one(get))),
                 get=",".join(map(str, one(changed, requested))))
    if old_listener is not None:
        with buyer.page.expect_response(lambda r: r.url.endswith("/api/action")) as rejected:
            old_listener.evaluate("(button) => button.click()")
        assert rejected.value.status == 409
    assert market(seller)["id"] == replacement["id"] and wallets(seats) == (hands, bank)

    seller.button("Counteroffer").click()
    tray = composer_region(seller)
    original = seller.page.locator(".sidebar #tabletop-market .tabletop-original")
    expect(original).to_be_visible()
    if changed != give:
        tray.get_by_role("button", name=f"Remove {RESOURCES[give]} · You get", exact=True).click()
    increment = requested if changed != give else requested - 1
    for _ in range(increment):
        tray.get_by_role("button", name=f"Add {RESOURCES[changed]} · You get", exact=True).click()
    seller.click(tray.get_by_role("button", name="Send counteroffer", exact=True))
    reviewed = market(buyer, ready=True)
    choice = reviewed["choices"][0]
    assert choice["kind"] == "counter" and choice["give"] == one(changed, requested) and choice["get"] == one(get)
    expect(bystander.page.locator("#tabletop-market")).to_contain_text("Counteroffer")
    assert wallets(seats) == (hands, bank)
    buyer.click(buyer.button(f"Trade with {seller.name}"))
    verify_payment(seats, hands, owner, seller_i, one(changed, requested), one(get))

    # A new original reverses one unit of the preceding transfer as a
    # deterministic way to exercise the distinct original settlement contract.
    hands, _ = wallets(seats)
    compose(buyer, get, changed, {seller.name})
    market(seller)
    seller.click(seller.button("Accept original"))
    market(buyer, ready=True)
    buyer.click(buyer.button(f"Trade with {seller.name}"))
    verify_payment(seats, hands, owner, seller_i, one(get), one(changed))

    hands, bank = wallets(seats)
    compose(buyer, changed, get, {seller.name})
    expiring = market(seller)
    wait_for(buyer.state, lambda v: v["market"] is None
             and v["lastMarket"]["id"] == expiring["id"] and v["lastMarket"]["outcome"] == "no_partner", seconds=24)
    expect(buyer.page.locator("#tabletop-market")).to_contain_text("No seller accepted.")
    expect(seller.button("Accept original")).to_have_count(0)
    assert wallets(seats) == (hands, bank)


def verify_shortage(browser, seat):
    # Use a real state shape with rare stock injected into the browser only.
    # These controls never act on the live table or infer backend legality.
    baseline = seat.state()
    page = browser.new_context(viewport={"width": 1280, "height": 900}).new_page()
    injected = dict(baseline, hand=[4, 0, 0, 0, 0], rates=[4] * 5, bank=[15, 0, 1, 4, 5],
                    market=None, offers=[], lastMarket=None, phase="play")
    page.add_init_script("sessionStorage.setItem('jsettlersSeat', 'browser-test-fixture');")
    page.route("**/api/state", lambda route: route.fulfill(json=injected))
    actions = []

    def action(route):
        actions.append(route.request.post_data)
        if injected["phase"] == "plenty":
            injected.update(phase="play", hand=[5, 0, 0, 0, 0], bank=[0] * 5)
        route.fulfill(json={"ok": True})

    page.route("**/api/action", action)
    page.goto(seat.url)
    expect(page.locator("#tabletop-bank")).to_be_visible()
    expect(page.locator("#tabletop-bank .out-of-stock")).to_contain_text("Brick")
    page.get_by_role("button", name="Offer trade", exact=True).click()
    composer = page.locator("#trade-composer")
    composer.get_by_role("button", name="Bank trade", exact=True).click()
    composer.get_by_role("button", name="Give 4 Wood", exact=True).click()
    expect(composer.get_by_role("button", name="Get 1 Brick", exact=True)).to_be_disabled()
    expect(composer.get_by_role("button", name="Trade with bank", exact=True)).to_be_disabled()
    expect(composer.get_by_role("button", name="Get 1 Wool", exact=True)).to_be_enabled()
    assert actions == []

    injected.update(phase="plenty", bank=[1, 0, 0, 0, 0], plentyCount=1)
    sheet = page.locator("#sheet")
    expect(sheet).to_be_visible()
    expect(sheet.get_by_role("button", name="Add Brick · Cards to receive", exact=True)).to_be_disabled()
    expect(sheet.get_by_role("button", name="Take resources", exact=True)).to_be_disabled()
    sheet.get_by_role("button", name="Add Wood · Cards to receive", exact=True).click()
    expect(sheet).to_contain_text("1 of 1 selected")
    expect(sheet.get_by_role("button", name="Add Wood · Cards to receive", exact=True)).to_be_disabled()
    sheet.get_by_role("button", name="Take resources", exact=True).click()
    expect(sheet).to_be_hidden()
    assert len(actions) == 1 and parse_qs(actions[0]) == {"action": ["plenty"], "get": ["1,0,0,0,0"]}
    page.context.close()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("url", help="A separately started localhost web server")
    cli.add_argument("--stock-opening", action="store_true", help="Exercise the unmodified browser opening only")
    cli.add_argument("--chrome", help="Override the local Chrome executable")
    args = cli.parse_args()
    with sync_playwright() as play:
        options = {"executable_path": args.chrome} if args.chrome else {"channel": "chrome"}
        browser = play.chromium.launch(**options)
        seats = []
        errors = []
        room = None
        try:
            for name in NAMES:
                seat, room = join(browser, args.url.rstrip("/"), name, room)
                seats.append(seat)
                seat.page.on("pageerror", lambda error: errors.append(str(error)))
            states = opening(seats)
            owner = roll(seats, states)
            supply = seats[owner].state()["supply"]
            for piece, count in zip(("road", "settlement", "city"), supply, strict=True):
                expect(seats[owner].page.locator(f'#build [data-focus="{piece}"] .piece-count')).to_have_text(str(count))
            if args.stock_opening:
                wallets(seats, False)
                expect(seats[owner].page.locator("#tabletop-bank")).to_be_hidden()
            else:
                verify_trade(browser, seats, owner)
                verify_shortage(browser, seats[owner])
            assert not errors, errors
        finally:
            for seat in seats:
                with suppress(Error):
                    seat.leave()
            browser.close()
    print(json.dumps({"ok": True, "stock": args.stock_opening, "opening_pieces": 16,
                      "original_and_revised_payment": not args.stock_opening,
                      "browser_shortage_fixture": not args.stock_opening}))


if __name__ == "__main__":
    main()
