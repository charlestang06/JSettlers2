// SPDX-License-Identifier: GPL-3.0-only
import { Island, W, H, RESOURCE, RESOURCE_COLORS, SEAT_COLORS, icon } from './board.js';

const $ = id => document.getElementById(id);
const COSTS = {
  road: [1, 1, 0, 0, 0],
  settlement: [1, 1, 1, 1, 0],
  city: [0, 0, 0, 2, 3],
  dev: [0, 0, 1, 1, 1],
};
const LABELS = { road: 'Road', settlement: 'Settlement', city: 'City', dev: 'Develop', trade: 'Trade' };
const DEV_NAMES = { 1: 'Road Building', 2: 'Year of Plenty', 3: 'Monopoly', 9: 'Knight' };
const FORCED_PLACEMENT = {
  'initial-settlement': 'settlement', 'initial-road': 'road', 'free-road': 'road',
  'place-road': 'road', 'place-settlement': 'settlement', 'place-city': 'city', robber: 'robber',
};
const blanks = () => Array(5).fill(0);
const sum = list => list.reduce((a, b) => a + b, 0);
const memo = new Map();
let state, island, preview, geometryKey, placement, dialog, draft, pending, toastTimeout;
let token = sessionStorage.getItem('jsettlersSeat');
let feedMode = 'activity';
let lastError = 0;
let connectivity = '';
let phaseTransition = '';
let hiddenOfferKey = '';
let selectedOffer = null;
let entryBusy = false;

function element(tag, className = '', text = '') {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text) node.textContent = text;
  return node;
}

function button(text, className, activate, disabled = false) {
  const node = element('button', className, text);
  node.type = 'button';
  node.disabled = disabled;
  node.addEventListener('click', activate);
  return node;
}

function group(...children) {
  const fragment = document.createDocumentFragment();
  fragment.append(...children.filter(Boolean));
  return fragment;
}

function rebuild(id, value, render) {
  const serialized = JSON.stringify(value);
  if (memo.get(id) === serialized) return;
  memo.set(id, serialized);
  const target = $(id);
  const focus = target.contains(document.activeElement) ? document.activeElement.dataset.focus : null;
  target.replaceChildren(render());
  if (focus) {
    const next = [...target.querySelectorAll('[data-focus]')].find(el => el.dataset.focus === focus);
    next?.focus({ preventScroll: true });
  }
}

function setText(id, text) {
  const node = $(id);
  if (node.textContent !== text) node.textContent = text;
}

function focusKey(node, key) {
  node.dataset.focus = key;
  return node;
}

async function request(path, data, credential = token) {
  const headers = { 'X-JSettlers-Client': 'JSettlers Web' };
  if (credential) headers.Authorization = 'Bearer ' + credential;
  const options = { headers, signal: AbortSignal.timeout(7000) };
  if (data) {
    options.method = 'POST';
    options.body = new URLSearchParams(data);
  }
  const response = await fetch(path, options);
  const result = await response.json();
  if (!response.ok) {
    const error = new Error(result.error || 'The server couldn’t complete that request.');
    error.status = response.status;
    throw error;
  }
  return result;
}

function notify(text) {
  clearTimeout(toastTimeout);
  setText('toast', text);
  $('toast').hidden = false;
  toastTimeout = setTimeout(() => { $('toast').hidden = true; }, 5000);
}

function clearSeat() {
  token = null;
  state = null;
  placement = null;
  island = null;
  geometryKey = null;
  phaseTransition = '';
  hiddenOfferKey = '';
  selectedOffer = null;
  lastError = 0;
  connectivity = '';
  memo.clear();
  sessionStorage.removeItem('jsettlersSeat');
  $('game').hidden = true;
  $('landing').hidden = false;
  $('game-meta').hidden = true;
  $('leave').hidden = true;
  $('costs').hidden = true;
  closeDialog();
}

async function enter(event) {
  event.preventDefault();
  if (entryBusy) return;
  const mode = event.submitter?.value || 'practice';
  entryBusy = true;
  for (const control of $('entry-form').querySelectorAll('button')) control.disabled = true;
  setText('entry-error', 'Connecting to JSettlers…');
  try {
    const name = $('player-name').value.trim();
    const result = await request('/api/room', { mode, name, code: $('room-code').value }, null);
    sessionStorage.setItem('jsettlersSeat', result.token);
    localStorage.setItem('jsettlersName', name);
    token = result.token;
    acceptState(result.state);
    setText('entry-error', '');
    document.querySelector('#game button:not([disabled])')?.focus({ preventScroll: true });
  } catch (error) {
    setText('entry-error', error.message);
  } finally {
    entryBusy = false;
    for (const control of $('entry-form').querySelectorAll('button')) control.disabled = false;
  }
}

