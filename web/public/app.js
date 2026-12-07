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
let followedMarket = null;
let tabletopOperation = null;
let refreshRequest = 0;
let appliedRefresh = 0;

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
    if (next && !next.disabled) next.focus({ preventScroll: true });
    else if (id === 'tabletop-market' || id === 'trade-composer') target.querySelector('h2')?.focus({ preventScroll: true });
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
  followedMarket = null;
  tabletopOperation = null;
  setText('tabletop-announcement', '');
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
  if (!token || pending || (action === 'end' && endTurnBlocked())) return false;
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
  const version = ++refreshRequest;
  const result = await request('/api/state', undefined, currentToken);
  if (currentToken !== token || version < appliedRefresh) return;
  appliedRefresh = version;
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
  const previous = state;
  const phaseChanged = state?.phase !== next.phase || state?.turn !== next.turn;
  if (phaseChanged) {
    placement = null;
    if (['discard', 'plenty', 'monopoly', 'steal', 'trade'].includes(dialog)) closeDialog();
  }
  const key = JSON.stringify(next.board);
  if (next.board && key !== geometryKey) {
    island = new Island(next.board);
    geometryKey = key;
  }
  state = next;
  if (state.tabletop) {
    if (ownsTabletopMarket()) placement = null;
    updateTabletopOperation();
    if (dialog === 'trade' && !(draft.generation ? state.market?.id === draft.generation && state.market.canRespond
        : state.phase === 'play' && !state.market)) closeDialog();
    if (dialog === 'plenty' && !phaseChanged && JSON.stringify(previous?.bank) !== JSON.stringify(state.bank)) {
      const limits = state.bank ?? blanks();
      draft.counts = draft.counts.map((count, i) => Math.min(count, limits[i]));
      renderDialog(true);
    }
  }
  if (previous) {
    const lastSeen = previous.activity.at(-1)?.id ?? 0;
    const receipt = state.activity.findLast(event => event.kind === 'robbery' && event.involved && event.id > lastSeen);
    if (receipt) notify([receipt.who, receipt.text].filter(Boolean).join(' '));
  }
  if (state.errorId > lastError) {
    lastError = state.errorId;
    notify(state.error);
  }
  if (phaseChanged && ['discard', 'plenty', 'monopoly'].includes(state.phase)) openDialog(state.phase);
  if (state.phase === 'steal' && state.victims?.some(Boolean)) {
    if (phaseChanged || !previous?.victims?.some(Boolean)) openDialog('steal');
    else if (dialog === 'steal' && JSON.stringify(previous.victims) !== JSON.stringify(state.victims)) renderDialog(true);
  }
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
  $('tabletop-label').hidden = !state.tabletop;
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
    case 'play':
      if (dialog === 'trade') return ['Your turn', 'Send or close your trade draft.'];
      if (endTurnBlocked()) return ['Your offer', 'Finish the trade or withdraw to continue your turn.'];
      return ['Your turn', 'Build, trade, or end your turn.'];
    case 'free-road': return ['Place a free road', 'Choose a highlighted edge on the board.'];
    case 'place-road': case 'place-city': case 'place-settlement':
      return ['Place your ' + FORCED_PLACEMENT[state.phase], 'Choose a highlighted spot.'];
    case 'robber': return ['Move the robber', 'Pick a land tile. If several opponents there have cards, you choose whom to rob.'];
    case 'steal': return ['Choose a player to rob', 'Take one random resource from an opponent beside this tile.'];
    case 'discard': return ['Discard ' + state.discard + ' cards', 'A seven was rolled while you held more than seven cards.'];
    case 'plenty': return state.tabletop
      ? [state.plentyCount === 1 ? 'Choose one resource' : state.plentyCount === 2 ? 'Choose two resources' : 'Year of Plenty',
        state.bank ? 'Take the available cards from the bank.' : 'Waiting for bank totals.']
      : ['Choose two resources', 'Year of Plenty adds both to your hand.'];
    case 'monopoly': return ['Choose a resource', 'Each opponent gives you their cards of that type.'];
    case 'over': {
      const winner = player(state.winner);
      return [winner ? winner.seat === state.seat ? 'You won!' : winner.name + ' wins!' : 'Game over',
        winner ? winner.points + ' victory points' : ''];
    }
    default: return [active ? active.name + '’s turn' : 'Waiting for the other players', ''];
  }
}

function endTurnBlocked() {
  const ownOffer = state.tabletop ? ownsTabletopMarket() : state.offers.some(offer => offer.from === state.seat);
  return dialog === 'trade' || ownOffer || !!tabletopOperation;
}