async function act(action, data = {}) {
  if (!token || pending) return false;
  const currentToken = token;
  pending = true;
  try {
    await request('/api/action', { action, ...data }, currentToken);
    if (action === 'leave') {
      clearSeat();
      window.history.replaceState(null, '', '/');
      return true;
    }
    await refresh();
    return true;
  } catch (error) {
    if (error.status === 401) clearSeat();
    notify(error.message);
    return false;
  } finally {
    pending = false;
  }
}

async function refresh() {
  const currentToken = token;
  if (!currentToken) return;
  const result = await request('/api/state', undefined, currentToken);
  if (currentToken !== token) return;
  connectivity = '';
  acceptState(result);
}

async function poll() {
  if (token && !pending) {
    try {
      await refresh();
    } catch (error) {
      if (error.status === 401) {
        clearSeat();
        notify(error.message);
      } else {
        connectivity = 'Reconnecting…';
        if (state) paintConnection();
        else setText('entry-error', connectivity);
      }
    }
  }
  setTimeout(poll, document.hidden ? 1600 : 470);
}

function acceptState(next) {
  const phaseChanged = state?.phase !== next.phase || state?.turn !== next.turn;
  if (phaseChanged) {
    placement = null;
    if (['discard', 'plenty', 'monopoly', 'trade'].includes(dialog)) closeDialog();
  }
  const key = JSON.stringify(next.board);
  if (next.board && key !== geometryKey) {
    island = new Island(next.board);
    geometryKey = key;
  }
  state = next;
  if (state.errorId > lastError) {
    lastError = state.errorId;
    notify(state.error);
  }
  if (phaseChanged && ['discard', 'plenty', 'monopoly'].includes(state.phase)) openDialog(state.phase);
  render();
}

function player(seat) {
  return state.players.find(player => player.seat === seat);
}

function paintConnection() {
  $('connection-status').hidden = !connectivity;
  setText('connection-status', connectivity);
}

function render() {
  $('landing').hidden = true;
  $('game').hidden = false;
  $('game-meta').hidden = false;
  $('leave').hidden = false;
  $('costs').hidden = false;
  setText('round-label', state.round > 0 ? 'Round ' + state.round : state.phase === 'lobby' ? 'Lobby' : 'Setup');
  $('room-label').hidden = state.phase !== 'lobby';
  setText('room-label', 'Room ' + state.room);
  const roll = state.roll > 0 ? String(state.roll) : '—';
  const rollLabel = $('last-roll');
  if (rollLabel.textContent !== roll) {
    rollLabel.textContent = roll;
    rollLabel.closest('.last-roll').animate([{ transform: 'translateY(3px)' }, { transform: 'translateY(0)' }], 310);
  }
  paintConnection();
  renderBoard();
  renderLobby();
  renderTurn();
  renderHand();
  renderPlayers();
  renderFeed();
  renderOffers();
}

function renderBoard() {
  const actual = state.board ? island : preview;
  const canvas = $('board');
  const key = JSON.stringify([!!actual, geometryKey, state.robber, state.roll, state.pieces]);
  if (memo.get('board') !== key && actual) {
    memo.set('board', key);
    actual.paint(canvas, state);
    canvas.classList.toggle('lobby-board', !state.board);
  }
  const type = FORCED_PLACEMENT[state.phase] || placement;
  const positions = state.targets[type] || [];
  rebuild('board-targets', [type, positions], () => {
    if (!actual || !type) return group();
    const locations = positions.map(id => {
      const [x, y, angle] = actual.location(type, id);
      const label = actual.describe(type, id);
      const target = button('', 'target target-' + type, async () => {
        const done = await act(type === 'robber' ? 'robber' : 'place', { type, coord: id });
        if (done && placement) {
          placement = null;
          render();
        }
      });
      target.dataset.id = id;
      target.dataset.focus = type + id;
      target.style.left = (100 * x / W) + '%';
      target.style.top = (100 * y / H) + '%';
      target.style.setProperty('--angle', (angle ?? 0) + 'rad');
      target.setAttribute('aria-label', label);
      target.title = label;
      return { target, x, y };
    });
    for (const [i, spot] of locations.entries()) {
      spot.target.tabIndex = i === 0 ? 0 : -1;
      spot.target.addEventListener('focus', () => {
        for (const location of locations) location.target.tabIndex = location === spot ? 0 : -1;
      });
      spot.target.addEventListener('keydown', event => {
        const direction = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[event.key];
        if (!direction) return;
        event.preventDefault();
        let best, bestScore = Infinity;
        for (const candidate of locations) {
          const dx = candidate.x - spot.x, dy = candidate.y - spot.y;
          const forward = direction[0] * dx + direction[1] * dy;
          if (forward <= 1) continue;
          const cross = direction[0] * dy - direction[1] * dx;
          const score = forward + Math.abs(cross) * 2;
          if (score < bestScore) { best = candidate; bestScore = score; }
        }
        best?.target.focus();
      });
    }
    return group(...locations.map(({target}) => target));
  });
}

function shareRoom() {
  const url = new URL(window.location.href);
  url.hash = 'room=' + state.room;
  if (navigator.clipboard?.writeText) {
    navigator.clipboard.writeText(url.href).then(
      () => notify('Invite link copied.'), () => notify('Room code ' + state.room));
  } else {
    notify('Room code ' + state.room);
  }
}

function renderLobby() {
  const lobby = $('lobby-card');
  lobby.hidden = state.phase !== 'lobby';
  if (lobby.hidden) return;
  rebuild('lobby-card', [state.practice, state.host, state.starting, state.players.length, state.room], () => {
    const title = element('h2', '', state.starting ? 'Setting up the board' : state.practice ? 'Ready to play' : 'Invite your table');
    const description = element('p', '', state.starting ? 'JSettlers is seating opponents.'
      : state.practice ? 'The remaining seats are filled by bots.' : 'Share this room code. Bots fill any empty seats.');
    const code = !state.practice && !state.starting ? element('p', 'room-code', state.room) : null;
    const actions = element('div', 'lobby-actions');
    if (!state.practice && !state.starting) actions.append(button('Copy invite link', 'secondary', shareRoom));
    if (state.host && !state.starting) actions.append(button('Start game', 'primary', () => act('start')));
    return group(title, description, code, actions);
  });
}

function turnPrompt() {
  const active = player(state.turn);
  if (placement && state.phase === 'play') return ['Place your ' + placement, 'Choose a highlighted spot on the board.'];
  switch (state.phase) {
    case 'lobby': return ['Waiting to start', ''];
    case 'initial-settlement': return ['Place a settlement', 'Choose an intersection beside the resources you want to collect.'];
    case 'initial-road': return ['Place a road', 'Pick a highlighted edge connected to your settlement.'];
    case 'roll': return ['Your turn', 'Roll to see which tiles produce resources.'];
    case 'play': return ['Your turn', 'Build, trade, or end your turn.'];
    case 'free-road': return ['Place a free road', 'Choose a highlighted edge on the board.'];
    case 'place-road': case 'place-city': case 'place-settlement':
      return ['Place your ' + FORCED_PLACEMENT[state.phase], 'Choose a highlighted spot.'];
    case 'robber': return ['Move the robber', 'Choose a different land tile to block its production.'];
    case 'steal': return ['Choose a player to rob', 'Pick an eligible player next to the robber.'];
    case 'discard': return ['Discard ' + state.discard + ' cards', 'A seven was rolled while you held more than seven cards.'];
    case 'plenty': return ['Choose two resources', 'Year of Plenty adds both to your hand.'];
    case 'monopoly': return ['Choose a resource', 'Each opponent gives you their cards of that type.'];
    case 'over': {
      const winner = player(state.winner);
      return [winner ? winner.seat === state.seat ? 'You won!' : winner.name + ' wins!' : 'Game over',
        winner ? winner.points + ' victory points' : ''];
    }
    default: return [active ? active.name + '’s turn' : 'Waiting for the other players', ''];
  }
}

function renderTurn() {
  const [title, description] = turnPrompt();
  rebuild('turn-prompt', [title, description], () => group(
    element('strong', '', title), description && element('span', '', description)));
  const current = player(state.turn);
  $('turn-prompt').style.setProperty('--turn-color', current ? SEAT_COLORS[current.seat] : '#7a896a');
  const key = [state.phase, placement, state.victims, state.players.map(p => p.name)];
  rebuild('turn-actions', key, () => {
    if (placement) return button('Cancel', 'secondary', () => { placement = null; render(); });
    switch (state.phase) {
      case 'roll': return button('Roll dice', 'primary', () => act('roll'));
      case 'play': return button('End turn', 'primary', () => act('end'));
      case 'free-road':
        return button('Cancel road', 'secondary', () => act('cancel', { type: 'road' }));
      case 'place-road': case 'place-city': case 'place-settlement':
        return button('Cancel build', 'secondary', () => act('cancel', { type: FORCED_PLACEMENT[state.phase] }));
      case 'steal':
        return group(...state.players.filter(player => state.victims?.[player.seat]).map(player =>
          button(player.name, 'primary', () => act('steal', { seat: player.seat }))));
      case 'plenty': case 'monopoly': case 'discard':
        return button('Select cards', 'primary', () => openDialog(state.phase));
      case 'over': return button('Back to lobby', 'primary', () => act('leave'));
      default: return group();
    }
  });
  const next = state.seat + ':' + state.phase + ':' + state.turn + ':' + state.round;
  const active = state.turn === state.seat && state.phase !== 'lobby';
  if (next !== phaseTransition && active) {
    document.querySelector('.turn-strip').animate([{ opacity: .7 }, { opacity: 1 }], 370);
  }
  phaseTransition = next;
}