function renderTurn() {
  const [title, description] = turnPrompt();
  rebuild('turn-prompt', [title, description], () => group(
    element('strong', '', title), description && element('span', '', description)));
  const current = player(state.turn);
  $('turn-prompt').style.setProperty('--turn-color', current ? SEAT_COLORS[current.seat] : '#7a896a');
  const key = [state.phase, placement, state.victims, state.players.map(p => p.name), endTurnBlocked()];
  rebuild('turn-actions', key, () => {
    if (placement) return button('Cancel', 'secondary', () => { placement = null; render(); });
    switch (state.phase) {
      case 'roll': return button('Roll dice', 'primary', () => act('roll'));
      case 'play': return button('End turn', 'secondary end-turn', () => act('end'), endTurnBlocked());
      case 'free-road':
        return button('Cancel road', 'secondary', () => act('cancel', { type: 'road' }));
      case 'place-road': case 'place-city': case 'place-settlement':
        return button('Cancel build', 'secondary', () => act('cancel', { type: FORCED_PLACEMENT[state.phase] }));
      case 'steal':
        return button('Choose player', 'primary', () => openDialog('steal'), !state.victims?.some(Boolean));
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
  if (state.tabletop && (tabletopOperation || (state.market && (dialog !== 'trade' || !draft.generation))
      || (dialog === 'trade' && draft.mode === 'bank'))) return false;
  if (state.phase !== 'play' && dialog !== 'trade') return false;
  if (dialog !== 'trade') return state.hand[index] > 0;
  return !draft.get[index] && state.hand[index] > draft.give[index];
}

function addFromHand(index) {
  if (!canAddFromHand(index)) return;
  if (dialog !== 'trade') openDialog('trade', null, false);
  draft.give[index]++;
  renderOffers(true);
}

function renderHand() {
  const selection = dialog === 'trade' ? [draft.give, draft.get] : null;
  rebuild('hand', [state.hand, state.cards, state.phase, selection, state.tabletop && [state.market?.id, draft?.mode, !!tabletopOperation]], () => {
    const cards = state.hand.map((count, index) => {
      const choose = focusKey(button('', 'hand-card-button', () => addFromHand(index)), 'hand-' + index);
      const active = canAddFromHand(index);
      choose.setAttribute('aria-disabled', String(!active));
      choose.tabIndex = active ? 0 : -1;
      const label = RESOURCE[index] + ': ' + count + ' in hand';
      const adding = 'Add one to trade';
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
  const locked = ownsTabletopMarket() || !!tabletopOperation;
  const choices = Object.keys(COSTS);
  const available = choices.map(type =>
    !locked && (type === 'dev' ? state.canBuy : state.phase === 'play' && state.targets[type]?.length > 0));
  rebuild('build', [available, placement, state.hand, state.supply, state.tabletop], () => {
    return group(...choices.map((type, i) => {
      const activation = event => {
        if (type === 'dev') return act('buy');
        placement = placement === type ? null : type;
        render();
        if (placement && event.detail === 0) $('board-targets').querySelector('button')?.focus();
      };
      const node = focusKey(button('', 'build-action', activation, !available[i]), type);
      node.append(icon(type, '#34584b', 27), element('span', '', LABELS[type]));
      if (type === 'dev') node.setAttribute('aria-label', 'Buy development card');
      if (['road', 'settlement', 'city'].includes(type)) node.setAttribute('aria-pressed', String(placement === type));
      if (COSTS[type]) node.title = LABELS[type] + ' costs ' + textResources(COSTS[type]);
      if (type !== 'dev')
        node.append(element('small', 'piece-count', String(state.supply[i])));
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
  const bank = $('tabletop-bank');
  bank.hidden = !state.tabletop || state.phase === 'lobby';
  if (!bank.hidden) rebuild('tabletop-bank', state.bank, () => {
    const stock = element('div', 'stock-counts');
    if (state.bank) state.bank.forEach((count, index) => stock.append(tabletopResource(index, count)));
    return group(element('h2', '', 'Resource bank'),
      state.bank ? stock : element('p', 'offer-status', 'Waiting for bank totals.'));
  });
}

function renderDiceStats() {
  $('dice-stats').hidden = feedMode !== 'dice';
  $('activity-feed').hidden = feedMode === 'dice';
  $('dice-tab').setAttribute('aria-pressed', String(feedMode === 'dice'));
  if (feedMode !== 'dice') return;
  const counts = state.rollCounts ?? state.activity.reduce((totals, event) => {
    if (event.kind === 'dice') totals[Number(event.text.slice(7))]++;
    return totals;
  }, Array(13).fill(0));
  rebuild('dice-stats', counts, () => {
    const chart = element('figure', 'dice-histogram');
    const rolls = sum(counts);
    chart.append(element('figcaption', '', rolls + (rolls === 1 ? ' roll' : ' rolls')
      + (state.rollCounts ? '' : ' in recent activity')));
    const bars = element('ol', 'dice-bars');
    bars.setAttribute('aria-label', 'Roll frequency by dice total');
    const peak = Math.max(1, ...counts.slice(2, 13));
    for (let total = 2; total <= 12; total++) {
      const count = counts[total];
      const column = element('li', 'dice-column' + (total === 7 ? ' dice-seven' : ''));
      column.setAttribute('aria-label', total + ': ' + count + (count === 1 ? ' roll' : ' rolls'));
      const plot = element('div', 'dice-plot');
      plot.setAttribute('aria-hidden', 'true');
      const bar = element('span', 'dice-bar');
      bar.style.setProperty('--frequency', (100 * count / peak) + '%');
      if (count) bar.append(element('span', 'dice-count', String(count)));
      plot.append(bar);
      const label = element('span', 'dice-total', String(total));
      label.setAttribute('aria-hidden', 'true');
      column.append(plot, label);
      bars.append(column);
    }
    chart.append(bars);
    return chart;
  });
}

function renderFeed() {
  renderDiceStats();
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

function ownsTabletopMarket() {
  return !!(state.tabletop && state.market && state.market.from === state.seat);
}

function canPay(price) {
  return price.every((count, i) => state.hand[i] >= count);
}

function updateTabletopOperation() {
  const operation = tabletopOperation;
  if (!operation) return;
  const { action, generation, errorId, turn, lastId, wallet } = operation;
  const offer = state.market;
  const closed = state.lastMarket;
  const rejected = state.errorId > errorId;
  let observed = false;
  switch (action) {
    case 'offer':
      observed = ownsTabletopMarket() || (closed?.from === state.seat && closed.id !== lastId);
      if (observed && !offer) followedMarket = { id: closed.id };
      break;
    case 'accept': case 'reject': case 'counter':
      observed = offer?.id === generation && offer.replies.some(reply => reply.seat === state.seat && reply.kind !== 'pending');
      observed ||= closed?.id === generation || offer?.id !== generation;
      break;
    case 'confirm': case 'withdraw':
      observed = closed?.id === generation || offer?.id !== generation;
      break;
    case 'bank':
      observed = wallet.every((count, i) => state.hand[i] === count);
      break;
    case 'plenty':
      observed = state.phase !== 'plenty';
      break;
  }
  if (rejected || observed || state.turn !== turn || state.phase === 'over') tabletopOperation = null;
  if (observed && !rejected && dialog === 'trade' && ['offer', 'counter', 'bank'].includes(action)) closeDialog();
}

async function submitTabletop(action, data) {
  if (pending || tabletopOperation) return;
  const operation = {
    action, generation: data.generation, turn: state.turn, errorId: state.errorId,
    lastId: state.lastMarket?.id, sent: false,
  };
  if (action === 'bank') {
    const give = data.give.split(',').map(Number), get = data.get.split(',').map(Number);
    operation.wallet = state.hand.map((count, i) => count - give[i] + get[i]);
  }
  tabletopOperation = operation;
  render();
  if (dialog === 'plenty') renderDialog(true);
  const accepted = await act(action, data);
  if (tabletopOperation !== operation) return;
  if (accepted) operation.sent = true;
  else tabletopOperation = null;
  render();
  if (dialog === 'plenty') renderDialog(true);
}

function updateTradeLauncher() {
  const button = $('trade-launch');
  const hasOffer = state.tabletop ? !!state.market : state.offers.length > 0;
  const composing = dialog === 'trade';
  button.hidden = state.phase !== 'play' && !hasOffer && !composing;
  const viewOffer = hasOffer && !composing && (state.tabletop || state.phase !== 'play');
  setText('trade-launch', composing ? 'Edit trade' : viewOffer ? 'View offer' : 'Offer trade');
  const panel = $(viewOffer ? (state.tabletop ? 'tabletop-market' : 'trades') : 'trade-composer');
  button.setAttribute('aria-controls', panel.id);
  button.setAttribute('aria-expanded', String(!panel.hidden));
}

function focusComposer() {
  $('trade-composer').querySelector('h2, button:not(:disabled)')?.focus();
}

$('trade-launch').addEventListener('click', () => {
  if (dialog === 'trade') return focusComposer();
  if (state.tabletop ? state.market : state.phase !== 'play' && state.offers.length) {
    hiddenOfferKey = '';
    renderOffers();
    const panel = $(state.tabletop ? 'tabletop-market' : 'trades');
    panel.querySelector('h2, button:not(:disabled)')?.focus();
  } else if (state.phase === 'play') openDialog('trade');
});

function closeComposer() {
  closeDialog();
  $('trade-launch').focus({ preventScroll: true });
}

function dismissTabletopMarket() {
  hiddenOfferKey = state.market?.id ?? followedMarket?.id ?? '';
  renderTabletop();
  $('trade-launch').focus({ preventScroll: true });
}

// A narrow counter draft needs room for both the original and the editable price.
const tradeBesideBoard = window.matchMedia('(min-width: 850px)');
const tradeOnPhone = window.matchMedia('(max-width: 670px)');
function positionTradeReviews() {
  const stage = document.querySelector('.stage');
  const composer = $('trade-composer');
  const composerParent = tradeOnPhone.matches ? stage.parentElement : stage;
  if (composer.parentElement !== composerParent) {
    const focus = composer.contains(document.activeElement) ? document.activeElement : null;
    if (tradeOnPhone.matches) stage.after(composer);
    else stage.append(composer);
    focus?.focus({ preventScroll: true });
  }
  for (const panel of [$('trades'), $('tabletop-market')]) {
    const aboveBoard = tradeOnPhone.matches || (!tradeBesideBoard.matches && !panel.hidden && !composer.hidden);
    const parent = tradeBesideBoard.matches ? document.querySelector('.sidebar') : aboveBoard ? stage.parentElement : stage;
    const beforeStage = panel.compareDocumentPosition(stage) & Node.DOCUMENT_POSITION_FOLLOWING;
    if (panel.parentElement === parent && (!aboveBoard || beforeStage)) continue;
    const focus = panel.contains(document.activeElement) ? document.activeElement : null;
    if (aboveBoard) stage.before(panel);
    else parent.prepend(panel);
    focus?.focus({ preventScroll: true });
  }
}
tradeBesideBoard.addEventListener('change', positionTradeReviews);
tradeOnPhone.addEventListener('change', positionTradeReviews);
positionTradeReviews();

function tabletopResource(index, count) {
  const chip = element('span', 'tabletop-resource');
  chip.style.setProperty('--resource', RESOURCE_COLORS[index]);
  chip.classList.toggle('out-of-stock', count === 0);
  chip.append(element('strong', '', String(count)), element('span', '', RESOURCE[index]));
  return chip;
}

function tabletopPrice(giveLabel, give, getLabel, get) {
  const pair = element('dl', 'tabletop-price');
  for (const [label, cards] of [[giveLabel, give], [getLabel, get]]) {
    const leg = element('div', 'tabletop-price-leg');
    const resources = element('dd', 'tabletop-basket');
    cards.forEach((count, i) => { if (count) resources.append(tabletopResource(i, count)); });
    leg.append(element('dt', '', label), resources);
    pair.append(leg);
  }
  return pair;
}

function tabletopPriceFor(give, get, own, seller) {
  if (seller) return tabletopPrice('You give', get, 'You get', give);
  return tabletopPrice(own ? 'You give' : 'Proposer gives', give, own ? 'You get' : 'Proposer gets', get);
}

function tabletopMarketView(offer) {
  const own = offer.from === state.seat;
  const seller = offer.to[state.seat];
  const original = tabletopPriceFor(offer.give, offer.get, own, seller);
  original.classList.add('tabletop-original');
  const replies = element('ul', 'tabletop-replies');
  replies.setAttribute('aria-label', 'Seller replies');
  for (const reply of offer.replies) {
    const name = player(reply.seat)?.name ?? 'Player';
    const choice = offer.choices.find(price => price.id === reply.id && price.seat === reply.seat);
    const row = element('li', 'tabletop-reply');
    row.dataset.kind = reply.kind;
    row.style.setProperty('--seat', SEAT_COLORS[reply.seat]);
    const top = element('div', 'tabletop-reply-top');
    const label = element('strong', '', reply.seat === state.seat ? 'You' : name);
    let status = { pending: 'Waiting', willing: 'Accepted original', counter: 'Counteroffer', declined: 'Declined' }[reply.kind];
    if (reply.seat === state.seat && reply.kind === 'pending' && !offer.canRespond) status = 'Waiting for publication';
    if (own && offer.ready && reply.id && !choice) status += canPay(reply.give) ? ' · Unavailable' : ' · You can’t pay';
    top.append(label, element('span', 'offer-status', status));
    row.append(top);
    if (reply.kind === 'counter')
      row.append(tabletopPriceFor(reply.give, reply.get, own, reply.seat === state.seat));
    if (choice) {
      const selection = focusKey(button('Trade', 'secondary trade-partner-choice tabletop-choice',
        () => submitTabletop('confirm', { generation: offer.id, id: choice.id }), !!tabletopOperation),
      'tabletop-choice-' + choice.id);
      selection.append(element('span', 'sr-only', ' with ' + name));
      row.append(selection);
    }
    replies.append(row);
  }
  const actions = element('div', 'tabletop-actions');
  if (!own && offer.canRespond) {
    const data = { generation: offer.id };
    actions.append(
      focusKey(button('Accept original', 'primary', () => submitTabletop('accept', data),
        !offer.affordable || !!tabletopOperation), 'tabletop-accept'),
      focusKey(button('Decline', 'secondary', () => submitTabletop('reject', data), !!tabletopOperation), 'tabletop-decline'),
      focusKey(button('Counteroffer', 'secondary', () => openDialog('trade', offer),
        !sum(state.hand) || !!tabletopOperation || (dialog === 'trade' && draft.generation === offer.id)), 'tabletop-counter'));
  }
  const status = own && offer.ready && !offer.choices.length ? 'No price is payable.'
    : offer.canRespond && !offer.affordable ? 'You don’t have the cards to accept the original.' : '';
  return group(original, replies, status && element('p', 'offer-status', status), actions);
}

function tabletopBankTrade() {
  const bank = state.bank;
  const from = draft.bankFrom ?? -1;
  const to = draft.bankTo ?? -1;
  const funded = i => !!bank && state.hand[i] >= state.rates[i] && bank.some((n, j) => j !== i && n > 0);
  const drawer = (label, pick, field, allowed, amount) => {
    const giving = field === 'bankFrom';
    const section = element('fieldset', 'tabletop-resource-picker');
    const rowLabel = element('span', 'tabletop-picker-label', label);
    rowLabel.setAttribute('aria-hidden', 'true');
    section.append(element('legend', 'sr-only', label), rowLabel);
    const cards = element('div', 'tabletop-picker-cards');
    RESOURCE.forEach((name, i) => {
      const value = amount(i);
      const card = focusKey(button('', 'tabletop-bank-choice', () => {
        draft[field] = i;
        if (giving && draft.bankTo === i) draft.bankTo = null;
        renderTabletop();
      }, !allowed(i) || !!tabletopOperation), 'tabletop-' + field + '-' + i);
      card.style.setProperty('--trade-resource', RESOURCE_COLORS[i]);
      card.setAttribute('aria-label', (giving ? 'Give ' : 'Get ') + value + ' ' + name);
      card.setAttribute('aria-pressed', String(pick === i && allowed(i)));
      card.append(element('span', '', name), element('strong', '', String(value)));
      if (!giving && bank) {
        card.title = bank[i] + ' in bank';
        card.setAttribute('aria-description', card.title);
      }
      cards.append(card);
    });
    section.append(cards);
    return section;
  };
  const canGet = i => from >= 0 && funded(from) && i !== from && bank[i] > 0;
  const ready = to >= 0 && canGet(to);
  const send = focusKey(button('Trade with bank', 'primary trade-send', () => {
    const give = blanks(), get = blanks();
    give[from] = state.rates[from];
    get[to] = 1;
    submitTabletop('bank', { give: give.join(','), get: get.join(',') });
  }, !ready || !!tabletopOperation), 'tabletop-bank-send');
  const status = !bank ? 'Waiting for bank totals.'
    : !RESOURCE.some((_, i) => funded(i)) ? 'You have no available bank trade.' : '';
  const footer = element('div', 'tabletop-composer-footer');
  if (status) footer.append(element('p', 'offer-status', status));
  footer.append(send);
  const composer = element('div', 'tabletop-composer');
  composer.append(drawer('You give', from, 'bankFrom', funded, i => state.rates[i]),
    drawer('You get', to, 'bankTo', canGet, () => 1), footer);
  return composer;
}

function tabletopComposer(offer) {
  if (draft.mode === 'bank') return tabletopBankTrade();
  const counter = draft.mode === 'counter';
  const give = tradePicker('You give', draft.give, state.hand.map((count, i) => draft.get[i] ? 0 : count), 'give');
  const get = tradePicker('You get', draft.get, state.hand.map((_, i) => draft.give[i] ? 0 : 19), 'get');
  const footer = element('div', 'tabletop-composer-footer');
  if (!counter) {
    const recipients = element('fieldset', 'partners tabletop-recipient-editor');
    recipients.append(element('legend', 'sr-only', 'Send to'));
    for (const p of state.players.filter(person => person.seat !== state.seat)) {
      const label = element('label', 'partner');
      label.style.setProperty('--seat', SEAT_COLORS[p.seat]);
      label.title = p.name;
      const input = focusKey(element('input'), 'tabletop-partner-' + p.seat);
      input.type = 'checkbox';
      input.checked = Boolean(draft.to & (1 << p.seat));
      input.disabled = !!tabletopOperation;
      input.addEventListener('change', () => { draft.to ^= 1 << p.seat; renderTabletop(); });
      label.append(input, element('span', '', p.name));
      recipients.append(label);
    }
    footer.append(recipients);
  }
  const unchanged = counter && offer && draft.give.every((n, i) => n === offer.get[i] && draft.get[i] === offer.give[i]);
  const ready = sum(draft.give) && sum(draft.get) && canPay(draft.give) && draft.to && !unchanged;
  const send = focusKey(button(counter ? 'Send counteroffer' : 'Send offer', 'primary trade-send', () => {
    const data = { give: draft.give.join(','), get: draft.get.join(',') };
    if (counter) submitTabletop('counter', { ...data, generation: draft.generation });
    else submitTabletop('offer', { ...data, to: draft.to });
  }, !ready || !!tabletopOperation), 'tabletop-send');
  if (unchanged) footer.append(element('p', 'offer-status', 'Use Accept original for these terms.'));
  footer.append(send);
  const composer = element('div', 'tabletop-composer');
  composer.append(give, get, footer);
  return composer;
}

function tradeHeading(caption) {
  const heading = element('div', 'trade-heading');
  const title = focusKey(element('h2', '', caption), 'tabletop-title');
  title.tabIndex = -1;
  heading.append(title);
  return heading;
}

function renderTradeComposer(force, offer, working = '') {
  const composer = $('trade-composer');
  composer.hidden = dialog !== 'trade';
  if (force || composer.hidden) memo.delete('trade-composer');
  if (composer.hidden) return;
  composer.className = state.tabletop ? 'tabletop-market' : 'trade-notices';
  rebuild('trade-composer', [state.tabletop, draft, state.hand, state.bank, state.rates, state.players,
    state.offers, working], () => {
    const close = focusKey(button('Close', 'inline-close', closeComposer), 'compose-close');
    if (!state.tabletop) return tradeDialog(element('div', 'trade-heading'), close);
    const counter = draft.mode === 'counter';
    const heading = tradeHeading(counter ? 'Counteroffer' : 'Offer trade');
    if (!counter) {
      const modes = element('div', 'tabletop-modes');
      for (const [mode, label, name] of [['offer', 'Players', 'Player offer'], ['bank', 'Bank', 'Bank trade']]) {
        const tab = focusKey(button(label, 'secondary', () => { draft.mode = mode; renderTabletop(); },
          !!tabletopOperation), 'tabletop-tab-' + mode);
        tab.setAttribute('aria-pressed', String(draft.mode === mode));
        tab.setAttribute('aria-label', name);
        modes.append(tab);
      }
      heading.append(modes);
    }
    heading.append(close);
    return group(heading, tabletopComposer(offer), working && element('p', 'offer-status', working));
  });
}

function renderTabletop(force = false) {
  $('trades').hidden = true;
  const panel = $('tabletop-market');
  const offer = state.market;
  const composing = dialog === 'trade';
  if (offer && offer.id !== hiddenOfferKey) followedMarket = offer;
  const closed = !offer && state.lastMarket?.id === followedMarket?.id ? state.lastMarket : null;
  const showing = offer ?? (!composing && closed);
  const outcome = closed && ({ settled: 'Trade completed.', cancelled: 'Offer withdrawn.',
    no_partner: 'No seller accepted.' }[closed.outcome] || 'Offer closed.');
  const working = tabletopOperation ? tabletopOperation.sent ? 'Waiting for the table to update…' : 'Sending…' : '';
  panel.dataset.view = offer ? 'review' : 'receipt';
  panel.hidden = !showing || showing.id === hiddenOfferKey;
  setText('tabletop-announcement', working || (!panel.hidden && (outcome || (offer?.canRespond
    ? (player(offer.from)?.name ?? 'Player') + ' offers a trade.'
    : ownsTabletopMarket() && offer.ready ? 'You can review the replies.' : ''))) || '');
  renderTradeComposer(force, offer, working);
  positionTradeReviews();
  updateTradeLauncher();
  renderHand();
  if (panel.hidden || force) memo.delete('tabletop-market');
  if (panel.hidden) return;
  rebuild('tabletop-market', [offer, closed, composing, state.hand, state.phase, state.players, tabletopOperation], () => {
    const caption = !offer ? outcome : ownsTabletopMarket() ? 'Original offer' : (player(offer.from)?.name ?? 'Player') + '’s offer';
    const heading = tradeHeading(caption);
    const controls = element('div', 'tabletop-actions');
    if (ownsTabletopMarket()) controls.append(focusKey(button('Withdraw offer', 'secondary',
      () => submitTabletop('withdraw', { generation: offer.id }), !!tabletopOperation), 'tabletop-withdraw'));
    if (closed && state.phase === 'play') controls.append(focusKey(button('New offer', 'secondary',
      () => openDialog('trade')), 'tabletop-new'));
    controls.append(focusKey(button('Close', 'inline-close', dismissTabletopMarket), 'tabletop-close'));
    heading.append(controls);
    return group(heading, offer && tabletopMarketView(offer), !composing && working && element('p', 'offer-status', working));
  });
}

function renderOffers(force = false) {
  if (state.tabletop) return renderTabletop(force);
  $('tabletop-market').hidden = true;
  const box = $('trades');
  box.hidden = !state.offers.length || offerKey() === hiddenOfferKey;
  renderTradeComposer(force);
  positionTradeReviews();
  updateTradeLauncher();
  renderHand();
  if (force || box.hidden) memo.delete('trades');
  if (box.hidden) return;
  rebuild('trades', [state.offers, state.players.map(p => p.name), selectedOffer], () => {
    const heading = element('div', 'trade-heading');
    const hide = button('Close', 'inline-close', () => {
      hiddenOfferKey = offerKey();
      renderOffers();
      $('trade-launch').focus({ preventScroll: true });
    });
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
        const confirm = focusKey(button('Confirm with ' + name, 'secondary trade-partner-choice',
          () => act('confirm', { id: choice.id })), 'confirm-' + choice.id);
        confirm.style.setProperty('--seat', SEAT_COLORS[choice.seat]);
        actions.append(confirm);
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
        const tab = focusKey(button(label, 'secondary trade-partner-choice', () => {
          selectedOffer = available.from;
          renderOffers();
        }), 'offer-' + available.from);
        tab.style.setProperty('--seat', SEAT_COLORS[available.from]);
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
    draft.give = offer ? offer.get.map((count, i) => Math.min(count, state.hand[i])) : blanks();
    draft.get = offer ? offer.give.slice() : blanks();
    draft.to = offer ? 1 << offer.from : state.players.filter(p => p.seat !== state.seat)
      .reduce((mask, p) => mask | (1 << p.seat), 0);
    draft.canBank = state?.phase === 'play';
    if (state.tabletop) {
      draft.mode = offer ? 'counter' : 'offer';
      draft.generation = offer?.id;
    }
  } else if (type === 'discard' || type === 'plenty') {
    draft.counts = blanks();
  }
  if (type === 'trade') {
    if (placement) { placement = null; renderBoard(); }
    renderTurn();
    renderOffers(true);
    if (moveFocus) focusComposer();
    return;
  }
  renderDialog();
  if (!$('sheet').open) $('sheet').showModal();
  if (type === 'steal') $('sheet-title').focus();
}

function closeDialog() {
  const wasTrade = dialog === 'trade';
  dialog = null;
  if (wasTrade && state) { renderTurn(); renderOffers(true); }
  if ($('sheet').open) $('sheet').close();
}

function renderDialog(restoreFocus) {
  if (dialog === 'trade') return renderOffers(true);
  const titles = { development: 'Development cards', costs: 'Build costs', help: 'How to play',
    discard: 'Discard resources', plenty: 'Year of Plenty', monopoly: 'Monopoly', steal: 'Choose a player to rob',
    leave: 'Leave this game?' };
  setText('sheet-title', titles[dialog]);
  const content = $('sheet-content');
  const focus = restoreFocus ? document.activeElement?.dataset.focus : null;
  switch (dialog) {
    case 'steal': {
      const choices = element('div', 'robber-choices');
      for (const player of state.players.filter(p => state.victims?.[p.seat])) {
        const choice = button(player.name, 'secondary robber-choice', () => act('steal', { seat: player.seat }));
        choice.style.setProperty('--seat', SEAT_COLORS[player.seat]);
        choices.append(focusKey(choice, 'steal-' + player.seat));
      }
      content.replaceChildren(element('p', '', 'Choose whose hand to draw one random resource from.'), choices);
      break;
    }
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
  if (focus) {
    const target = [...content.querySelectorAll('[data-focus]')].find(node => node.dataset.focus === focus);
    if (target && !target.disabled) target.focus();
    else if (state.tabletop && dialog === 'plenty') content.querySelector('[data-focus="plenty-submit"]:not(:disabled)')?.focus();
  }
}

function tradeDialog(heading, hide) {
  heading.append(element('strong', 'trade-mode', 'Trade'));
  if (state.offers.length) heading.append(button('Offers', 'inline-close', () => {
    hiddenOfferKey = '';
    closeDialog();
  }));
  heading.append(hide);

  const give = tradePicker('You give', draft.give, state.hand.map((count, i) => draft.get[i] ? 0 : count), 'give');
  const get = tradePicker('You get', draft.get, state.hand.map((_, i) => draft.give[i] ? 0 : 20), 'get');
  const partners = element('fieldset', 'partners');
  partners.append(element('legend', '', 'Send to'));
  const eligible = state.players.filter(p => p.seat !== state.seat && (state.turn === state.seat || p.seat === state.turn));
  for (const p of eligible) {
    const label = element('label', 'partner');
    label.style.setProperty('--seat', SEAT_COLORS[p.seat]);
    const pick = document.createElement('input');
    pick.type = 'checkbox';
    pick.checked = Boolean(draft.to & (1 << p.seat));
    pick.dataset.focus = 'partner-' + p.seat;
    pick.addEventListener('change', () => { draft.to ^= 1 << p.seat; renderDialog(true); });
    label.append(pick, document.createTextNode(p.name));
    partners.append(label);
  }
  const ready = sum(draft.give) > 0 && sum(draft.get) > 0 && draft.to;
  const create = focusKey(button('Send offer', 'primary trade-send', async () => {
    if (await act('offer', { give: draft.give.join(','), get: draft.get.join(','), to: draft.to }))
      closeDialog();
  }, !ready), 'standard-send-offer');
  const pay = draft.give.findIndex(count => count > 0);
  const canBank = draft.canBank && pay >= 0 && sum(draft.get) === 1
    && !draft.get[pay] && sum(draft.give) === state.rates[pay]
    && draft.give[pay] === state.rates[pay] && state.hand[pay] >= draft.give[pay];
  const bank = button('Bank', 'secondary', async () => {
    if (await act('bank', { give: draft.give.join(','), get: draft.get.join(',') })) closeDialog();
  }, !canBank);
  bank.title = pay < 0 ? 'Select four matching cards by default' : RESOURCE[pay] + ' trades at ' + state.rates[pay] + ':1';
  const actions = element('div', 'offer-actions trade-confirm');
  actions.append(bank, create);
  return group(heading, give, get, partners, actions);
}

function tradePicker(title, counts, limits, key) {
  const compact = state.tabletop;
  const row = element('fieldset', compact ? 'tabletop-resource-picker' : 'trade-picker');
  row.append(element('legend', compact ? 'sr-only' : '', title));
  if (compact) {
    const rowLabel = element('span', 'tabletop-picker-label', title);
    rowLabel.setAttribute('aria-hidden', 'true');
    row.append(rowLabel);
  }
  const cards = element('div', compact ? 'tabletop-picker-cards' : 'trade-cards');
  const locked = compact && !!tabletopOperation;
  for (const [index, label] of RESOURCE.entries()) {
    const addKey = key + '-' + index;
    const removeKey = key + '-less-' + index;
    const change = (amount, fallback) => {
      counts[index] += amount;
      renderOffers(true);
      if (compact && (amount > 0 ? counts[index] >= limits[index] : !counts[index]))
        $('trade-composer').querySelector('[data-focus="' + fallback + '"]:not(:disabled)')?.focus({ preventScroll: true });
    };
    const item = element('div', compact ? 'tabletop-card-stepper' : 'trade-card-control');
    const select = focusKey(button('', compact ? 'tabletop-step-up' : 'trade-card-pick',
      () => change(1, removeKey), locked || counts[index] >= limits[index]), addKey);
    select.setAttribute('aria-label', 'Add ' + label + ' · ' + title);
    const remove = compact || counts[index] ? focusKey(button('−', compact ? 'tabletop-step-down' : 'trade-less',
      () => change(-1, addKey), locked || !counts[index]), removeKey) : null;
    if (remove) remove.setAttribute('aria-label', 'Remove ' + label + ' · ' + title);

    if (compact) {
      item.style.setProperty('--trade-resource', RESOURCE_COLORS[index]);
      item.classList.toggle('selected', counts[index] > 0);
      select.setAttribute('aria-description', counts[index] + ' selected');
      select.append(element('strong', '', String(counts[index])), element('span', '', '+'));
      item.append(element('span', 'tabletop-card-name', label), remove, select);
    } else {
      select.append(resource(index, counts[index], true));
      item.append(select);
      if (remove) item.append(remove);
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
  const locked = prefix === 'plenty' && state.tabletop && !!tabletopOperation;
  for (const [index, label] of RESOURCE.entries()) {
    const item = element('div', 'picker-item');
    const card = resource(index, counts[index], true);
    const remove = focusKey(button('−', 'step', () => { counts[index]--; renderDialog(true); }, locked || !counts[index]), prefix + '-less-' + index);
    const add = focusKey(button('+', 'step', () => { counts[index]++; renderDialog(true); },
      locked || counts[index] >= limits[index] || sum(counts) >= totalLimit), prefix + '-more-' + index);
    remove.setAttribute('aria-label', 'Remove ' + label + ' · ' + title);
    add.setAttribute('aria-label', 'Add ' + label + ' · ' + title);
    item.append(card, group(remove, add));
    if (prefix === 'plenty' && state.tabletop && state.bank) item.append(element('small', '', limits[index] + ' in bank'));
    grid.append(item);
  }
  field.append(grid);
  return field;
}

function resourceDialog(type) {
  const discarding = type === 'discard';
  const finite = !discarding && state.tabletop;
  const count = discarding ? state.discard : finite ? state.plentyCount : 2;
  const limits = discarding ? state.hand : finite ? state.bank ?? blanks() : RESOURCE.map(() => 2);
  const field = picker(discarding ? 'Cards to discard' : 'Cards to receive', draft.counts, limits, type, count);
  const submit = focusKey(button(discarding ? 'Discard cards' : 'Take resources', 'primary', async () => {
    const data = { [discarding ? 'give' : 'get']: draft.counts.join(',') };
    if (finite) return submitTabletop(type, data);
    if (await act(type, data)) closeDialog();
  }, !count || sum(draft.counts) !== count || (finite && !!tabletopOperation)), type + '-submit');
  const progress = finite && tabletopOperation ? 'Waiting for the table to update…'
    : sum(draft.counts) + ' of ' + count + ' selected';
  return group(field, element('p', 'dialog-hint', progress), submit);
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
    }, !card.play || ownsTabletopMarket()));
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
$('dice-tab').addEventListener('click', () => { feedMode = 'dice'; renderFeed(); });
$('chat-tab').addEventListener('click', () => { feedMode = 'chat'; renderFeed(); });
$('chat-form').addEventListener('submit', async event => {
  event.preventDefault();
  const text = $('chat-input').value.trim();
  if (text && await act('chat', { text })) $('chat-input').value = '';
});
document.addEventListener('keydown', event => {
  if (!state || event.key !== 'Escape' || $('sheet').open || event.target.matches('input, textarea')) return;
  if (dialog === 'trade') closeComposer();
  else if (state.tabletop && !$('tabletop-market').hidden && $('tabletop-market').contains(event.target)) dismissTabletopMarket();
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
  setText('bot-label', info.bots + (info.tabletop ? ' · Tabletop rules' : ''));
  $('bot-label').hidden = false;
  if (state) renderBoard();
}).catch(() => { setText('entry-error', 'Start the JSettlers server to play.'); });
poll();