function resource(index, count, compact = false) {
  const chip = element('div', 'resource-card' + (compact ? ' compact' : ''));
  chip.style.setProperty('--resource', RESOURCE_COLORS[index]);
  chip.classList.toggle('empty', count === 0);
  chip.title = RESOURCE[index] + ': ' + count;
  chip.append(icon(index, '#f1dfb3', compact ? 19 : 25),
    element('span', 'resource-name', RESOURCE[index]), element('strong', 'resource-number', String(count)));
  return chip;
}

function canAddFromHand(index) {
  if (state.phase !== 'play' && dialog !== 'trade') return false;
  if (dialog !== 'trade') return state.hand[index] > 0;
  if (draft.mode === 'bank') return state.hand[index] >= state.rates[index];
  return !draft.get[index] && state.hand[index] > draft.give[index];
}

function addFromHand(index) {
  if (!canAddFromHand(index)) return;
  if (dialog !== 'trade') openDialog('trade', null, false);
  if (draft.mode === 'bank') {
    draft.bankGive = index;
    if (draft.bankGet === index) draft.bankGet = -1;
  } else {
    draft.give[index]++;
  }
  renderOffers(true);
}

function renderHand() {
  const selection = dialog === 'trade' ? [draft.mode, draft.give, draft.get] : null;
  rebuild('hand', [state.hand, state.cards, state.phase, selection], () => {
    const cards = state.hand.map((count, index) => {
      const choose = focusKey(button('', 'hand-card-button', () => addFromHand(index)), 'hand-' + index);
      const active = canAddFromHand(index);
      choose.setAttribute('aria-disabled', String(!active));
      choose.tabIndex = active ? 0 : -1;
      const label = RESOURCE[index] + ': ' + count + ' in hand';
      const adding = dialog === 'trade' && draft.mode === 'bank' ? 'Use for bank trade' : 'Add one to trade';
      choose.setAttribute('aria-label', active ? label + '. ' + adding : label);
      choose.title = active ? adding : label;
      choose.append(resource(index, count));
      return choose;
    });
    if (state.cards.length) {
      const n = state.cards.reduce((total, card) => total + card.total, 0);
      const development = button('', 'development-card', () => openDialog('development'));
      development.setAttribute('aria-label', n + ' development cards');
      development.append(icon('dev', '#e1cbe4', 24), element('span', '', 'Dev cards'), element('strong', '', String(n)));
      cards.push(development);
    }
    return group(...cards);
  });
  const available = [state.phase === 'play' || state.offers.length > 0, ...Object.keys(COSTS).map(type =>
    type === 'dev' ? state.canBuy : state.phase === 'play' && state.targets[type]?.length > 0)];
  rebuild('build', [available, placement, state.hand, state.supply], () => {
    const choices = ['trade', ...Object.keys(COSTS)];
    return group(...choices.map((type, i) => {
      const activation = event => {
        if (type === 'trade') {
          if (dialog === 'trade') return closeDialog();
          if (state.offers.length && $('trades').hidden) {
            hiddenOfferKey = '';
            return renderOffers();
          }
          if (state.phase === 'play') return openDialog('trade');
          hiddenOfferKey = hiddenOfferKey ? '' : offerKey();
          return renderOffers();
        }
        if (type === 'dev') return act('buy');
        placement = placement === type ? null : type;
        render();
        if (placement && event.detail === 0) $('board-targets').querySelector('button')?.focus();
      };
      const node = focusKey(button('', 'build-action', activation, !available[i]), type);
      node.append(icon(type, '#34584b', 27), element('span', '', LABELS[type]));
      if (type === 'trade') node.setAttribute('aria-expanded', String(!$('trades').hidden));
      if (type === 'dev') node.setAttribute('aria-label', 'Buy development card');
      if (['road', 'settlement', 'city'].includes(type)) node.setAttribute('aria-pressed', String(placement === type));
      if (COSTS[type]) node.title = LABELS[type] + ' costs ' + textResources(COSTS[type]);
      if (type !== 'trade' && type !== 'dev')
        node.append(element('small', 'piece-count', String(state.supply[i - 1])));
      return node;
    }));
  });
}

function stat(type, name, count, awarded = false) {
  const box = element('span', 'player-stat' + (awarded ? ' awarded' : ''));
  box.setAttribute('aria-label', name + ': ' + count);
  box.title = name + ': ' + count;
  box.append(icon(type, '#5a705f', 16), element('span', '', String(count)));
  return box;
}

function renderPlayers() {
  rebuild('players', [state.players, state.turn, state.seat], () => {
    return group(...state.players.map(p => {
      const row = element('article', 'player' + (p.seat === state.turn ? ' active-player' : ''));
      row.style.setProperty('--seat', SEAT_COLORS[p.seat]);
      const avatar = element('span', 'avatar', p.name.charAt(0).toLocaleUpperCase());
      avatar.setAttribute('aria-hidden', 'true');
      const name = element('div', 'player-name');
      name.append(element('strong', '', p.name), element('small', '', p.seat === state.seat ? 'You' : p.bot ? 'Bot' : 'Player'));
      const score = stat('point', 'Victory points', p.points);
      score.classList.add('score');
      const stats = element('div', 'player-stats');
      stats.append(stat('cards', 'Resources', p.cards), stat('dev', 'Development cards', p.development),
        stat('road', p.longest ? 'Longest Road holder, length' : 'Longest road length', p.roads, p.longest),
        stat('army', p.army ? 'Largest Army holder, knights' : 'Knights played', p.knights, p.army));
      row.append(avatar, name, score, stats);
      return row;
    }));
  });
  rebuild('deck', state.phase === 'lobby' ? null : state.deck, () => state.phase === 'lobby' ? group()
    : group(icon('bank', '#5d6b4d', 18), element('span', '', 'Development deck'), element('strong', '', String(state.deck))));
}

function renderFeed() {
  const entries = state.activity.filter(event => feedMode === 'chat' ? event.kind === 'chat'
    : event.kind !== 'chat' && !/^(Fetching a robot player|Randomly picking|It's .* turn to build)/.test(event.text));
  const feed = $('activity-feed');
  const stickToBottom = feed.scrollHeight - feed.scrollTop - feed.clientHeight < 35;
  rebuild('activity-feed', [feedMode, entries], () => {
    if (!entries.length) return element('li', 'feed-empty', feedMode === 'chat' ? 'No chat messages yet.' : 'Game activity will appear here.');
    return group(...entries.map(event => {
      const row = element('li', 'feed-entry ' + event.kind);
      if (event.kind === 'dice') row.append(element('span', 'mini-die'));
      if (event.who) row.append(element('strong', '', event.who + (event.kind === 'chat' ? ': ' : ' ')));
      row.append(document.createTextNode(event.text));
      return row;
    }));
  });
  if (stickToBottom) feed.scrollTop = feed.scrollHeight;
  $('activity-tab').setAttribute('aria-pressed', String(feedMode === 'activity'));
  $('chat-tab').setAttribute('aria-pressed', String(feedMode === 'chat'));
  $('chat-form').hidden = feedMode !== 'chat';
}

function textResources(values) {
  return values.map((value, type) => value ? value + ' ' + RESOURCE[type].toLowerCase() : '').filter(Boolean).join(', ');
}

function offerCards(label, values) {
  const row = element('div', 'offer-row');
  row.append(element('span', '', label));
  for (const [index, count] of values.entries()) {
    if (count) row.append(resource(index, count, true));
  }
  return row;
}

function offerKey() {
  return state.offers.map(offer => [offer.from, offer.id, offer.accepted, ...offer.choices.map(reply => reply.id)].join(':')).join(',');
}

function renderOffers(force = false) {
  const box = $('trades');
  const composing = dialog === 'trade';
  const showingOffers = state.offers.length > 0 && offerKey() !== hiddenOfferKey;
  box.hidden = !composing && !showingOffers;
  renderHand();
  $('build').querySelector('[data-focus="trade"]')?.setAttribute('aria-expanded', String(!box.hidden));
  if (box.hidden) {
    memo.delete('trades');
    return;
  }
  if (force) memo.delete('trades');
  const draftKey = composing ? [draft, state.hand, state.rates] : null;
  rebuild('trades', [composing, draftKey, state.offers, state.players.map(p => p.name), selectedOffer], () => {
    const heading = element('div', 'trade-heading');
    const hide = button('Close', 'inline-close', () => {
      if (composing) closeDialog();
      else {
        hiddenOfferKey = offerKey();
        renderOffers();
      }
    });
    if (composing) {
      return tradeDialog(heading, hide);
    }
    const offer = state.offers.find(offer => offer.from === selectedOffer) || state.offers[0];
    const own = offer.from === state.seat;
    const title = own ? 'Your offer' : (player(offer.from)?.name ?? 'Player') + ' offers a trade';
    heading.append(element('strong', '', title), hide);
    const notice = element('div', 'trade-notice');
    const responding = { from: offer.from, id: offer.id };
    const actions = element('div', 'offer-actions');
    notice.append(offerCards('You give', own ? offer.give : offer.get),
      offerCards('You get', own ? offer.get : offer.give));
    if (own) {
      for (const choice of offer.choices) {
        const name = player(choice.seat)?.name ?? 'player';
        actions.append(focusKey(button('Confirm with ' + name, 'primary', () => act('confirm', { id: choice.id })), 'confirm-' + choice.id));
      }
      const replies = state.players.filter(p => offer.to[p.seat]).map(p =>
        p.name + ' · ' + (offer.choices.some(choice => choice.seat === p.seat) ? 'Accepted'
          : offer.declines[p.seat] ? 'Declined' : 'Waiting'));
      notice.append(element('p', 'offer-status', replies.join('  /  ')));
      actions.append(button('Withdraw', 'secondary', () => act('withdraw')));
    } else if (offer.accepted) {
      notice.append(element('p', 'offer-status', 'Waiting for the proposer to confirm.'));
      actions.append(button('Cancel acceptance', 'secondary', () => act('reject', responding)));
    } else {
      if (offer.declined) notice.append(element('p', 'offer-status', 'You declined this offer.'));
      else if (!offer.affordable) notice.append(element('p', 'offer-status', 'You don’t have the cards to accept.'));
      actions.append(focusKey(button(offer.requiresConfirmation ? 'Accept offer' : 'Accept trade', 'primary',
        () => act('accept', responding), !offer.affordable), 'accept-' + offer.from));
      if (!offer.declined) {
        const label = state.offers.filter(o => o.from !== state.seat).length > 1 ? 'Decline all' : 'Decline';
        actions.append(button(label, 'secondary', () => act('reject', responding)));
      }
      if (offer.from === state.turn) actions.append(button('Counter', 'secondary', () => openDialog('trade', offer)));
    }
    notice.append(actions);
    const tabs = element('div', 'offer-tabs');
    if (state.offers.length > 1) {
      for (const available of state.offers) {
        const label = available.from === state.seat ? 'Your offer' : player(available.from)?.name ?? 'Player';
        const tab = focusKey(button(label, 'secondary', () => {
          selectedOffer = available.from;
          renderOffers();
        }), 'offer-' + available.from);
        tab.setAttribute('aria-pressed', String(offer === available));
        tabs.append(tab);
      }
    }
    return group(heading, tabs, notice);
  });
}

function openDialog(type, offer, moveFocus = true) {
  dialog = type;
  draft = {};
  if (type === 'trade') {
    draft.mode = 'players';
    draft.give = offer ? offer.get.map((count, i) => Math.min(count, state.hand[i])) : blanks();
    draft.get = offer ? offer.give.slice() : blanks();
    draft.to = offer ? 1 << offer.from : state.players.filter(p => p.seat !== state.seat)
      .reduce((mask, p) => mask | (1 << p.seat), 0);
    draft.canBank = state?.phase === 'play';
    draft.bankGive = -1;
    draft.bankGet = -1;
  } else if (type === 'discard' || type === 'plenty') {
    draft.counts = blanks();
  }
  if (type === 'trade') {
    renderOffers(true);
    if (moveFocus) $('trades').querySelector('button')?.focus({ preventScroll: true });
    return;
  }
  renderDialog();
  if (!$('sheet').open) $('sheet').showModal();
}

function closeDialog() {
  const wasTrade = dialog === 'trade';
  dialog = null;
  if (wasTrade && state) renderOffers(true);
  if ($('sheet').open) $('sheet').close();
}

function renderDialog(restoreFocus) {
  if (dialog === 'trade') return renderOffers(true);
  const titles = { development: 'Development cards', costs: 'Build costs', help: 'How to play',
    discard: 'Discard resources', plenty: 'Year of Plenty', monopoly: 'Monopoly', leave: 'Leave this game?' };
  setText('sheet-title', titles[dialog]);
  const content = $('sheet-content');
  const focus = restoreFocus ? document.activeElement?.dataset.focus : null;
  switch (dialog) {
    case 'discard': case 'plenty': content.replaceChildren(resourceDialog(dialog)); break;
    case 'monopoly': content.replaceChildren(monopolyDialog()); break;
    case 'development': content.replaceChildren(developmentDialog()); break;
    case 'costs': content.replaceChildren(costDialog()); break;
    case 'help': content.replaceChildren(helpDialog()); break;
    case 'leave':
      content.replaceChildren(element('p', '', 'Your seat will be released. If you’re playing against bots, this game ends.'),
        button('Leave game', 'primary', async () => { if (await act('leave')) closeDialog(); }));
      break;
  }
  if (focus) [...content.querySelectorAll('[data-focus]')].find(node => node.dataset.focus === focus)?.focus();
}

function tradeDialog(heading, hide) {
  const tabs = element('div', 'trade-tabs trade-mode');
  for (const [mode, title] of [['players', 'Players'], ['bank', 'Bank & ports']]) {
    const active = draft.mode === mode;
    const tab = focusKey(button(title, 'secondary', () => { draft.mode = mode; renderDialog(true); }, !draft.canBank && mode === 'bank'), mode);
    tab.setAttribute('aria-pressed', String(active));
    tabs.append(tab);
  }
  heading.append(tabs);
  if (state.offers.length) heading.append(button('Offers', 'inline-close', () => {
    hiddenOfferKey = '';
    closeDialog();
  }));
  heading.append(hide);
  if (draft.mode === 'bank') return group(heading, bankDialog());

  const give = tradePicker('You give', draft.give, state.hand.map((count, i) => draft.get[i] ? 0 : count), 'give');
  const get = tradePicker('You get', draft.get, state.hand.map((_, i) => draft.give[i] ? 0 : 20), 'get');
  const partners = element('div', 'partners');
  const eligible = state.players.filter(p => p.seat !== state.seat && (state.turn === state.seat || p.seat === state.turn));
  const selected = eligible.filter(p => draft.to & (1 << p.seat));
  const recipient = selected.length === 1 ? selected[0].name : selected.length === eligible.length ? 'All players' : selected.length + ' players';
  const options = element('details', 'trade-recipients');
  options.open = draft.showRecipients || false;
  options.addEventListener('toggle', () => { if (options.isConnected) draft.showRecipients = options.open; });
  options.append(element('summary', '', 'To ' + recipient), partners);
  for (const p of eligible) {
    const label = element('label', 'partner');
    const pick = document.createElement('input');
    pick.type = 'checkbox';
    pick.checked = Boolean(draft.to & (1 << p.seat));
    pick.dataset.focus = 'partner-' + p.seat;
    pick.addEventListener('change', () => { draft.to ^= 1 << p.seat; renderDialog(true); });
    label.append(pick, document.createTextNode(p.name));
    partners.append(label);
  }
  const ready = sum(draft.give) > 0 && sum(draft.get) > 0 && draft.to;
  const create = button('Make offer', 'primary trade-confirm', async () => {
    if (await act('offer', { give: draft.give.join(','), get: draft.get.join(','), to: draft.to }))
      closeDialog();
  }, !ready);
  return group(heading, give, get, options, create);
}

function tradePicker(title, counts, limits, key) {
  const row = element('fieldset', 'trade-picker');
  row.append(element('legend', '', title));
  const cards = element('div', 'trade-cards');
  for (const [index, label] of RESOURCE.entries()) {
    const item = element('div', 'trade-card-control');
    const select = focusKey(button('', 'trade-card-pick', () => {
      counts[index]++;
      renderOffers(true);
    }, counts[index] >= limits[index]), key + '-' + index);
    select.setAttribute('aria-label', 'Add ' + label + ' · ' + title);
    select.append(resource(index, counts[index], true));
    item.append(select);
    if (counts[index]) {
      const remove = focusKey(button('−', 'trade-less', () => {
        counts[index]--;
        renderOffers(true);
      }), key + '-less-' + index);
      remove.setAttribute('aria-label', 'Remove ' + label + ' · ' + title);
      item.append(remove);
    }
    cards.append(item);
  }
  row.append(cards);
  return row;
}

function picker(title, counts, limits, prefix, totalLimit = Infinity) {
  const field = element('fieldset', 'card-picker');
  field.append(element('legend', '', title));
  const grid = element('div', 'picker-grid');
  for (const [index, label] of RESOURCE.entries()) {
    const item = element('div', 'picker-item');
    const card = resource(index, counts[index], true);
    const remove = focusKey(button('−', 'step', () => { counts[index]--; renderDialog(true); }, !counts[index]), prefix + '-less-' + index);
    const add = focusKey(button('+', 'step', () => { counts[index]++; renderDialog(true); },
      counts[index] >= limits[index] || sum(counts) >= totalLimit), prefix + '-more-' + index);
    remove.setAttribute('aria-label', 'Remove ' + label + ' · ' + title);
    add.setAttribute('aria-label', 'Add ' + label + ' · ' + title);
    item.append(card, group(remove, add));
    grid.append(item);
  }
  field.append(grid);
  return field;
}

function bankDialog() {
  const gives = element('fieldset', 'single-picker');
  const gets = element('fieldset', 'single-picker');
  gives.append(element('legend', '', 'You give'));
  gets.append(element('legend', '', 'You receive'));
  const giveGrid = element('div', 'picker-grid'), getGrid = element('div', 'picker-grid');
  for (const [index, label] of RESOURCE.entries()) {
    const give = focusKey(button('', 'bank-option', () => {
      draft.bankGive = index;
      if (draft.bankGet === index) draft.bankGet = -1;
      renderDialog(true);
    }, state.hand[index] < state.rates[index]), 'bank-give-' + index);
    give.append(icon(index), element('span', '', label), element('strong', '', state.rates[index] + ':1'));
    give.setAttribute('aria-pressed', String(draft.bankGive === index));
    giveGrid.append(give);
    const get = focusKey(button('', 'bank-option', () => {
      draft.bankGet = index;
      renderDialog(true);
    }, draft.bankGive === index), 'bank-get-' + index);
    get.append(icon(index), element('span', '', label));
    get.setAttribute('aria-pressed', String(draft.bankGet === index));
    getGrid.append(get);
  }
  gives.append(giveGrid);
  gets.append(getGrid);
  const ready = draft.bankGive >= 0 && draft.bankGet >= 0;
  const confirm = button('Trade with bank', 'primary trade-confirm', async () => {
    const give = blanks(), get = blanks();
    give[draft.bankGive] = state.rates[draft.bankGive];
    get[draft.bankGet] = 1;
    if (await act('bank', { give: give.join(','), get: get.join(',') })) closeDialog();
  }, !ready);
  return group(gives, gets, confirm);
}

function resourceDialog(type) {
  const discarding = type === 'discard';
  const count = discarding ? state.discard : 2;
  const limits = discarding ? state.hand : RESOURCE.map(() => 2);
  const field = picker(discarding ? 'Cards to discard' : 'Cards to receive', draft.counts, limits, type, count);
  const submit = button(discarding ? 'Discard cards' : 'Take resources', 'primary', async () => {
    if (await act(type, { [discarding ? 'give' : 'get']: draft.counts.join(',') })) closeDialog();
  }, sum(draft.counts) !== count);
  return group(field, element('p', 'dialog-hint', sum(draft.counts) + ' of ' + count + ' selected'), submit);
}

function monopolyDialog() {
  const grid = element('div', 'picker-grid');
  for (const [index, label] of RESOURCE.entries()) {
    const pick = button('', 'bank-option', async () => {
      if (await act('monopoly', { type: index })) closeDialog();
    });
    pick.append(icon(index), element('span', '', label));
    grid.append(pick);
  }
  return group(element('p', '', 'Choose the resource to take from every other player.'), grid);
}

function developmentDialog() {
  const list = element('div', 'dev-list');
  for (const card of state.cards) {
    const row = element('div', 'dev-row');
    row.append(icon('dev'), element('strong', '', DEV_NAMES[card.type] ?? 'Victory Point'),
      element('span', '', String(card.total)));
    if (DEV_NAMES[card.type]) row.append(button('Play', 'secondary', async () => {
      if (await act('card', { type: card.type })) closeDialog();
    }, !card.play));
    list.append(row);
  }
  return group(list, element('p', 'dialog-hint', 'Most development cards can be played from your next turn. Victory Point cards score automatically.'));
}

function costDialog() {
  const list = element('div', 'cost-list');
  for (const type of Object.keys(COSTS)) {
    const heading = element('span', 'cost-name');
    heading.append(icon(type), document.createTextNode(type === 'dev' ? 'Development card' : LABELS[type]));
    const cards = offerCards('', COSTS[type]);
    const row = element('div', 'cost-row');
    row.append(heading, cards);
    list.append(row);
  }
  return list;
}

function helpDialog() {
  const list = element('ol', 'how-to');
  for (const line of [
    'Place two settlements and their roads during setup. Intersections next to more numbers can collect more resources.',
    'Roll the dice on your turn. Settlements next to a matching tile collect one resource and cities collect two.',
    'Trade with players or the bank, then spend resources to build. The board highlights the places you can use.',
    'Settlements, cities, Victory Point cards, Longest Road, and Largest Army score points. Reach 10 on your turn to win.',
  ]) list.append(element('li', '', line));
  return list;
}

$('entry-form').addEventListener('submit', enter);
$('show-join').addEventListener('click', () => {
  $('join-form').hidden = !$('join-form').hidden;
  $('show-join').setAttribute('aria-expanded', String(!$('join-form').hidden));
  if (!$('join-form').hidden) $('room-code').focus();
});
$('help').addEventListener('click', () => openDialog('help'));
$('costs').addEventListener('click', () => openDialog('costs'));
$('leave').addEventListener('click', () => openDialog('leave'));
$('close-sheet').addEventListener('click', closeDialog);
$('sheet').addEventListener('close', () => { if (!$('sheet').open) dialog = null; });
$('sheet').setAttribute('aria-labelledby', 'sheet-title');
$('activity-tab').addEventListener('click', () => { feedMode = 'activity'; renderFeed(); });
$('chat-tab').addEventListener('click', () => { feedMode = 'chat'; renderFeed(); });
$('chat-form').addEventListener('submit', async event => {
  event.preventDefault();
  const text = $('chat-input').value.trim();
  if (text && await act('chat', { text })) $('chat-input').value = '';
});
document.addEventListener('keydown', event => {
  if (!state || event.key !== 'Escape' || $('sheet').open || event.target.matches('input, textarea')) return;
  if (dialog === 'trade') closeDialog();
  else if (placement) { placement = null; render(); }
});
$('player-name').value = localStorage.getItem('jsettlersName') || 'Player';
const linkCode = new URLSearchParams(window.location.hash.slice(1)).get('room');
if (linkCode) {
  $('room-code').value = linkCode;
  $('join-form').hidden = false;
  $('show-join').setAttribute('aria-expanded', 'true');
}
request('/api/info', undefined, null).then(info => {
  preview = new Island(info.board);
  preview.paint($('preview'));
  setText('bot-label', info.bots);
  $('bot-label').hidden = false;
  if (state) renderBoard();
}).catch(() => { setText('entry-error', 'Start the JSettlers server to play.'); });
poll();
