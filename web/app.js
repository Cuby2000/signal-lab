"use strict";

const native = window.SignalLabNative;
const byId = (id) => document.getElementById(id);
const screen = byId("screen");
const routes = {
  overview: ["Market overview", "Independent forecasts for stocks and crypto."],
  watchlist: ["Watchlist", "Follow the markets you want on your overview."],
  paper: ["Paper portfolio", "Track how the model’s forecasts perform with $100 in virtual money."],
  model: ["Model performance", "See how forecasts resolve and how the model learns."],
  news: ["Market news", "Recent headlines that can inform the model."],
  settings: ["Settings", "Manage live data, background updates, and data sources."]
};
const symbols = ["BTC", "ETH", "AAPL", "NVDA", "SOL", "SPY", "XRP", "DOGE", "ADA", "LINK", "AVAX", "LTC", "BCH",
  "MSFT", "GOOGL", "AMZN", "META", "TSLA", "AMD", "QQQ"];
const assetGlyphs = { BTC: "₿", ETH: '<span class="eth-gem"></span>', AAPL: "A", NVDA: "N", SOL: "≋", SPY: "SP",
  XRP: "X", DOGE: "Ð", ADA: "A", LINK: "L", AVAX: "Λ", LTC: "Ł", BCH: "₿", MSFT: "M", GOOGL: "G", AMZN: "A",
  META: "M", TSLA: "T", AMD: "A", QQQ: "Q" };
const day = 86_400_000;
const usd = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD", maximumFractionDigits: 2 });
const clock = new Intl.DateTimeFormat([], { hour: "numeric", minute: "2-digit" });
const monthDay = new Intl.DateTimeFormat([], { month: "short", day: "numeric" });
const timestamp = new Intl.DateTimeFormat([], { month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
const axisTime = new Intl.DateTimeFormat([], { hour: "numeric" });
const escapeText = (value) => String(value ?? "").replace(/[&<>"']/g, (char) =>
  ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
const icon = (name, cls = "") => `<span class="icon ${cls}" aria-hidden="true">${name}</span>`;
const money = (price) => Number.isFinite(price) ? usd.format(price) : "—";
const percent = (value) => `${Math.round(value * 100)}%`;
const oddsUp = (forecast) => `${(forecast.probability * 100).toFixed(1)}% up`;
const confidenceValue = (forecast) => Math.max(forecast.probability, 1 - forecast.probability);
const confidence = (forecast) => percent(confidenceValue(forecast));
const neutralForecast = (forecast) => !forecast || forecast.signal === "neutral";
const signalLabel = forecast => neutralForecast(forecast) ? "Call withheld" :
  forecast.signal === "up" ? "Upside call" : "Downside call";
const oddsLabel = forecast => forecast.probability === .5 ? "50–50 odds" :
  `${(100 * confidenceValue(forecast)).toFixed(1)}% ${forecast.probability > .5 ? "up" : "down"}`;

function cutoffText(gate) {
  return `${Number((100 * gate).toFixed(1))}%`;
}

function holdReason(forecast) {
  if (forecast.marketSpike) return "Unusual price and volume held back the call.";
  if (Number.isFinite(forecast.gate) && confidenceValue(forecast) < forecast.gate) return `Below the ${cutoffText(forecast.gate)} call cutoff.`;
  const minimum = forecast.minimumGateChecks || 42;
  if (Number.isFinite(forecast.gateChecks)) {
    if (forecast.gateChecks < minimum) {
      return `${forecast.gateChecks} of at least ${minimum} ${mode === "demo" ? "sample" : "independent"} checks available at issuance.`;
    }
    return `The previous ${forecast.gateChecks} checks failed to establish a reliable call cutoff.`;
  }
  return "This forecast has no verified call cutoff. See Model → Validation for the available evidence.";
}
const trainingMethods = { ADAPTIVE: "Adaptive model", UP_RATE: "Recent up rate", NEUTRAL: "50–50 baseline" };
const sortOptions = {
  confidence: "Highest confidence", low: "Lowest confidence", name: "Name A–Z",
  gain: "Biggest gain", loss: "Biggest loss", random: "Random"
};

function stored(key, fallback) {
  try {
    return JSON.parse(localStorage.getItem(`signallab:${key}`)) ?? fallback;
  } catch {
    return fallback;
  }
}

function remember(key, value) {
  try {
    localStorage.setItem(`signallab:${key}`, JSON.stringify(value));
  } catch {
    // The workspace still works with session preferences.
  }
}

const initialMode = stored("mode", native ? "live" : "demo");
let mode = initialMode === "live" ? "live" : "demo";
let selected = stored("asset", "BTC");
if (!symbols.includes(selected)) selected = "BTC";
const savedPins = stored("pins", symbols.slice(0, 4));
let pins = Array.isArray(savedPins) ? Array.from(new Set(savedPins.filter((key) => symbols.includes(key)))) : symbols.slice(0, 4);
let range = "1D";
let state = null;
let route = resolveRoute();
let modelFilter = "all";
let modelHorizon = "all";
let outcomeFilter = "all";
let newsFilter = selected;
let newsSource = "all";
let marketKind = stored("market-kind", "all");
if (!["all", "stock", "crypto"].includes(marketKind)) marketKind = "all";
let marketOrder = stored("market-order", "confidence");
if (!Object.hasOwn(sortOptions, marketOrder)) marketOrder = "confidence";
let randomOrder = shuffledSymbols();
let watchQuery = "";
let watchPinned = stored("watch-pinned", false) === true;
const callFilters = {all: "All forecast statuses", qualified: "Qualified calls", withheld: "Withheld calls", waiting: "Awaiting a forecast"};
let watchCall = stored("watch-call", "all");
if (!Object.hasOwn(callFilters, watchCall)) watchCall = "all";
let poll = 0;
let toastTimer;
let version = 0;
let chartObserver;
let explanationOpen = false;
let connected = networkOnline();
let unreachable = false;
let chosenHorizons = { crypto: stored("horizon-crypto", "4h"), stock: stored("horizon-stock", "1s") };
let trainingProgress = null;
let trainingPoll = 0;
let progressRequest = false;
let observedBatch = 0;
let modelTab = "training";
let trialChoice = "";
let paperState = null;
let paperPeriod = "all";
let paperView = "account";
let forwardGroup = "all";
let paperPending = false;
let recapMarket = "all";
let recapSide = "all";
let recapResult = "all";
let savedSync = null;
let challenge = null;
let challengeMarket = "";
const savedForecasts = {demo: readSavedForecasts("demo"), live: readSavedForecasts("live")};
const practiceScores = {demo: readPracticeScore("demo"), live: readPracticeScore("live")};
const openedDetails = new Set();

function networkOnline() {
  return native?.online ? native.online() : navigator.onLine;
}

function shuffledSymbols() {
  const order = [...symbols];
  for (let i = order.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [order[i], order[j]] = [order[j], order[i]];
  }
  return order;
}

function resolveRoute() {
  const value = location.hash.slice(1);
  return Object.hasOwn(routes, value) ? value : "overview";
}

function market(symbol) {
  return state?.markets.find((item) => item.symbol === symbol);
}

function horizonChoices(asset) {
  if (asset.horizons?.length) return asset.horizons;
  return [{
    id: asset.kind === "crypto" ? "4h" : "1s", label: asset.kind === "crypto" ? "4 hours" : "Next close",
    forecast: asset.forecast, stats: asset.stats, training: asset.training
  }];
}

function horizonView(asset) {
  const choices = horizonChoices(asset);
  return choices.find((entry) => entry.id === chosenHorizons[asset.kind]) ||
    choices.find((entry) => entry.id === (asset.kind === "crypto" ? "4h" : "1s")) || choices[0];
}

function forecastRemaining(target) {
  const seconds = Math.ceil((target - Date.now()) / 1000);
  if (seconds <= 0) return "Waiting for the close";
  if (seconds < 60) return `in ${seconds}s`;
  const minutes = Math.max(1, Math.ceil((target - Date.now()) / 60_000));
  if (minutes < 60) return `in ${minutes} min`;
  if (minutes < 1440) return `in ${Math.floor(minutes / 60)}h ${minutes % 60}m`;
  return `in ${Math.floor(minutes / 1440)}d ${Math.floor(minutes / 60) % 24}h`;
}

function estimatedMove(forecast) {
  if (!Number.isFinite(forecast.estimate) || forecast.price <= 0) return "";
  const change = 100 * (forecast.estimate / forecast.price - 1);
  const sign = change > 0 ? "+" : "";
  return `<span>${sign}${change.toFixed(2)}% from reference</span>`;
}

function relative(at) {
  const minutes = Math.max(0, Math.floor((Date.now() - at) / 60_000));
  if (minutes < 1) return "Just now";
  if (minutes < 60) return `${minutes}m ago`;
  if (minutes < 1440) return `${Math.floor(minutes / 60)}h ago`;
  return `${Math.floor(minutes / 1440)}d ago`;
}

function assetMark(symbol) {
  return `<span class="asset-mark ${symbol.toLowerCase()}" aria-hidden="true">${assetGlyphs[symbol]}</span>`;
}

function changeBadge(value, pill = false) {
  if (!Number.isFinite(value)) return "";
  const direction = value > 0 ? "positive" : value < 0 ? "negative" : "neutral";
  const arrow = value > 0 ? icon("arrow_upward") : value < 0 ? icon("arrow_downward") : "";
  const sign = value > 0 ? "+" : "";
  return `<span class="quote-change ${pill ? "change-pill" : ""} ${direction}">${arrow}${sign}${value.toFixed(2)}%</span>`;
}

function blank(title, detail, glyph = "insights") {
  return `<div class="blank">${icon(glyph)}<strong>${title}</strong><p>${detail}</p></div>`;
}

function syncHeader() {
  const [title, description] = routes[route];
  byId("page-title").textContent = title;
  byId("page-description").textContent = description;
  byId("mode-label").textContent = mode === "demo" ? "Sample data" : "Live feeds";
  const modeDot = byId("mode-button").querySelector(".mode-dot");
  modeDot.classList.toggle("live", mode === "live" && connected && !unreachable);
  modeDot.classList.toggle("offline", mode === "live" && (!connected || unreachable));
  for (const option of byId("mode-menu").querySelectorAll("[data-mode]")) {
    option.setAttribute("aria-pressed", String(option.dataset.mode === mode));
  }
  for (const link of document.querySelectorAll("[data-route]")) {
    if (link.dataset.route === route) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
  const busy = state?.refreshing === true;
  byId("refresh-button").setAttribute("aria-busy", String(busy));
  byId("refresh-button").disabled = busy;
  const background = native?.backgroundMinutes?.() || 0;
  const continuous = native?.continuousTraining?.() === true;
  byId("side-title").textContent = mode === "demo" ? "Sample workspace" : native ? "On-device model" : "Forecasting model";
  byId("side-description").textContent = mode === "demo" ? "Simulated markets" :
    native ? (continuous ? "Continuous training" : background ? `Background · ${background} min` : "Background training off") : "Live market inputs";
  const connection = byId("connection");
  const viewed = route === "overview" ? market(selected) : null;
  const minuteCheck = viewed && horizonView(viewed).minute ? viewed.minuteCheckedAt : 0;
  connection.dataset.status = !connected ? "offline" : unreachable ? "unreachable" : "online";
  byId("connection-label").textContent = !connected ? "Offline" : unreachable ? "Workspace unreachable" : "Online";
  byId("connection-detail").textContent = !connected ?
    (native ? "Cached markets and historical training are available." : "Showing available cached information.") :
    unreachable ? "Market updates are delayed." :
    mode === "live" && minuteCheck ? `Minute feed checked ${relative(minuteCheck).toLowerCase()}` :
    mode === "live" && state?.checkedAt ? `Last feed check ${relative(state.checkedAt).toLowerCase()}` : "";
  const notice = byId("notice");
  notice.textContent = state?.notice || "";
  notice.hidden = !notice.textContent;
}

function render() {
  const scrollLeft = screen.querySelector(".ticker-grid")?.scrollLeft ?? 0;
  syncHeader();
  if (chartObserver) chartObserver.disconnect();
  if (!state) {
    screen.innerHTML = '<div class="loading"><div class="loading-ring"></div><p>Loading your workspace…</p></div>';
    return;
  }
  const asset = market(selected) || state.markets[0];
  switch (route) {
    case "watchlist": screen.innerHTML = renderWatchlist(); break;
    case "model":
      screen.innerHTML = renderModel();
      renderTrainingProgress();
      scheduleTrainingPoll();
      renderCalibrationChart();
      renderChallengeChart();
      break;
    case "paper":
      screen.innerHTML = renderPaper();
      renderPaperChart();
      break;
    case "news": screen.innerHTML = renderNews(); break;
    case "settings": screen.innerHTML = renderSettings(); break;
    default:
      screen.innerHTML = renderOverview(asset);
      screen.querySelector(".ticker-grid").scrollLeft = scrollLeft;
      prepareCharts(asset);
  }
}

function ticker(item) {
  const active = item.symbol === selected;
  return `<button type="button" class="ticker${active ? " selected" : ""}" data-action="asset" data-symbol="${item.symbol}" aria-pressed="${active}">
    <span class="ticker-top">${assetMark(item.symbol)}<span><span class="ticker-symbol">${item.symbol}</span><span class="ticker-name">${escapeText(item.name)}</span></span></span>
    <span class="ticker-price">${money(item.quote?.price)}</span>
    <span class="ticker-bottom">${changeBadge(item.quote?.change)}</span>
    <canvas class="spark" data-symbol="${item.symbol}" aria-hidden="true"></canvas>
  </button>`;
}

function renderOverview(asset) {
  const tickers = pins.map(market).filter(Boolean);
  return `
    <section class="overview-watchlist" aria-label="Watchlist snapshot">
      <div class="section-heading"><h2>Watchlist</h2><a class="text-button" href="#watchlist">View watchlist ${icon("chevron_right")}</a></div>
      <div class="ticker-grid">${tickers.length ? tickers.map(ticker).join("") : '<p class="section-note">Pin a market to see its price here.</p>'}</div>
    </section>
    ${renderSettlingSoon(tickers)}
    <div class="trade-grid">${renderChart(asset)}${renderForecast(asset)}</div>
    ${renderDataCheck(asset)}
    <div class="detail-grid">${renderNewsCard(asset)}${renderLearning(asset)}</div>
    <p class="section-note">${icon("info")}${mode === "demo" ? "Sample prices, headlines, and outcomes illustrate how Signal Lab works." :
      "Stocks follow U.S. trading sessions. Crypto trades around the clock. Confidence is a model estimate."}</p>`;
}

function renderSettlingSoon(tickers) {
  const upcoming = tickers.map(asset => ({asset, horizon: horizonView(asset), forecast: currentForecast(asset)}))
    .filter(item => item.forecast)
    .sort((left, right) => left.forecast.target - right.forecast.target).slice(0, 4);
  const rows = upcoming.map(({asset, horizon, forecast}) => `<button class="settling-row" type="button"
    data-action="open-forecast-market" data-symbol="${asset.symbol}" data-horizon="${escapeText(horizon.id)}">
    <span><strong>${asset.symbol}</strong><small>${escapeText(horizon.label)}</small></span>
    <span><strong>${oddsUp(forecast)}</strong><small>${neutralForecast(forecast) ? "Call withheld" : forecast.signal === "up" ? "Upside call" : "Downside call"}</small></span>
    <strong data-countdown="${forecast.target}">${forecastRemaining(forecast.target)}</strong>${icon("chevron_right")}
  </button>`).join("");
  return `<section class="panel large-panel settling-panel"><div class="toolbar"><h2>Settling soon</h2></div>
    ${rows || `<p class="section-note">${tickers.length ? "Waiting for active forecasts on pinned markets." : "Pin a market to follow its forecast deadline."}</p>`}</section>`;
}

function renderDataCheck(asset) {
  const [status] = quoteStatus(asset);
  const horizon = horizonView(asset);
  const series = horizon.minute ? asset.minuteChart : horizon.daily ? asset.dailyChart : asset.bars;
  const close = series?.at(-1)?.[0];
  const checked = asset.newsCheckedAt;
  const format = value => value > 0 ? timestamp.format(value) : "Waiting for data";
  const readings = [
    ["Quote", status, asset.quote?.time],
    ["Latest close", horizon.minute ? "Minute candles" : horizon.daily ? "Daily candles" : asset.kind === "stock" ? "Regular session" : "Hourly candles", close],
    ["Headlines checked", mode === "demo" ? "Sample headlines" : !connected || unreachable ? "Cached headlines" : asset.newsUnavailable ? "Feed unavailable" : "Publisher feeds", checked]
  ];
  return `<section class="panel large-panel data-check"><div class="toolbar"><h2>Data check</h2><small>${asset.symbol}</small></div>
    <div class="data-readings">${readings.map(([label, detail, time]) => `<div><small>${label}</small>
      <strong>${format(time)}</strong><span>${detail}</span></div>`).join("")}</div></section>`;
}

function quoteStatus(asset) {
  if (mode === "demo") return ["Sample market data", ""];
  if (!connected || unreachable) return [asset.quote ? "Cached price" : "Feed unavailable", "idle"];
  if (!asset.quote) return [state.refreshing ? "Connecting to feed" : "Waiting for prices", "idle"];
  if (!asset.fresh) return ["Cached price", "idle"];
  if (asset.kind === "crypto") return ["Live quote", "good"];
  if (!asset.quote.open) return ["Market closed", "idle"];
  return asset.quote.realTime ? ["Real-time quote", "good"] : ["Delayed quote", "idle"];
}

function renderChart(asset) {
  const [status, dot] = quoteStatus(asset);
  const horizon = horizonView(asset);
  const pair = asset.kind === "crypto" ? `${asset.symbol}/USD${horizon.minute ? " · Minute close" : ""}` : `${asset.symbol} · U.S. equity`;
  const when = asset.quote?.time ? ` · ${asset.quote.open ? clock.format(asset.quote.time) : monthDay.format(asset.quote.time)}` : "";
  const longRange = horizon.daily || (asset.kind === "stock" && horizon.bars >= 10);
  const ranges = horizon.minute ? ["1H", "2H", "4H"] : longRange ? ["1M", "6M", "1Y", "3Y"] : ["1D", "1W", "1M"];
  const activeRange = ranges.includes(range) ? range : ranges[0];
  const pointLabel = activeRange === "1D" && asset.kind === "stock" ? "last trading session" : activeRange;
  const lastMinute = asset.minuteChart?.at(-1);
  const lastDay = asset.dailyChart?.at(-1);
  const minuteFresh = mode === "live" && connected && !asset.minuteUnavailable && lastMinute && Date.now() - lastMinute[0] < 120_000;
  const minuteLabel = state.minuteRefreshing ? "Checking minute candles…" : asset.minuteUnavailable ?
    "Minute feed unavailable · Saved candles" : lastMinute ? `Latest minute close ${clock.format(lastMinute[0])}` : "Waiting for minute candles";
  const forecast = chartForecast(asset);
  const overlay = forecast ? ` ${mode === "demo" ? "Sample" : "Model"} odds ${oddsUp(forecast)} at ${timestamp.format(forecast.target)}. ${signalLabel(forecast)}.` : "";
  const metrics = forecast ? `<div class="chart-forecast-metrics">
    <div><small>${forecast.directEstimate ? "Learned close estimate" : Number.isFinite(forecast.estimate) ? "Estimated close" : "Reference close"}</small><strong>${money(forecast.estimate ?? forecast.price)}</strong>${estimatedMove(forecast)}</div>
    <div><small>${mode === "demo" ? "Sample odds" : "Model odds"}</small><strong>${oddsUp(forecast)}</strong><span>${signalLabel(forecast)}</span></div>
    <div><small>Target close</small><strong>${timestamp.format(forecast.target)}</strong><span data-countdown="${forecast.target}">${forecastRemaining(forecast.target)}</span></div>
  </div>` : '<p class="chart-forecast-metrics chart-forecast-empty">Waiting for an active forecast at this horizon.</p>';
  return `<section class="panel chart-panel" aria-label="${escapeText(asset.name)} price chart">
    <div class="chart-head">
      <div class="chart-asset">${assetMark(asset.symbol)}<div><h2 class="chart-title">${escapeText(asset.name)}</h2><p class="chart-pair">${pair}</p></div></div>
      <div class="segment" aria-label="Chart time range">${ranges.map((value) =>
        `<button type="button" data-action="range" data-range="${value}" aria-pressed="${activeRange === value}">${value}</button>`).join("")}</div>
    </div>
    <div class="chart-quote"><strong class="chart-price">${money(horizon.minute ? lastMinute?.[1] : horizon.daily ? lastDay?.[1] : asset.quote?.price)}</strong>${horizon.minute || horizon.daily ? "" : changeBadge(asset.quote?.change, true)}</div>
    <div class="chart-horizon"><span>Forecast horizon</span><div class="segment" role="group" aria-label="Forecast horizon">${horizonChoices(asset).map((item) => {
      const available = item.forecast?.status === "pending" && item.forecast.target > Date.now();
      return `<button type="button" data-action="horizon" data-horizon="${escapeText(item.id)}" aria-pressed="${item.id === horizon.id}">
        ${escapeText(item.label)}${available && !neutralForecast(item.forecast) ? `<small>${confidence(item.forecast)}</small>` : ""}</button>`;
    }).join("")}</div></div>
    ${metrics}
    ${forecast && neutralForecast(forecast) ? `<p class="chart-call-note">${icon("info")}${holdReason(forecast)}</p>` : ""}
    ${Number.isFinite(forecast?.lower) && Number.isFinite(forecast?.upper) ? `<p class="chart-interval">${icon("insights")}<strong>${forecast.directEstimate ? "Learned 80% range" : "80% estimated range"}</strong><span>${money(forecast.lower)}–${money(forecast.upper)}</span></p>` : ""}
    ${mode === "live" && asset.fresh && asset.kind === "crypto" && Number.isFinite(asset.quote?.spreadBps) ? `<p class="section-note">Coinbase spread ${asset.quote.spreadBps.toFixed(1)} bps${Number.isFinite(asset.quote.crossVenueBps) && Date.now() - asset.quote.secondaryCaptured <= 120_000 ? ` · Kraken divergence ${asset.quote.crossVenueBps.toFixed(1)} bps${Number.isFinite(asset.quote.bookImbalance) ? ` · Kraken best-level imbalance ${Math.round(100 * asset.quote.bookImbalance)}%` : ""}` : " · Secondary check unavailable"}</p>` : ""}
    <div class="chart-frame"><canvas id="main-chart" tabindex="0" role="img" aria-label="${escapeText(asset.name)} price during ${pointLabel}.${escapeText(overlay)} Use arrow keys to inspect prices and the forecast."></canvas><div class="chart-tip" id="chart-tip" hidden></div></div>
    ${forecast ? '<div class="chart-key"><span><i></i>Observed price</span><span><i></i>Forecast window</span></div>' : ""}
    <div class="chart-footer"><span><i class="feed-dot ${horizon.minute ? (minuteFresh ? "good" : "idle") : dot}"></i>${horizon.minute ? minuteLabel : horizon.daily ?
      (lastDay ? `Daily close · ${monthDay.format(lastDay[0])}` : "Waiting for daily candles") : status}</span><span>${mode === "demo" ? "Sample data" : escapeText(asset.source)}${horizon.minute || horizon.daily ? "" : when}</span></div>
  </section>`;
}

function renderForecast(asset) {
  const horizon = horizonView(asset);
  const forecast = horizon.forecast;
  const selector = state.markets.map((item) =>
    `<option value="${item.symbol}"${item.symbol === asset.symbol ? " selected" : ""}>${escapeText(item.name)} · ${item.symbol}</option>`).join("");
  const header = `<div class="forecast-head"><div class="forecast-label"><span class="forecast-icon">${icon("stars")}</span>${mode === "demo" ? "Sample forecast" : "Model forecast"}</div><span class="horizon">${escapeText(horizon.label)}</span></div>
    <label class="forecast-market"><span>Market</span><select id="forecast-market" aria-label="Forecast market">${selector}</select></label>`;
  if (!forecast) {
    const detail = horizon.minute ? (!asset.minuteChart?.length ? "Waiting for completed Coinbase minute candles." :
      "A forecast needs a fresh minute close and enough consecutive candles for this horizon.") :
      state.refreshing ? "Gathering price history and recent headlines." : "A forecast will appear when fresh price history is available.";
    return `<section class="forecast-card" aria-label="Model forecast">${header}${blank("Waiting for a forecast", detail, "insights")}</section>`;
  }
  const up = forecast.probability >= .5;
  const neutral = neutralForecast(forecast);
  const likelihood = confidenceValue(forecast);
  const expired = forecast.target <= Date.now();
  const direction = up ? "Upside" : "Downside";
  const strength = likelihood < .535 ? "Weak signal" : likelihood < .63 ? "Moderate signal" : "Stronger signal";
  const targetTime = asset.kind === "crypto" && forecast.target - state.now < day && !expired ?
    clock.format(forecast.target) : timestamp.format(forecast.target);
  const top = forecast.factors.slice().sort((a, b) => Math.abs(b.value) - Math.abs(a.value))
    .filter((factor) => Math.abs(factor.value) >= .013);
  const drivers = top.slice(0, 2).map((factor) =>
    `<span class="driver ${factor.value < 0 ? "down" : ""}">${icon(factor.value >= 0 ? "arrow_upward" : "arrow_downward")}${escapeText(factor.label)}</span>`);
  if (forecast.headlines > 0 && !top.slice(0, 2).some((item) => item.label === "News sentiment")) {
    drivers.push(`<span class="driver">${icon("article")}${forecast.headlines} headlines checked</span>`);
  }
  const targetLine = expired ? `Target close · ${targetTime}` : `Evaluates at ${targetTime}`;
  const pending = forecast.status === "pending";
  const evidence = forecast.evidence;
  const liveAdapted = forecast.experience?.used === true;
  const raw = evidence ? percent(neutral || up ? evidence.raw : 1 - evidence.raw) : null;
  const support = top.find((factor) => (factor.value >= 0) === up);
  const opposition = top.find((factor) => (factor.value >= 0) !== up);
  const blend = evidence?.blendWeight || 0;
  const method = trainingMethods[evidence?.blendMethod];
  const alternative = evidence?.blendMethod === "ADAPTIVE" ? evidence.adaptive :
    evidence?.blendMethod === "UP_RATE" ? evidence.baseline : 0.5;
  const reason = neutral ? holdReason(forecast) : liveAdapted ?
    "The live-trained model improved the odds in matched live tests and contributed to this forecast." : blend > 0 && method ?
    `${method} gave ${percent(alternative)} odds of finishing up and supplied ${percent(blend)} of the price signal.` :
    [support, opposition].filter(Boolean).map((factor) =>
    `${escapeText(factor.label)} favored ${factor.value >= 0 ? "upside" : "downside"}.`).join(" ") ||
    "The inputs gave a small directional signal.";
  return `<section class="forecast-card" aria-label="Model forecast">
    ${header}
    <div class="outlook"><h2>${neutral ? "No clear prediction" : `${direction} bias`}</h2>${icon(neutral ? "remove" : up ? "trending_up" : "trending_down", neutral || up ? "outlook-arrow" : "outlook-arrow down")}</div>
    <p class="outlook-caption">${neutral ? "Direction withheld at this horizon" : `${up ? "Above" : "Below"} ${money(forecast.price)} at the target close`}</p>
    <div class="confidence-row">
      <div class="confidence-ring" style="--meter:${neutral ? percent(forecast.probability) : confidence(forecast)}" aria-label="${neutral ? oddsUp(forecast) : `${confidence(forecast)} confidence`}"><span>${neutral ? percent(forecast.probability) : confidence(forecast)}</span></div>
      <div class="confidence-copy"><h3>${neutral ? "Odds of closing higher" : "Model confidence"}</h3><p>${neutral ? oddsUp(forecast) : strength} · ${pending && !expired ? "Outcome pending" : expired && pending ? "Awaiting price" : resultText(forecast.status)}</p></div>
    </div>
    ${forecast.regime ? `<p class="outlook-caption">Market regime: ${escapeText(forecast.regime)}</p>` : ""}
    <p class="forecast-footer">${icon("schedule")}${targetLine}${mode === "live" && (!connected || unreachable) ? " · Saved forecast" : ""}</p>
    ${saveForecastButton({...forecast, symbol:asset.symbol, horizon:horizon.id})}
    <div class="driver-area"><h3>Confidence reason</h3><p class="forecast-reason">${reason}</p>
      <div class="drivers">${drivers.length ? drivers.join("") : '<span class="driver">No strong contributors</span>'}</div>
      <details class="forecast-explainer" id="confidence-details"${explanationOpen ? " open" : ""}>
        <summary>${neutral ? "Why withhold a call?" : `Why ${confidence(forecast)}?`}</summary>
        ${evidence ? `<div class="confidence-flow"><span><small>${neutral ? "Original up odds" : blend ? "Original signal" : "Signal estimate"}</small><strong>${raw}</strong></span>
          <span aria-hidden="true">→</span><span><small>${neutral ? "Calibrated up odds" : "Calibrated confidence"}</small><strong>${neutral ? percent(forecast.probability) : confidence(forecast)}</strong></span></div>
          ${liveAdapted ? `<p>The original odds were ${percent(forecast.experience.incumbent)} up. Adding the live-trained model gave ${percent(forecast.experience.candidate)} up.</p>` :
            `<p>Past performance and sample size kept ${percent(evidence.weight)} of the original signal’s distance from 50%. It used ${evidence.historical} historical checks and ${evidence.live} scored forecasts available at issuance.</p>`}` :
          '<p>This earlier forecast has saved signals and confidence. New forecasts also save their calibration evidence.</p>'}
        ${Number.isFinite(evidence?.priceOnly) ? `<p>${evidence.newsInfluence > 0 ?
          `The forecast applies ${percent(evidence.newsInfluence)} of the learned headline effect.` :
          "Price-only model selected while headline performance is evaluated."}</p>` : ""}
        ${Math.abs(forecast.leaderSignal || 0) > .001 ? `<p>Lagged market input ${asset.kind === "crypto" ? (asset.symbol === "BTC" ? "ETH" : "BTC") :
          (asset.symbol === "QQQ" ? "SPY" : "QQQ")} · ${forecast.leaderSignal.toFixed(2)}</p>` : ""}
        ${top.length ? `${blend ? "<p>Factors in the original model</p>" : ""}<ul class="confidence-factors">${top.map((factor) =>
          `<li><span>${escapeText(factor.label)}</span><strong>${factor.value > 0 ? "Upside" : "Downside"}</strong></li>`).join("")}</ul>` : ""}
      </details>
    </div>
  </section>`;
}

function titleBadge(score) {
  if (score >= .25) return '<span class="tag positive">Positive</span>';
  if (score <= -.25) return '<span class="tag negative">Negative</span>';
  return '<span class="tag neutral">Neutral</span>';
}

function headlines(items) {
  return items.map((item) => {
    const line = `<span class="headline-icon">${icon("article")}</span>
      <span><span class="headline-title">${escapeText(item.title)}</span><span class="headline-meta">${escapeText(item.source)} · ${relative(item.at)}${item.symbol ? ` · ${item.symbol}` : ""}${FIRST_PARTY.has(item.source) ? " · Primary source" : ""}</span></span>
      ${titleBadge(item.score)}`;
    if (safeArticle(item.url)) {
      return `<button class="headline" type="button" data-action="article" data-url="${escapeText(item.url)}">${line}</button>`;
    }
    return `<div class="headline">${line}</div>`;
  }).join("");
}

function renderNewsCard(asset) {
  return `<section class="panel detail-panel">
    <div class="panel-head"><div><h2>Recent news</h2><p>Headline sentiment for ${escapeText(asset.name)}</p></div>
      <button class="text-button" type="button" data-action="all-news">All news ${icon("chevron_right")}</button></div>
    <div class="headline-list">${asset.news.length ? headlines(asset.news.slice(0, 3)) :
      blank("No recent headlines", "The model can still use price and volume.", "article")}</div>
  </section>`;
}

function renderLearning(asset) {
  const horizon = horizonView(asset);
  const score = horizon.stats.resolved;
  const recent = asset.history.filter((item) => !item.horizon || item.horizon === horizon.id).slice(0, 12).reverse();
  const bars = Array.from({ length: 12 }, (_, index) => {
    const item = recent[index - (12 - recent.length)];
    const status = item?.status || "";
    return `<span class="${status}" title="${item ? resultText(status) : "No forecast"}"></span>`;
  });
  return `<section class="panel detail-panel">
    <div class="panel-head"><div><h2>Model learning</h2><p>${escapeText(asset.name)} · ${escapeText(horizon.label)}</p></div>
      <button class="text-button" type="button" data-action="asset-model">View history ${icon("chevron_right")}</button></div>
    <div class="learn-stats">
      <div class="learn-stat"><strong>${score.total ? percent(score.hits / score.total) : "—"}</strong><span>Directional accuracy</span></div>
      <div class="learn-stat"><strong>${score.total}</strong><span>Scored forecasts</span></div>
    </div>
    <div class="learn-trail-head"><span>Recent forecasts</span><span>Oldest → newest</span></div>
    <div class="learn-trail" aria-label="Recent outcomes">${bars.join("")}</div>
    <p class="learn-note">${score.total ? "The model adjusts after each scored outcome." : "Live scoring starts when a forecast reaches its target."}</p>
  </section>`;
}

function currentForecast(asset) {
  const forecast = horizonView(asset).forecast;
  return forecast?.status === "pending" && forecast.target > Date.now() ? forecast : null;
}

function chartForecast(asset) {
  const forecast = currentForecast(asset);
  const model = horizonView(asset).returnModel;
  const test = model?.verification;
  const live = model?.live;
  if (!forecast?.netReturn || !test) return forecast;
  if (test.mae >= test.flatMae || live?.windows >= 24 && live.mae >= live.flatMae) {
    return { ...forecast, estimate: null, lower: null, upper: null };
  }
  const learned = forecast.netReturn;
  return { ...forecast, estimate: learned.close, lower: learned.low, upper: learned.high, directEstimate: true };
}

function rankMarkets(left, right) {
  if (marketOrder === "random") return randomOrder.indexOf(left.symbol) - randomOrder.indexOf(right.symbol);
  if (marketOrder === "name") return left.name.localeCompare(right.name);
  const isConfidence = marketOrder === "confidence" || marketOrder === "low";
  const leftForecast = isConfidence ? currentForecast(left) : null;
  const rightForecast = isConfidence ? currentForecast(right) : null;
  const a = isConfidence ? (leftForecast ? confidenceValue(leftForecast) : null) : left.quote?.change;
  const b = isConfidence ? (rightForecast ? confidenceValue(rightForecast) : null) : right.quote?.change;
  if (!Number.isFinite(a) || !Number.isFinite(b)) {
    return Number(Number.isFinite(b)) - Number(Number.isFinite(a)) || left.name.localeCompare(right.name);
  }
  return (marketOrder === "low" || marketOrder === "loss" ? a - b : b - a) || left.name.localeCompare(right.name);
}

function renderWatchRows() {
  const query = watchQuery.trim().toLowerCase();
  const assets = state.markets.filter(asset => {
    if (marketKind !== "all" && asset.kind !== marketKind || watchPinned && !pins.includes(asset.symbol)) return false;
    if (query && !`${asset.symbol} ${asset.name}`.toLowerCase().includes(query)) return false;
    const forecast = currentForecast(asset);
    const status = !forecast ? "waiting" : neutralForecast(forecast) ? "withheld" : "qualified";
    return watchCall === "all" || watchCall === status;
  }).sort(rankMarkets);
  const rows = assets.map((asset) => {
    const pinned = pins.includes(asset.symbol);
    const forecast = currentForecast(asset);
    const up = forecast?.probability >= .5;
    return `<div class="watch-row">
      <button type="button" class="asset-button" data-action="asset" data-symbol="${asset.symbol}">${assetMark(asset.symbol)}
        <span><span class="ticker-symbol">${asset.symbol}</span><span class="ticker-name">${escapeText(asset.name)}</span></span></button>
      <span class="watch-price">${money(asset.quote?.price)}</span>
      <span>${changeBadge(asset.quote?.change)}</span>
      <span class="watch-confidence">${forecast ? `<strong>${(100 * confidenceValue(forecast)).toFixed(1)}% ${up ? "up" : "down"}</strong><small class="${neutralForecast(forecast) ? "neutral" : up ? "positive" : "negative"}">${neutralForecast(forecast) ? "No clear call" : up ? "Upside" : "Downside"} · ${escapeText(horizonView(asset).label)}</small>` :
        '<strong>—</strong><small>No active forecast</small>'}</span>
      <button class="pin-button" type="button" data-action="pin" data-symbol="${asset.symbol}" aria-label="${pinned ? "Unpin" : "Pin"} ${asset.symbol}" aria-pressed="${pinned}">${icon(pinned ? "check" : "add")}</button>
    </div>`;
  });
  return rows.length ? rows.join("") : `<div class="watch-empty">${blank("No matching markets", "Try another search or clear the filters.", "search")}
    <button type="button" class="text-button" data-action="clear-watch">Clear filters</button></div>`;
}

function renderWatchlist() {
  const marketTypes = {all:"All markets", stock:"Stocks", crypto:"Crypto"};
  return `<section class="panel large-panel"><div class="toolbar"><h2>Markets</h2><div class="filters watch-filters">
      <label class="market-search">${icon("search")}<input class="filter" id="watch-query" type="search" aria-label="Search markets"
        placeholder="Search symbol or name" value="${escapeText(watchQuery)}"></label>
      ${filterMenu("market-kind", "Market type", marketTypes, marketKind)}
      ${filterMenu("market-order", "Sort markets", sortOptions, marketOrder)}
      ${filterMenu("watch-call", "Forecast status", callFilters, watchCall)}
      <label class="pinned-filter"><input id="watch-pinned" type="checkbox"${watchPinned ? " checked" : ""}> Pinned only</label>
      ${marketOrder === "random" ? '<button class="text-button" type="button" data-action="shuffle">Shuffle</button>' : ""}
    </div></div>
    <div class="watch-row watch-head" aria-hidden="true"><span>Market</span><span>Price</span><span>Change</span><span>Model odds</span><span></span></div>
    <div class="watch-table" id="watch-rows">${renderWatchRows()}</div></section>`;
}

function filterMenu(id, label, options, value) {
  return `<select class="filter" id="${id}" aria-label="${label}">${Object.entries(options).map(([key, name]) =>
    `<option value="${escapeText(key)}"${value === key ? " selected" : ""}>${escapeText(name)}</option>`).join("")}</select>`;
}

function selectMarkets(id, value) {
  return `<select class="filter" id="${id}" aria-label="Filter by market">
    <option value="all">All markets</option>
    ${state.markets.map((asset) => `<option value="${asset.symbol}"${value === asset.symbol ? " selected" : ""}>${asset.symbol} · ${escapeText(asset.name)}</option>`).join("")}
  </select>`;
}

function resultText(status) {
  return ({ correct: "Correct", missed: "Incorrect", pending: "Pending", flat: "Flat", unavailable: "Unscored" })[status] || "Pending";
}

function renderPaper() {
  if (!paperState) return `<section class="panel large-panel">${blank("Loading the paper account", "Reading saved balance and positions.", "query_stats")}</section>`;
  const p = paperState;
  const tabs = `<div class="segment model-tabs" role="group" aria-label="Paper view">
    <button type="button" data-action="paper-view" data-view="account" aria-pressed="${paperView === "account"}">Paper account</button>
    <button type="button" data-action="paper-view" data-view="forward" aria-pressed="${paperView === "forward"}">Forward test</button>
  </div>`;
  if (paperView === "forward") return tabs + renderForwardTest(p);
  const gain = p.equity - p.start;
  const increase = gain >= 0;

  const conviction = (item) => Number.isFinite(item.edge) ? `${(100 * item.edge).toFixed(2)}% estimated net edge at entry` :
    `${percent(item.side > 0 ? item.probability : 1 - item.probability)} directional probability`;
  const line = p.demo ? "Sample workspace" : p.readable === false ? "Saved account unavailable" :
    !p.enabled ? "New positions paused" : !connected || unreachable ? "Offline · Saved balances" : "Waiting for qualified forecasts";
  const positionRows = p.open.map(item => `<div class="paper-row">
    <div><strong>${escapeText(item.market)} · ${item.side > 0 ? "Long" : "Short"}</strong><small>${escapeText(item.horizon)} · ${conviction(item)}</small><small>Closes ${timestamp.format(item.target)}</small></div>
    <span>${money(item.collateral)}</span><strong class="${item.unrealised >= 0 ? "positive" : "negative"}">${signedMoney(item.unrealised)}</strong></div>`).join("");

  return tabs + `<section class="panel paper-equity">
    <div class="paper-hero"><div><p>Virtual account value</p><h2>${money(p.equity)}</h2>
      <span class="paper-return">${increase ? "+" : "−"}${Math.abs(100 * gain / p.start).toFixed(2)}% · ${signedMoney(gain)} since start</span></div>
      <div class="paper-status"><span>${escapeText(p.enabled && !p.demo && p.readable !== false && connected ? (p.saving ? "Saving account" : p.audit?.passed ? "Auto trading on" : "Awaiting verified strategy") : line)}</span>
        ${p.demo ? '<button class="primary-button" type="button" data-action="mode" data-mode="live">Use live prices</button>' :
          `<button class="primary-button" type="button" data-action="paper-toggle"${p.readable === false ? " disabled" : ""}>${p.enabled ? "Pause entries" : "Resume entries"}</button>`}</div></div>
    <div class="paper-chart-card"><div class="toolbar"><div><h3>Equity over time</h3><p id="paper-chart-detail">${p.lastCheck ? `Last checked ${relative(p.lastCheck).toLowerCase()}` : "The account starts with $100."}</p></div>
      <div class="segment" aria-label="Equity chart period">${[["1d", "1D"], ["7d", "7D"], ["all", "All"]].map(([key, name]) =>
        `<button type="button" data-action="paper-period" data-period="${key}" aria-pressed="${paperPeriod === key}">${name}</button>`).join("")}</div></div>
      <canvas id="paper-chart" class="paper-chart" role="img" tabindex="0" aria-label="Virtual account equity versus Bitcoin and starting cash"></canvas>
      <div class="paper-legend"><span>Portfolio</span><span>Bitcoin reference</span><span>Starting cash</span></div></div>
    </section>
    <div class="model-summary paper-summary">
      ${metric("stars", money(p.cash), "Available cash", "Funds available for new positions")}
      ${metric("trending_up", signedMoney(p.realised), "Realized P&L", `${p.trades} positions closed`)}
      ${metric("query_stats", percent(p.drawdown), "Max drawdown", "Largest drop from a recorded peak")}
      ${metric("check", money(p.paid), "Fees paid", p.trades ? `${percent(p.wins / p.trades)} of closed positions profitable` : "No closed positions yet")}
    </div>
    <section class="panel large-panel"><div class="toolbar"><h2>Open positions</h2><small>${p.open.length} of 5</small></div>
      ${positionRows || '<p class="paper-empty">Waiting for a fresh, qualified forecast with enough estimated edge to cover simulated costs.</p>'}</section>
    ${renderPaperRecap(p, conviction)}
    <section class="panel large-panel paper-rules"><div class="toolbar"><h2>What the simulator checked</h2></div>
      <div class="paper-checks"><span><b>${p.unqualified || 0}</b> awaiting validation</span><span><b>${p.neutral}</b> unusual activity</span><span><b>${p.cost}</b> insufficient net edge</span>
        <span><b>${p.expired}</b> expired before a fill</span><span><b>${p.orders}</b> positions opened</span></div>
      <details><summary>Fills and trading costs</summary><p>Entries use a fresh observed price after the forecast was issued. Positions close at the target candle or the next observed price if that close is missing. Each position uses at most 18% of equity and one position per market. Shorts are fully collateralized. Fees per side are 0.10% for crypto and 0.01% for stocks. Quotes use the observed or assumed spread plus modeled slippage.</p></details>
    </section>${renderPaperAudit(p.audit)}`;
}

function signedMoney(value) {
  return `${value < 0 ? "−" : value > 0 ? "+" : ""}${money(Math.abs(value))}`;
}

function filteredPaperTrades(paper) {
  return paper.recent.filter(trade => {
    const side = trade.side > 0 ? "long" : "short";
    const result = trade.profit > 0 ? "gain" : trade.profit < 0 ? "loss" : "even";
    return (recapMarket === "all" || trade.market === recapMarket) &&
      (recapSide === "all" || side === recapSide) && (recapResult === "all" || result === recapResult);
  });
}

function renderPaperRecap(paper, conviction) {
  const trades = filteredPaperTrades(paper);
  const summary = trades.reduce((totals, trade) => {
    totals.net += trade.profit;
    totals.fees += trade.entryFee + trade.exitFee;
    if (trade.profit > 0) totals.wins++;
    if (!totals.best || trade.profit > totals.best.profit) totals.best = trade;
    if (!totals.worst || trade.profit < totals.worst.profit) totals.worst = trade;
    return totals;
  }, {net:0, fees:0, wins:0, best:null, worst:null});
  const rows = trades.map(item => `<div class="paper-row">
    <div><strong>${escapeText(item.market)} · ${item.side > 0 ? "Long" : "Short"}</strong>
      <small>${timestamp.format(item.closed)} · ${conviction(item)}</small><small>Fees ${money(item.entryFee + item.exitFee)}</small></div>
    <span>${money(item.entry)} → ${money(item.exit)}</span>
    <strong class="${item.profit >= 0 ? "positive" : "negative"}">${signedMoney(item.profit)}</strong></div>`).join("");
  const highlight = trade => trade ? `${escapeText(trade.market)} · ${signedMoney(trade.profit)}` : "—";
  return `<section class="panel large-panel paper-recap"><div class="toolbar"><div><h2>Paper trading recap</h2>
    <p class="section-note">${trades.length} of ${paper.recent.length} shown · latest 35 closed trades</p></div>
    <button type="button" class="text-button" data-action="paper-csv"${trades.length ? "" : " disabled"}>${icon("download")}Download CSV</button></div>
    <div class="filters">
      ${selectMarkets("recap-market", recapMarket)}
      ${filterMenu("recap-side", "Trade direction", {all:"All directions", long:"Long", short:"Short"}, recapSide)}
      ${filterMenu("recap-result", "Trade result", {all:"All results", gain:"Gains", loss:"Losses", even:"Break even"}, recapResult)}
    </div>
    <div class="validation-cards recap-cards">
      <div><small>Net profit or loss</small><strong id="recap-net">${trades.length ? signedMoney(summary.net) : "—"}</strong></div>
      <div><small>Fees paid</small><strong>${trades.length ? money(summary.fees) : "—"}</strong></div>
      <div><small>Win rate</small><strong>${trades.length ? percent(summary.wins / trades.length) : "—"}</strong></div>
      <div><small>Best and worst trades</small><strong>${highlight(summary.best)}</strong><span>${highlight(summary.worst)}</span></div>
    </div>
    ${rows || `<p class="paper-empty">${paper.recent.length ? "No closed trades match these filters." : "Closed trades will appear here with their fills, fees, and net results."}</p>`}
  </section>`;
}

function exportPaperCsv() {
  if (!paperState) return;
  const trades = filteredPaperTrades(paperState);
  if (!trades.length) return;
  const label = ["market", "horizon", "side", "opened_at_utc", "closed_at_utc", "entry_price", "exit_price", "fees_usd", "net_pnl_usd"];
  const csvField = value => `"${String(value ?? "").replaceAll('"', '""')}"`;
  const rows = trades.map(trade => [trade.market, trade.horizon, trade.side > 0 ? "long" : "short",
    new Date(trade.at).toISOString(), new Date(trade.closed).toISOString(), trade.entry, trade.exit,
    trade.entryFee + trade.exitFee, trade.profit]);
  const csv = [label, ...rows].map(row => row.map(csvField).join(",")).join("\r\n") + "\r\n";
  if (native) {
    native.savePaperCsv(csv);
    return;
  }
  const link = document.createElement("a");
  const url = URL.createObjectURL(new Blob([csv], {type:"text/csv;charset=utf-8"}));
  link.href = url;
  link.download = "SignalLab-paper-trades.csv";
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function renderForwardTest(paper) {
  const forward = paper.forward;
  if (paper.demo) return `<section class="panel large-panel"><div class="toolbar"><div><h2>Live forward test</h2>
    <p>Switch to live prices to start collecting forecasts and their outcomes.</p></div>
    <button class="primary-button" type="button" data-action="mode" data-mode="live">Use live prices</button></div></section>`;
  if (!forward || forward.readable === false) return `<section class="panel large-panel">
    ${blank("Forward test unavailable", "The saved forward test could not be reached.", "query_stats")}</section>`;

  const {all, groups, recent, model, momentum, start} = forward;
  const key = row => `${row.market}/${row.horizon}`;
  const group = groups.find(row => key(row) === forwardGroup);
  const score = group || all;
  const formatError = value => Number.isFinite(value) ? `${(100 * value).toFixed(2)}%` : "—";
  const date = new Intl.DateTimeFormat([], {dateStyle:"medium"});
  const row = (name, book) => `<tr><th scope="row">${name}</th><td><strong>${money(book.equity)}</strong>
    <small>${book.realised >= 0 ? "+" : "−"}${money(Math.abs(book.realised))} realized</small></td>
    <td>${book.trades} closed<small>${book.open} open</small></td><td>${formatError(book.drawdown)}</td></tr>`;
  const outcomes = recent.filter(item => !group || key(item) === forwardGroup).slice(0, 8).map(item => `<div class="paper-row">
    <div><strong>${escapeText(item.market)} · ${escapeText(item.label)}</strong><small>${timestamp.format(item.target)}</small></div>
    <div><strong>${money(item.predicted)} → ${money(item.actual)}</strong><small>Model estimate → target close</small></div>
    <div><strong>${item.entry ? money(item.entry.price) : "No price"}</strong><small>${item.entry ? `${item.entry.quote ? "Quote" : "Candle price"} · ${clock.format(item.entry.at)}` : "No simulated entry"}</small></div>
  </div>`).join("");
  const status = !connected || unreachable ? "Offline · Saved results" : forward.saving ? "Saving results" :
    all.scored ? `Collecting since ${date.format(forward.since)}` : "Waiting for the first completed forecast";
  return `<section class="panel large-panel forward-test"><div class="toolbar"><div><h2>Live forward test</h2><p>${status}</p></div></div>
    <table class="forward-table"><thead><tr><th scope="col">Strategy</th><th scope="col">Balance</th>
      <th scope="col">Trades</th><th scope="col">Max drawdown</th></tr></thead><tbody>
      ${row("Signal Lab", model)}${row("Momentum", momentum)}${row("Cash", {equity:start, realised:0, trades:0, open:0, drawdown:0})}
    </tbody></table>
    <div class="toolbar"><div><h3>Test balances over time</h3><p id="forward-chart-detail">All markets · Both strategies start with ${money(start)} in virtual cash.</p></div></div>
    <canvas id="forward-chart" class="paper-chart" role="img" aria-label="Virtual balances for Signal Lab, momentum, and cash"></canvas>
    <div class="paper-legend"><span>Signal Lab</span><span>Momentum</span><span>Cash</span></div>
    <details><summary>How the test fills trades</summary><p>The test scores the return model’s original estimate. Both strategies use the first eligible price the app sees after issuance, with the same fees, spread, slippage and position limits. Momentum projects the move over the five candles before the forecast. Cash stays at the starting balance. The test collects results while the regular paper account waits or is paused.</p></details>
  </section>
  <section class="panel large-panel forward-test"><div class="toolbar"><div><h2>Forecast error</h2><p>Average error on the same target closes. Lower is better.</p></div>
    <select id="forward-group" class="filter" aria-label="Forward test market and horizon">
      <option value="all">All markets and horizons</option>${groups.map(item => `<option value="${escapeText(key(item))}"${group && key(item) === forwardGroup ? " selected" : ""}>${escapeText(item.market)} · ${escapeText(item.label)}</option>`).join("")}
    </select></div>
    <div class="validation-cards">
      <div><small>Signal Lab</small><strong>${formatError(score.modelMae)}</strong><span>${Number.isFinite(score.coverage) ? `${percent(score.coverage)} landed inside its range` : "Awaiting target closes"}</span></div>
      <div><small>Flat price</small><strong>${formatError(score.flatMae)}</strong></div>
      <div><small>Momentum</small><strong>${formatError(score.momentumMae)}</strong></div>
      <div><small>Matched forecasts</small><strong>${score.scored}</strong><span>${score.pending} pending · ${score.missing} missing closes · ${score.noEntry} without an entry price</span></div>
    </div>
    <h3>Recent target closes</h3>${outcomes || '<p class="paper-empty">Newly settled forecasts will appear here.</p>'}
  </section>`;
}

function renderPaperAudit(audit) {
  if (!audit?.validated) return `<section class="panel large-panel"><h2>Historical strategy test</h2>
    <p class="batch-note">Waiting for enough saved candles to test the strategy on a later block of data.</p></section>`;
  const dates = audit.end > audit.start ? `${timestamp.format(audit.start)} – ${timestamp.format(audit.end)}` :
    "The qualifying horizons have no shared test period";
  const value = amount => Number.isFinite(amount) ? money(amount) : "—";
  return `<section class="panel large-panel"><div class="toolbar"><div><h2>Historical strategy test</h2>
    <p class="batch-note">${dates} · ${audit.passed ? "Strategy cleared the entry gate" : "Paper entries stay blocked"}</p></div></div>
    <div class="validation-cards">
      <div><small>Simulated ending balance</small><strong>${money(audit.equity)}</strong><span>${audit.trades} closed · ${audit.candidates} eligible entry signals</span></div>
      <div><small>Starting cash</small><strong>${money(audit.cash)}</strong><span>${percent(audit.drawdown)} max drawdown at recorded marks</span></div>
      <div><small>Buy-and-hold after costs</small><strong>${value(audit.stockBenchmark)} SPY</strong><span>${value(audit.cryptoBenchmark)} Bitcoin</span></div>
      <div><small>Qualified horizons</small><strong>${audit.qualified} of ${audit.validated}</strong><span>Selected before the later test</span></div>
    </div>
    <p class="batch-note">${audit.qualified ? "The strategy needs at least 16 completed trades and must beat cash and each benchmark for the markets it trades." :
      "The benchmark balances cover the longest available later test. No horizon qualified for that strategy replay."} Historical fills use archived candle prices and modeled costs.</p>
  </section>`;
}

function renderPaperChart() {
  const isForward = paperView === "forward";
  const canvas = byId(isForward ? "forward-chart" : "paper-chart");
  const book = isForward ? paperState?.forward : paperState;
  if (!canvas || !book) return;
  const now = Date.now();
  const from = isForward || paperPeriod === "all" ? 0 : now - (paperPeriod === "1d" ? 1 : 7) * day;
  const data = book.curve.filter(point => point[0] >= from);
  if (!data.length) data.push([Math.max(from, book.since), book.start, book.start]);
  const last = data.at(-1);
  if (last[0] < now) data.push(isForward ? [now, book.model.equity, book.momentum.equity] : [now, book.equity, book.benchmark]);
  const {context, width, height} = canvasContext(canvas);
  const min = Math.min(book.start, ...data.flatMap(point => point.slice(1)));
  const max = Math.max(book.start, ...data.flatMap(point => point.slice(1)));
  const span = Math.max(0.50, max - min);
  const low = min - span * 0.2, high = max + span * 0.2;
  const left = 50, right = width - 10, top = 12, bottom = height - 21;
  const xpos = at => left + (right - left) * (at - data[0][0]) / Math.max(1, data.at(-1)[0] - data[0][0]);
  const ypos = value => bottom - (value - low) / Math.max(0.25, high - low) * (bottom - top);
  context.font = "10px Manrope, sans-serif";
  context.fillStyle = "#62677b";
  for (const value of [low, (low + high) / 2, high]) {
    const y = ypos(value);
    context.fillText(money(value), 2, y + 3);
    context.strokeStyle = "#e7e9f2";
    context.beginPath();
    context.moveTo(left, y);
    context.lineTo(right, y);
    context.stroke();
  }
  const line = (column, color, width, dash) => {
    context.beginPath();
    context.setLineDash(dash);
    for (const [index, point] of data.entries()) {
      const x = xpos(point[0]), y = ypos(column ? point[column] : book.start);
      if (index === 0) context.moveTo(x, y); else context.lineTo(x, y);
    }
    context.strokeStyle = color;
    context.lineWidth = width;
    context.stroke();
  };
  line(0, "#99a1b3", 1.2, [3, 4]);
  line(2, "#aa7426", 1.5, [4, 4]);
  line(1, "#5e46d0", 2.6, []);
  context.textAlign = "left";
  context.fillText(monthDay.format(data[0][0]), left, height - 4);
  context.textAlign = "right";
  context.fillText("Now", right, height - 4);
  const detail = byId(isForward ? "forward-chart-detail" : "paper-chart-detail");
  canvas.onpointermove = event => {
    const rect = canvas.getBoundingClientRect();
    const x = event.clientX - rect.left;
    const point = data.reduce((best, candidate) => Math.abs(xpos(candidate[0]) - x) < Math.abs(xpos(best[0]) - x) ? candidate : best, data[0]);
    detail.textContent = isForward ? `${timestamp.format(point[0])} · Signal Lab ${money(point[1])} · Momentum ${money(point[2])}` :
      `${timestamp.format(point[0])} · ${money(point[1])}`;
  };
}

async function readPaper(toggle) {
  if (paperPending) return;
  paperPending = true;
  const requestedMode = mode;
  try {
    if (native) {
      if (toggle != null && !native.setPaperEnabled(toggle)) throw new Error("Account unavailable");
      paperState = JSON.parse(native.paperStatus(requestedMode === "demo"));
    } else {
      const response = await fetch(toggle == null ? `api/paper?mode=${requestedMode}` : `api/paper?enabled=${toggle ? 1 : 0}`,
        toggle == null ? {cache:"no-store"} : {method:"POST", headers:{"Content-Type":"application/json"}});
      if (!response.ok) throw new Error("Account unavailable");
      const next = await response.json();
      if (mode !== requestedMode) return;
      paperState = next;
    }
    if (route === "paper" && !document.activeElement?.matches("#forward-group, #recap-market, #recap-side, #recap-result")) render();
  } catch {
    if (toggle != null || !paperState) showToast("The paper account could not be reached.");
  } finally {
    paperPending = false;
    if (route === "paper" && mode !== requestedMode) readPaper();
  }
}

function renderModel() {
  const tabs = `<div class="segment model-tabs" role="group" aria-label="Model view">${[
    ["training", "Live training"], ["validation", "Validation"], ["history", "Forecast history"],
    ["saved", "Saved forecasts"], ["challenge", "Guess the close"]].map(([key, label]) =>
      `<button type="button" data-action="model-tab" data-tab="${key}" aria-pressed="${modelTab === key}">${label}</button>`).join("")}</div>`;
  if (modelTab === "validation") return tabs + renderValidation();
  if (modelTab === "saved") return tabs + renderSavedForecasts();
  if (modelTab === "challenge") return tabs + renderChallenge();
  const assets = state.markets.filter((asset) => modelFilter === "all" || asset.symbol === modelFilter);
  if (modelTab === "training") return tabs + renderTraining(state.markets);
  const choices = assets.flatMap(horizonChoices);
  const labels = new Map(choices.map((item) => [item.id, item.label]));
  const chosen = modelHorizon === "all" || labels.has(modelHorizon) ? modelHorizon : "all";
  const summary = choices.filter((item) => chosen === "all" || item.id === chosen).reduce((acc, item) => {
    const score = item.stats.resolved;
    acc.total += score.total;
    acc.hits += score.hits;
    acc.error += score.error;
    acc.priceSamples += item.stats.priceSamples || 0;
    acc.priceError += item.stats.priceError || 0;
    return acc;
  }, { total: 0, hits: 0, error: 0, priceSamples: 0, priceError: 0 });
  const history = assets.flatMap((asset) => asset.history.map((item) => ({ ...item, symbol: asset.symbol })))
    .sort((a, b) => b.issued - a.issued || a.symbol.localeCompare(b.symbol));
  const visible = history.filter((item) => (outcomeFilter === "all" || item.status === outcomeFilter)
    && (chosen === "all" || chosen === item.horizon)).slice(0, 100);
  const options = [["all", "All outcomes"], ["pending", "Pending"], ["correct", "Correct"], ["missed", "Incorrect"], ["flat", "Flat"], ["unavailable", "Unscored"]];
  return tabs + `<div class="model-summary">
    ${metric("insights", summary.total ? percent(summary.hits / summary.total) : "—", "Directional accuracy", "All scored forecasts, including withheld calls")}
    ${metric("check", summary.total, "Scored forecasts", "Settled forecasts that updated the model")}
    ${metric("psychology", summary.total ? (summary.error / summary.total).toFixed(3) : "—", "Brier score", "50–50 odds score 0.250. Lower is better.")}
    ${metric("query_stats", summary.priceSamples ? `${(100 * summary.priceError / summary.priceSamples).toFixed(2)}%` : "—",
      "Average close error", `Based on ${summary.priceSamples} evaluated price estimates`)}
  </div>
  <section class="panel large-panel"><div class="toolbar"><h2>Forecast history</h2><div class="filters">
    ${selectMarkets("model-filter", modelFilter)}
    <select class="filter" id="model-horizon" aria-label="Filter by forecast horizon"><option value="all">All horizons</option>
      ${Array.from(labels, ([id, label]) => `<option value="${escapeText(id)}"${id === chosen ? " selected" : ""}>${escapeText(label)}</option>`).join("")}</select>
    <select class="filter" id="outcome-filter" aria-label="Filter by outcome">${options.map(([value, label]) =>
      `<option value="${value}"${value === outcomeFilter ? " selected" : ""}>${label}</option>`).join("")}</select>
  </div></div>
  <div class="history-list">${visible.length ? visible.map(historyRow).join("") : blank("No matching forecasts", "New forecasts will appear here.", "schedule")}</div>
  </section>
  <section class="panel large-panel settings-panel"><h2>Historical validation</h2>
    <p class="learn-note">Walk-forward checks measure how the model performed on earlier periods using only the data available at each check.</p>
    ${assets.flatMap((asset) => horizonChoices(asset).filter((item) => chosen === "all" || item.id === chosen).map((item) => {
      const validation = item.stats.validation;
      const accuracy = validation.total ? `${percent(validation.hits / validation.total)} walk-forward accuracy` : "Waiting for sufficient history";
      return `<div class="setting-row"><div><strong>${asset.symbol} · ${escapeText(item.label)}</strong><p>${accuracy}</p></div><span class="tag neutral">${validation.total} checks</span></div>`;
    })).join("")}
  </section>`;
}

function validationSelection() {
  const asset = market(modelFilter) || market(selected) || state.markets[0];
  const choices = horizonChoices(asset);
  const horizon = choices.find(item => item.id === modelHorizon) || horizonView(asset);
  return {asset, choices, horizon};
}

function renderValidation() {
  const {asset, choices, horizon} = validationSelection();
  const quality = horizon.quality || {};
  const live = quality.live || {}, history = quality.historical || {}, test = quality.audit;
  const error = value => Number.isFinite(value) ? value.toFixed(3) : "—";
  const minimum = live.minimumChecks || history.minimumChecks || 42;
  const liveUsed = quality.gateUsesLive ?? (live.count >= minimum);
  const evidenceName = mode === "demo" && liveUsed ? "sample replay" : liveUsed ? "live" : "historical";
  const gateEvidence = liveUsed ? live : history;
  const gate = gateEvidence.threshold;
  const qualified = Number.isFinite(gate);
  const count = gateEvidence.count || 0;
  const gateLabel = qualified ? cutoffText(gate) : count >= minimum ? "No threshold qualified" : "Gathering evidence";
  const gateDetail = qualified ? `${count} nonoverlapping ${evidenceName} checks` :
    count >= minimum ? `${count} ${evidenceName} checks did not verify a reliable call threshold.` :
    `${count} of at least ${minimum} nonoverlapping ${evidenceName} checks.`;
  return `<section class="panel large-panel validation-panel">
    <div class="toolbar"><div><h2>Confidence calibration</h2><p>Forecast probability versus the share of closes that rose.</p></div>
      <div class="filters">${selectMarkets("validation-market", asset.symbol)}
        <select class="filter" id="validation-horizon" aria-label="Validation horizon">${choices.map(item =>
          `<option value="${escapeText(item.id)}"${item.id === horizon.id ? " selected" : ""}>${escapeText(item.label)}</option>`).join("")}</select></div></div>
    <canvas id="calibration-chart" class="calibration-chart" role="img" aria-label="Calibration graph of archived and live predictions"></canvas>
    <div class="paper-legend calibration-legend"><span>${mode === "demo" ? "Sample replay" : "Live"} · ${live.count || 0}</span><span>Walk-forward · ${history.count || 0}</span><span>Perfect calibration</span></div>
    <div class="validation-cards">
      <div><small>Signal threshold</small><strong>${gateLabel}</strong><span>${gateDetail}</span></div>
      <div><small>${mode === "demo" ? "Sample" : "Live"} 80% range coverage</small><strong>${Number.isFinite(live.coverage) ? `${percent(live.coverage)} · ${live.rangeCount}` : "Waiting for outcomes"}</strong></div>
      <div><small>Recent ${mode === "demo" ? "sample" : "live"} Brier error</small><strong>${error(live.recent)}</strong>${live.drift ? "<span>Higher than earlier results</span>" : ""}</div>
      <div><small>Frozen test Brier error</small><strong>${error(test?.model)}</strong><span>${test?.checks || 0} untouched test windows</span></div>
    </div>
    <p class="batch-note">${test?.cutoff ? `Frozen model cutoff ${timestamp.format(test.cutoff)} · Test through ${timestamp.format(test.end)}` :
      mode === "demo" ? "Sample replay uses generated prices and outcomes." :
      "A frozen test runs once this horizon has enough historical candles."}</p>
  </section>${renderLiveExperience(quality.experience)}${renderReturnValidation(horizon)}`;
}

function renderLiveExperience(experience) {
  const count = experience?.checks || 0;
  const minimum = experience?.minimumChecks || 24;
  const status = experience?.usingAdapted ? "Live-trained model contributing to forecasts" :
    count < minimum ? `Comparing issued odds on new outcomes · ${count} of at least ${minimum} checks` :
    "The live-trained model is still being tested against the current forecast";
  const error = value => Number.isFinite(value) ? value.toFixed(3) : "—";
  const latest = Number.isFinite(experience?.before) && Number.isFinite(experience?.after) ?
    `${(experience.before * 100).toFixed(1)}% → ${(experience.after * 100).toFixed(1)}% up` : "Waiting for an outcome";
  return `<section class="panel large-panel validation-panel"><div class="toolbar"><div>
    <h2>Learning from live outcomes</h2><p>${status}</p></div></div>
    <div class="validation-cards">
      <div><small>Live outcomes used</small><strong>${(experience?.lessons || 0).toLocaleString()}</strong>
        <span>${experience?.through ? `Last trained through ${timestamp.format(experience.through)}` : "Waiting for a complete live window"}</span></div>
      <div><small>Odds before and after the latest lesson</small><strong>${latest}</strong><span>Same chart inputs</span></div>
      <div><small>Current forecast Brier</small><strong>${error(experience?.incumbent)}</strong><span>${count} matched checks</span></div>
      <div><small>Live-trained forecast Brier</small><strong>${error(experience?.adapted)}</strong><span>50–50 odds score 0.250</span></div>
    </div>
    <p class="batch-note">The test scores both forecasts before the model learns the outcome. Each scored window covers a separate price move.</p>
  </section>`;
}

function renderReturnValidation(horizon) {
  const model = horizon.returnModel;
  if (!model) return "";
  const test = model.verification, qualifier = model.qualification, live = model.live;
  const ratio = value => Number.isFinite(value) ? `${(100 * value).toFixed(3)}%` : "—";
  const balance = x => Number.isFinite(x) ? money(x) : "—";
  const latest = horizon.forecast?.netReturn;
  const summary = model.supported === false ? "One-minute candles cannot verify a fill within a one-minute forecast. Automatic entries require finer data." :
    !test ? "Waiting for enough fillable windows for both dated tests." :
    `${model.qualified ? "Qualified in the earlier test" : "Did not qualify in the earlier test"} · Later test ${timestamp.format(test.start)} – ${timestamp.format(test.end)}`;
  return `<section class="panel large-panel validation-panel"><div class="toolbar"><div><h2>Return and price estimates</h2><p>${summary}</p></div></div>
    <div class="validation-cards">
      <div><small>Trade returns used to learn</small><strong>${(model.labels || 0).toLocaleString()}</strong><span>${latest ? `Latest model close ${money(latest.close)} · ${money(latest.low)}–${money(latest.high)}` : "Waiting for a learned price estimate"}</span></div>
      <div><small>Later test return error</small><strong>${ratio(test?.mae)}</strong><span>${ratio(test?.flatMae)} flat baseline · ${test?.windows || 0} scored</span></div>
      <div><small>Earlier qualification</small><strong>${balance(qualifier?.equity)}</strong><span>${qualifier?.trades || 0} trades · ${balance(qualifier?.benchmark)} buy-and-hold</span></div>
      <div><small>Live mean price error</small><strong>${ratio(live?.mae)}</strong><span>${ratio(live?.flatMae)} no-change baseline · ${live?.windows || 0} scored</span></div>
    </div>
    ${test ? `<p class="batch-note">Later test range coverage ${percent(test.coverage)} · Positions opened in ${test.trades} of ${test.windows} scored windows. The trading model used only data before either test.</p>` : ""}
  </section>`;
}

function renderCalibrationChart() {
  const canvas = byId("calibration-chart");
  if (!canvas) return;
  const {context, width, height} = canvasContext(canvas);
  const {horizon} = validationSelection();
  const left = 44, right = width - 16, top = 11, bottom = height - 29;
  const x = probability => left + probability * (right - left);
  const y = probability => bottom - probability * (bottom - top);
  context.font = "10px Manrope, sans-serif";
  context.fillStyle = "#666b82";
  for (const value of [0, .25, .5, .75, 1]) {
    context.fillText(percent(value), 5, y(value) + 3);
    context.textAlign = "center";
    context.fillText(percent(value), x(value), height - 8);
    context.textAlign = "left";
    context.strokeStyle = "#eaeaf1";
    context.beginPath();
    context.moveTo(left, y(value));
    context.lineTo(right, y(value));
    context.stroke();
  }
  context.setLineDash([4,4]);
  context.strokeStyle = "#8f97ac";
  context.beginPath(); context.moveTo(left, bottom); context.lineTo(right, top); context.stroke();
  context.setLineDash([]);
  for (const [period, color] of [["historical", "#aa7426"], ["live", "#5e46d0"]]) {
    for (const bucket of horizon.quality?.[period]?.buckets || []) {
      context.fillStyle = color;
      context.beginPath();
      context.arc(x(bucket.forecast), y(bucket.actual), Math.min(8, 2 + Math.sqrt(bucket.n) / 2), 0, 2 * Math.PI);
      context.fill();
    }
  }
}

function renderTraining(assets) {
  const total = assets.reduce((sum, asset) => {
    sum.candles += asset.training?.candles || 0;
    sum.candles += asset.training?.minuteCandles || 0;
    sum.candles += asset.training?.dailyCandles || 0;
    for (const horizon of horizonChoices(asset)) {
      const training = horizon.training || {};
      sum.examples += training.examples || 0;
      sum.lessons += training.uniqueLessons || 0;
      sum.last = Math.max(sum.last, training.lastAt || 0);
    }
    return sum;
  }, { candles: 0, examples: 0, lessons: 0, last: 0 });
  const number = (value) => (value || 0).toLocaleString();
  const session = native?.continuousTraining?.() === true;
  const always = native?.keepTraining?.() === true;
  const status = state.training ? "Training now" : session ? "On-device background training active" :
    always ? "Scheduled background training active" :
    total.last ? `Last batch ${relative(total.last).toLowerCase()}` : "Ready for a batch";
  const train = mode === "demo" ? '<button class="primary-button" type="button" data-action="mode" data-mode="live">Use live training</button>' :
    `<button class="primary-button" type="button" data-action="train"${state.training ? " disabled" : ""}>${icon("bolt")}Train now</button>`;
  const dataActions = native ?
    '<button class="text-button" type="button" data-action="export-training">Download data</button><button class="text-button" type="button" data-action="import-training">Import data</button>' :
    '<a class="text-button" href="api/training-data" download>Download data</a><button class="text-button" type="button" data-action="import-training">Import data</button><input type="file" id="training-file" accept=".json,application/json" hidden>';
  return `<section class="panel large-panel training-card">
    <div class="toolbar"><div><h2>Historical training</h2><p class="training-status"><span class="feed-dot ${state.training || session ? "good" : "idle"}"></span>${status}</p></div>${train}</div>
    ${mode === "live" ? `<div class="batch-monitor" id="batch-monitor">
      <div class="batch-head"><div><h3>Live training</h3><p id="batch-stage" role="status">Waiting for a batch</p></div><strong id="batch-count">—</strong></div>
      <progress id="batch-progress" value="0" max="1" aria-label="Batch progress"></progress>
      <div class="training-live-counts">
        <div><strong id="batch-trained">0</strong><span>Direction training windows</span></div>
        <div><strong id="batch-returns">0</strong><span>Trade returns learned</span></div>
        <div><strong id="batch-scored">0</strong><span>Blind trials scored</span></div>
        <div><strong id="batch-skipped">0</strong><span>Trial starts skipped</span></div>
      </div>
      <p class="batch-note" id="batch-timing"></p>
      <div id="replay-trial" class="replay-trial" hidden>
        <div class="batch-head"><h3>Blind trial explorer</h3><span id="trial-market"></span></div>
        <label class="trial-picker"><span>Trial</span><select class="filter" id="training-trial" aria-label="Training trial">
          <option value="">Follow live</option></select></label>
        <div class="trial-values">
          <div><small>Input cutoff</small><strong id="trial-inputs"></strong><span id="trial-news"></span></div>
          <div><small>Before reveal</small><strong id="trial-guess"></strong><span id="trial-change"></span></div>
          <div><small>Actual close</small><strong id="trial-answer"></strong><span id="trial-target"></span></div>
        </div>
        <canvas id="trial-chart" role="img" aria-label="Known historical prices and the revealed close"></canvas>
        <div class="chart-key"><span><i></i>Known candle history</span><span><i></i>Revealed outcome</span></div>
        <details class="trial-decision" id="training-decision"${openedDetails.has("training-decision") ? " open" : ""}>
          <summary>How the model made this guess</summary>
          <div class="trial-decision-grid">
            <div><h4>Model votes</h4><div id="trial-votes"></div></div>
            <div><h4>Price and volume inputs</h4><div id="trial-factors"></div></div>
          </div>
          <p id="trial-update"></p>
        </details>
      </div>
      <div class="batch-plot-head"><h3>Probability error</h3><span>Lower is better</span></div>
      <div class="batch-lanes">
        <div><span><i class="adaptive-line"></i>Adaptive</span><strong id="batch-error">—</strong></div>
        <div><span><i class="legacy-line"></i>Original</span><strong id="batch-legacy">—</strong></div>
        <div><span><i class="baseline-line"></i>Recent up rate</span><strong id="batch-baseline">—</strong></div>
      </div>
      <canvas id="batch-chart" role="img" aria-label="Cumulative probability error comparing the adaptive model, original model and recent up rate"></canvas>
      <p class="batch-note">All three make guesses before each close is revealed. The dashed line is the error of guessing 50–50.</p>
      <details class="training-breakdown batch-activity" id="batch-activity"${openedDetails.has("batch-activity") ? " open" : ""} hidden>
        <summary>Batch by market and horizon</summary><div id="batch-runs"></div>
      </details>
    </div>` : ""}
    <div class="training-totals">
      <div><strong>${number(total.candles)}</strong><span>Saved candles</span></div>
      <div><strong>${number(total.examples)}</strong><span>Replay trials across runs</span></div>
      <div><strong>${number(total.lessons)}</strong><span>Windows in current models</span></div>
    </div>
    <p class="batch-note">Replay totals include reused candles across horizons and rebuilds. See Validation for forecast results.</p>
    <p class="training-note">${escapeText(state.trainingNote || "Train with saved candles. Progress resumes where the last batch ended.")}</p>
    <details class="training-breakdown" id="training-coverage"${openedDetails.has("training-coverage") ? " open" : ""}>
      <summary>Data readiness</summary>
      <div class="training-readiness">
        <p>Training resumes when new complete candles arrive. A chart can teach more than one horizon, so the chart count is per horizon.</p>
        ${mode === "live" ? `<div>
          <button class="text-button" type="button" data-action="sync-training"${!connected || state.refreshing || state.minuteRefreshing ? " disabled" : ""}>${icon("sync")}Sync source data</button>
          <button class="text-button" type="button" data-action="replay-history"${state.training ? " disabled" : ""}>${icon("replay")}Replay saved history</button>
        </div>` : ""}
      </div>
      ${assets.flatMap(asset => horizonChoices(asset).map(item => {
        const coverage = item.coverage || {};
        const note = coverage.trainedThrough ? `Last learned from ${timestamp.format(coverage.trainedThrough)}` :
          coverage.latest ? `Newest candle ${timestamp.format(coverage.latest)}` : "Waiting for source data";
        return `<div class="training-market"><strong>${asset.symbol} · ${escapeText(item.label)}</strong>
          <span>${number(coverage.candles)} candles<small>${note}</small>
          ${coverage.earliest ? `<small>Archive starts ${timestamp.format(coverage.earliest)}</small>` : ""}</span>
          <span class="readiness-status">${readinessLabel(coverage.status)}</span></div>`;
      })).join("")}
    </details>
    <details class="training-breakdown" id="training-comparison"${openedDetails.has("training-comparison") ? " open" : ""}><summary>Training by market and horizon</summary>${assets.flatMap((asset) => horizonChoices(asset).map((item) => {
      const training = item.training || {};
      const adaptive = item.adaptive || {};
      const history = adaptive.history || {};
      const live = adaptive.live || {};
      return `<div class="training-market"><strong>${asset.symbol} · ${escapeText(item.label)}</strong>
        <span>${number(training.uniqueLessons)} lessons · ${history.checks || 0} historical / ${live.checks || 0} live checks
        ${history.checks ? `<small>Historical error · ${history.model.toFixed(3)} adaptive / ${history.legacy.toFixed(3)} original / ${history.baseline.toFixed(3)} up rate</small>` : ""}
        ${training.candidatePending ? `<small>Candidate held for validation · ${training.shadowChecks || 0}/36 paired forward checks${Number.isFinite(training.candidateBrier) ? ` · Brier ${training.candidateBrier.toFixed(3)} vs ${training.championBrier.toFixed(3)} incumbent` : ""}</small>` : ""}
        ${live.checks ? `<small>Live error · ${live.model.toFixed(3)} adaptive / ${live.legacy.toFixed(3)} original / ${live.baseline.toFixed(3)} up rate</small>` : ""}</span>
        <span>${adaptive.influence > 0 ? `${percent(adaptive.influence)} ${trainingMethods[adaptive.method]}` : "Original model"}</span></div>`;
    })).join("")}</details>
    <div class="training-actions"><div><strong>Training data</strong><small>Historical candles in JSON</small></div><div>${dataActions}</div></div>
  </section>`;
}

function readinessLabel(status) {
  return ({ trained: "Trained", ready: "Ready to train", "caught-up": "Caught up", gaps: "History gaps",
    flat: "No price changes", insufficient: "Need more candles", running: "Training" })[status] || "Waiting for data";
}

function metric(glyph, value, label, detail) {
  return `<section class="panel metric">${icon(glyph)}<strong>${value}</strong><h2>${label}</h2><p>${detail}</p></section>`;
}

function historyRow(item) {
  const direction = neutralForecast(item) ? "No clear call" : item.probability >= .5 ? "Upside" : "Downside";
  const outcome = item.status === "correct" ? "positive" : item.status === "missed" ? "negative" : "neutral";
  return `<div class="history-row">
    <div class="watch-asset">${assetMark(item.symbol)}<div><strong>${item.symbol}</strong><small>${escapeText(item.horizonLabel || "")} · ${timestamp.format(item.issued)}</small></div></div>
    <div><strong>${direction}${neutralForecast(item) ? "" : ` · ${confidence(item)}`}</strong><small>${Number.isFinite(item.estimate) ? `Est. ${money(item.estimate)}` : `From ${money(item.price)}`}</small></div>
    <div><strong>${item.actual ? money(item.actual) : "—"}</strong><small>${timestamp.format(item.target)}</small></div>
    <div class="history-actions"><span class="result-chip ${outcome}">${resultText(item.status)}</span>${saveForecastButton(item, true)}</div>
  </div>`;
}

function forecastKey(item) {
  return `${item.symbol}:${item.horizon}:${item.reference}:${item.issued}`;
}

function readSavedForecasts(source) {
  const rows = stored(`bookmarks-${source}`, []);
  if (!Array.isArray(rows)) return [];
  return rows.filter(item => item && symbols.includes(item.symbol) && /^[a-z0-9]+$/.test(item.horizon) &&
    [item.reference, item.issued, item.target, item.probability, item.price].every(Number.isFinite)).slice(0, 50);
}

function saveForecastButton(item, compact = false) {
  if (!Number.isFinite(item.reference) || !Number.isFinite(item.issued)) return "";
  const key = forecastKey(item);
  const saved = savedForecasts[mode].some(row => forecastKey(row) === key);
  const title = saved ? "Open saved forecasts" : "Save forecast";
  return `<button type="button" class="${compact ? "text-button history-save" : "forecast-save"}"
    data-action="save-forecast" data-key="${escapeText(key)}" aria-label="${title}" title="${title}">
    ${icon(saved ? "bookmark" : "bookmark_add")}${compact ? "" : saved ? "Saved forecast" : "Save forecast"}</button>`;
}

function saveForecast(key) {
  const rows = savedForecasts[mode];
  if (rows.some(item => forecastKey(item) === key)) {
    openSavedForecasts();
    return;
  }
  if (rows.length >= 50) {
    showToast("You have 50 saved forecasts in this mode. Remove one to make room.");
    return;
  }
  const asset = market(key.split(":")[0]);
  const forecasts = asset ? [...horizonChoices(asset).filter(item => item.forecast).map(item =>
    ({...item.forecast, horizon:item.id, horizonLabel:item.label})), ...asset.history] : [];
  const source = forecasts.find(item => forecastKey({...item, symbol:asset.symbol}) === key);
  if (!source) return;
  const {horizon, horizonLabel, reference, issued, target, probability, price, signal, status, actual} = source;
  rows.unshift({symbol:asset.symbol, horizon, horizonLabel, reference, issued, target, probability, price, signal, status, actual, note:""});
  remember(`bookmarks-${mode}`, rows);
  render();
  screen.querySelector(`[data-action="save-forecast"][data-key="${CSS.escape(key)}"]`)?.focus({preventScroll:true});
  showToast("Forecast saved in Model → Saved forecasts.");
}

function openSavedForecasts() {
  modelTab = "saved";
  if (route !== "model") location.hash = "model";
  else {
    render();
    syncSavedForecasts();
  }
}

function renderSavedForecasts() {
  const rows = savedForecasts[mode];
  const cards = rows.map(item => {
    const key = forecastKey(item);
    const status = item.status === "pending" && item.target <= Date.now() ?
      (item.notFound ? "Outcome unavailable" : "Awaiting close") : resultText(item.status);
    return `<article class="saved-forecast">
      <div class="saved-heading"><button type="button" class="text-button" data-action="open-forecast-market"
        data-symbol="${item.symbol}" data-horizon="${escapeText(item.horizon)}">${item.symbol} · ${escapeText(item.horizonLabel)} ${icon("chevron_right")}</button>
        <button type="button" class="text-button" data-action="remove-saved" data-key="${escapeText(key)}"
          aria-label="Remove saved ${item.symbol} forecast">${icon("delete")}</button></div>
      <div class="saved-numbers">
        <div><small>Original odds</small><strong>${oddsUp(item)}</strong><span>${neutralForecast(item) ? "Call withheld" : item.signal === "up" ? "Upside call" : "Downside call"}</span></div>
        <div><small>Target close</small><strong>${item.actual > 0 ? money(item.actual) : status}</strong>
          <span>${timestamp.format(item.target)}${item.actual > 0 ? ` · ${status}` : ""}</span></div>
      </div>
      <label class="saved-note-label"><span>Private note</span><textarea class="filter saved-note" data-key="${escapeText(key)}"
        maxlength="240" rows="2" aria-label="Private note for ${item.symbol}">${escapeText(item.note || "")}</textarea></label>
    </article>`;
  }).join("");
  return `<section class="panel large-panel"><div class="toolbar"><div><h2>Saved forecasts</h2>
    <p class="section-note">${rows.length} of 50 saved · ${mode === "demo" ? "Sample data" : "Live data"}</p></div></div>
    ${cards || blank("No saved forecasts", "Save a forecast from Overview or Forecast History to follow its outcome.", "bookmark")}</section>`;
}

async function syncSavedForecasts() {
  if (route !== "model" || modelTab !== "saved" || !savedForecasts[mode].length || !native && !connected) return;
  const source = mode;
  if (savedSync?.source === source) return;
  const request = {source};
  savedSync = request;
  const requested = savedForecasts[source].filter(row => row.status === "pending").map(forecastKey);
  if (!requested.length) {
    savedSync = null;
    return;
  }
  const keys = requested.join(",");
  try {
    let matches;
    if (native) {
      matches = JSON.parse(native.savedForecastOutcomes(source === "demo", keys));
    } else {
      const query = new URLSearchParams({mode:source, keys});
      const response = await fetch(`api/saved-forecasts?${query}`, {cache:"no-store"});
      if (!response.ok) return;
      matches = await response.json();
    }
    let changed = false;
    for (const row of savedForecasts[source]) {
      const key = forecastKey(row);
      if (!requested.includes(key)) continue;
      const outcome = matches[key];
      const missing = !outcome && row.target <= Date.now();
      if (Boolean(row.notFound) !== missing) {
        row.notFound = missing;
        changed = true;
      }
      if (outcome && (row.status !== outcome.status || row.actual !== outcome.actual)) {
        row.status = outcome.status;
        row.actual = outcome.actual;
        changed = true;
      }
    }
    if (!changed) return;
    remember(`bookmarks-${source}`, savedForecasts[source]);
    if (source === mode && route === "model" && modelTab === "saved" && !document.activeElement?.matches(".saved-note")) render();
  } catch {
    // The local forecast snapshot remains available when outcome lookup fails.
  } finally {
    if (savedSync === request) savedSync = null;
  }
}

function readPracticeScore(source) {
  const score = stored(`practice-${source}`, {});
  const count = value => Number.isInteger(value) && value >= 0 ? value : 0;
  return {correct:count(score.correct), attempts:count(score.attempts), draws:count(score.draws),
    streak:count(score.streak), best:count(score.best), last:typeof score.last === "string" ? score.last : ""};
}

function renderChallenge() {
  const asset = market(challengeMarket || selected) || state.markets[0];
  const score = practiceScores[mode];
  const result = challenge?.result;
  const subtitle = asset.kind === "crypto" ? "Hourly crypto closes" : "Regular-session stock closes";
  const metrics = `<div class="data-readings practice-metrics">
    <div><small>Correct guesses</small><strong>${score.correct} of ${score.attempts}</strong><span>${score.draws} draws</span></div>
    <div><small>Current streak</small><strong>${score.streak}</strong></div>
    <div><small>Best streak</small><strong>${score.best}</strong></div></div>`;
  const chart = challenge ? `<div class="challenge-round">
    <div class="challenge-caption"><span>20 saved closes · ${timestamp.format(challenge.points.at(-1)[0])}</span>
      <strong>${money(challenge.points.at(-1)[1])}</strong></div>
    <canvas id="challenge-chart" class="challenge-chart" role="img"
      aria-label="${result ? "Historical chart and revealed next close" : "Historical chart through the last known close"}"></canvas>
    ${result ? `<p class="challenge-result" role="status"><strong>${result === "draw" ? "Draw · Flat close" : result === "correct" ? "Correct" : "Missed"}</strong>
      <span>${timestamp.format(challenge.target[0])} · ${money(challenge.target[1])}</span></p>
      <button type="button" class="primary-button" id="challenge-next" data-action="challenge-start">Next round</button>` :
      `<div class="practice-actions"><button type="button" class="primary-button" data-action="challenge-answer" data-answer="up">${icon("arrow_upward")}Up</button>
        <button type="button" class="primary-button" data-action="challenge-answer" data-answer="down">${icon("arrow_downward")}Down</button></div>`}
  </div>` : `<p class="section-note" id="challenge-empty">Guess which way the next saved close moved.</p>
    <button type="button" class="primary-button" data-action="challenge-start">Start a round</button>`;
  return `<section class="panel large-panel practice-panel"><div class="toolbar"><div><h2>Guess the close</h2>
    <p class="section-note">Historical practice · ${subtitle}</p></div>
    ${filterMenu("challenge-market", "Practice market", Object.fromEntries(state.markets.map(item => [item.symbol, item.symbol])), asset.symbol)}</div>
    ${metrics}${chart}</section>`;
}

function startChallenge() {
  const asset = market(challengeMarket || selected) || state.markets[0];
  challengeMarket = asset.symbol;
  const bars = (asset.bars || []).filter(point => Number.isFinite(point[0]) && point[0] <= state.now && Number.isFinite(point[1]) && point[1] > 0);
  const candidates = [];
  for (let index = 20; index < bars.length; index++) {
    const history = bars.slice(index - 20, index + 1);
    if (history.some((point, i) => i > 0 && (point[0] <= history[i - 1][0] ||
        asset.kind === "crypto" && point[0] - history[i - 1][0] !== 3600_000))) continue;
    candidates.push(index);
  }
  if (!candidates.length) {
    challenge = null;
    render();
    byId("challenge-empty").textContent = "This market needs 21 saved closes for a round.";
    return;
  }
  const score = practiceScores[mode];
  const fresh = candidates.filter(index => `${asset.symbol}:${bars[index][0]}` !== score.last);
  const choices = fresh.length ? fresh : candidates;
  const target = choices[Math.floor(Math.random() * choices.length)];
  challenge = {key:`${asset.symbol}:${bars[target][0]}`, points:bars.slice(target - 20, target), target:bars[target], result:null};
  render();
  screen.querySelector('[data-action="challenge-answer"]')?.focus({preventScroll:true});
}

function answerChallenge(answer) {
  if (!challenge || challenge.result || !["up", "down"].includes(answer)) return;
  const previous = challenge.points.at(-1)[1];
  const next = challenge.target[1];
  const score = practiceScores[mode];
  if (previous === next) {
    challenge.result = "draw";
    score.draws++;
  } else {
    score.attempts++;
    const correct = (answer === "up") === (next > previous);
    challenge.result = correct ? "correct" : "missed";
    score.streak = correct ? score.streak + 1 : 0;
    if (correct) score.correct++;
    score.best = Math.max(score.best, score.streak);
  }
  score.last = challenge.key;
  remember(`practice-${mode}`, score);
  render();
  byId("challenge-next")?.focus({preventScroll:true});
}

function renderChallengeChart() {
  const canvas = byId("challenge-chart");
  if (!canvas || !challenge) return;
  const reference = challenge.points.at(-1)[1];
  const graph = challenge.points.map(point => (point[1] / reference - 1) * 100);
  drawTrialGraph(canvas, {reference, graph, revealed:challenge.result ? challenge.target[1] : null});
}

const FIRST_PARTY = new Set(["Federal Reserve", "SEC", "Apple Newsroom", "NVIDIA Newsroom", "Bureau of Labor Statistics",
  "Bureau of Economic Analysis", "European Central Bank", "Bank for International Settlements"]);

function renderNews() {
  const assets = state.markets.filter((asset) => newsFilter === "all" || asset.symbol === newsFilter);
  const unique = new Map();
  assets.flatMap((asset) => asset.news.map((item) => ({ ...item, symbol: asset.symbol })))
    .sort((a, b) => b.at - a.at).forEach((item) => {
      if (!unique.has(item.title)) unique.set(item.title, item);
    });
  const all = Array.from(unique.values());
  const items = all.filter(item => newsSource === "all" || (newsSource === "primary" && FIRST_PARTY.has(item.source))
    || (newsSource === "reporting" && !FIRST_PARTY.has(item.source)));
  const focus = newsFilter === "all" ? market(selected) || assets[0] : assets[0];
  const last = assets.reduce((latest, asset) => Math.max(latest, asset.newsCheckedAt || 0), 0);
  const status = mode === "demo" ? "Sample headlines" :
    !connected ? "Offline · Saved headlines" : state.newsRefreshing ? "Checking publishers…" :
      assets.every(asset => asset.newsUnavailable) ? "Feeds unavailable · Saved headlines" :
        last ? `Checked ${relative(last).toLowerCase()}` : "Waiting for a news check";
  return `<section class="panel large-panel feed-panel">
    <div class="toolbar"><div><h2>Latest headlines</h2><p class="news-check" role="status">${status}</p></div>
      <div class="filters">${selectMarkets("news-filter", newsFilter)}
      <select class="filter" id="news-source" aria-label="Filter by news source">${[
        ["all", "All sources"], ["primary", "Primary sources"], ["reporting", "Market reporting"]].map(([key, label]) =>
          `<option value="${key}"${newsSource === key ? " selected" : ""}>${label}</option>`).join("")}</select>
      <button class="primary-button" type="button" data-action="refresh-news"${mode === "live" && (state.newsRefreshing || !connected) ? " disabled" : ""}>${icon("refresh")}Refresh news</button></div>
    </div>
    ${items.length ? headlines(items) : blank("No recent eligible headlines", "Change the filters or refresh the feed.", "article")}
  </section>${focus ? newsImpact(focus) : ""}`;
}

function newsImpact(asset) {
  const impact = asset.newsImpact || {};
  const minute = asset.kind === "crypto";
  const returnValue = (value) => Number.isFinite(value) ? changeBadge(value, true) : '<span class="neutral">Pending</span>';
  const cells = horizonChoices(asset).map((horizon) => {
    const live = horizon.stats.newsScore || {};
    const replay = horizon.replayNewsScore || {};
    const paired = live.total ? live : replay;
    const priceError = paired.total ? (paired.priceError / paired.total).toFixed(3) : "—";
    const newsError = paired.total ? (paired.newsError / paired.total).toFixed(3) : "—";
    const label = live.total ? `${live.total} live` : replay.total ? `${replay.total} replay` : "Awaiting pairs";
    return `<div class="news-evidence-row"><strong>${escapeText(horizon.label)}</strong>
      <span>${priceError}</span><span>${newsError}</span><span>${label}</span>
      <span>${horizon.newsInfluence > 0 ? percent(horizon.newsInfluence) :
        live.total >= 8 * (horizon.bars || Number.parseInt(horizon.id, 10)) ? "Price only" : "Collecting evidence"}</span></div>`;
  }).join("");
  return `<section class="panel large-panel news-impact">
    <div class="toolbar"><div><h2>${escapeText(asset.name)} · News and market moves</h2>
      <p>Observed moves from the first completed close after each headline was captured.</p></div>
      <span class="tag neutral">${impact.tracked || 0} tracked</span></div>
    ${impact.items?.length ? `<div class="reaction-row ${minute ? "reaction-minutes" : ""} news-table-head">
       <span>Headline</span>${minute ? "<span>15 min</span>" : ""}<span>${escapeText(impact.shortLabel)}</span><span>${escapeText(impact.longLabel)}</span></div>
      ${impact.items.map(item => `<div class="reaction-row ${minute ? "reaction-minutes" : ""}"><div><strong>${escapeText(item.title)}</strong>
        <small>${escapeText(item.source)} · Captured ${relative(item.at).toLowerCase()}</small></div>
        ${minute ? `<span>${returnValue(item.minuteMove)}</span>` : ""}
        <span>${returnValue(item.shortMove)}</span><span>${returnValue(item.longMove)}</span></div>`).join("")}` :
      blank("Waiting for captured headlines", "Market moves will appear as target closes arrive.", "insights")}
  </section><section class="panel large-panel news-impact">
    <div class="toolbar"><div><h2>Does news help?</h2><p>Paired probability error on the same outcomes. Lower is better. Live pairs control the influence applied to forecasts.</p></div></div>
    <div class="news-evidence-row news-table-head"><span>Horizon</span><span>Price only</span><span>With news</span><span>Checks</span><span>Influence</span></div>
    ${cells}
  </section>`;
}

function renderSettings() {
  const minutes = native?.backgroundMinutes?.() || 0;
  const continuous = native?.continuousTraining?.() === true;
  const always = native?.keepTraining?.() === true;
  const lastTraining = native?.lastTrainingCycle?.() || 0;
  const feeds = mode === "live" ? state.markets.flatMap((item) => item.issues.map((issue) => `${item.symbol} · ${issue}`)) : [];
  return `<div class="settings-grid">
    <section class="panel settings-panel large-panel">
      <h2>Data &amp; learning</h2>
      <div class="setting-row"><div><strong>Market data</strong><p>${mode === "demo" ? "Simulated prices and sample forecasts" : "Current prices and recent headlines"}</p></div>
        <button class="primary-button" type="button" data-action="mode" data-mode="${mode === "demo" ? "live" : "demo"}">
          ${icon("language")}${mode === "demo" ? "Use live feeds" : "Use sample data"}</button>
      </div>
      <div class="setting-row"><div><strong>Scheduled training</strong><p>${native ?
        (always ? "Keep training uses a roughly 15-minute schedule when the foreground session ends." :
          "Replay saved candles and check for new market data when connected.") : "Available in the Android app."}</p></div>
        ${native ? `<select class="filter" id="training-interval" aria-label="Scheduled training interval"${always ? " disabled" : ""}>${[[0, "Off"], [15, "About 15 min"], [30, "About 30 min"]].map(([value, label]) =>
          `<option value="${value}"${minutes === value ? " selected" : ""}>${label}</option>`).join("")}</select>` : ""}
      </div>
      ${native ? `<div class="setting-row"><div><strong>Keep training</strong><p>${continuous ?
        "Active on your phone, including with the screen off. Stop here or from the notification." :
        always ? "Scheduled fallback is enabled. Open the app to resume a full session when Android allows it." :
          "Use your phone’s processor in the background and resume from saved checkpoints."}</p>
        ${lastTraining ? `<p>Last completed check ${relative(lastTraining).toLowerCase()}</p>` : ""}</div>
        <button class="primary-button" type="button" data-action="continuous">${always ? "Turn off" : "Turn on"}</button></div>
        <label class="setting-row"><div><strong>Deep downloads on mobile data</strong><p>Large history downloads use unmetered connections by default.</p></div>
          <input type="checkbox" id="metered-history"${native.meteredHistory() ? " checked" : ""}></label>
        <label class="setting-row"><div><strong>Forecast notifications</strong><p>Alerts for qualified forecasts of 60% confidence or higher, at most once an hour.</p></div>
          <input type="checkbox" id="signal-alerts"${native.signalAlerts() ? " checked" : ""}></label>` : ""}
      <div class="setting-row"><div><strong>Last live check</strong><p>${mode === "live" && state.checkedAt ? timestamp.format(state.checkedAt) : "Switch to live feeds to see the last check."}</p></div></div>
      ${native ? `<div class="setting-row backup-row"><div><strong>Learning backup</strong><p>Save or restore your model and forecast history.</p></div>
        <div class="backup-actions"><button class="primary-button" type="button" data-action="export-learning">Export</button>
          <button class="primary-button backup-restore" type="button" data-action="restore-learning">Restore</button></div></div>` : ""}
      ${native ? "" : '<div class="setting-row"><div><strong>Android app</strong><p>Install Signal Lab on a Samsung phone running Android 8 or later.</p></div><a class="primary-button" href="downloads/SignalLab.apk" download>Download APK</a></div>'}
      ${feeds.length ? `<details><summary>Feed availability</summary>${feeds.map((issue) => `<p>${escapeText(issue)}</p>`).join("")}</details>` : ""}
    </section>
    <section class="panel settings-panel large-panel">
      <h2>About the forecasts</h2>
      <details open><summary>Inputs and data sources</summary><p>Coinbase Exchange supplies crypto minute, hourly, and daily candles. Nasdaq supplies stock session closes, with validated older data from Yahoo Finance. Training runs on your device.</p></details>
      <details><summary>How the model learns</summary><p>The model fits patterns in momentum, trend, relative strength, volume, trading ranges, and headline tone. Each new forecast is scored against the matching closing price. Correct and incorrect outcomes both update the model. Flat closes and missing prices are excluded from accuracy.</p></details>
      <details><summary>What confidence means</summary><p>Confidence estimates the chance of finishing above or below the reference close. Past forecast results help calibrate it toward 50%. The estimated close combines the directional signal with typical price moves for the selected horizon.</p></details>
      <details><summary>When background training runs</summary><p>The session uses your battery and can keep the phone’s processor awake. Android can end or defer background work. Keep training retains your choice and resumes from saved checkpoints. Reopen Signal Lab after a force stop.</p></details>
    </section>
  </div>`;
}

function safeArticle(url) {
  if (typeof url !== "string") return false;
  try {
    const parsed = new URL(url);
    if (parsed.protocol !== "https:" || parsed.port || parsed.username || parsed.password) return false;
    const paths = {
      "news.google.com": ["/rss/articles/"],
      "www.federalreserve.gov": ["/newsevents/"],
      "www.sec.gov": ["/newsroom/", "/news/"],
      "www.apple.com": ["/newsroom/"],
      "nvidianews.nvidia.com": ["/news/"],
      "www.bls.gov": ["/news.release/", "/bls/"],
      "www.bea.gov": ["/news/"],
      "www.ecb.europa.eu": ["/press/"],
      "www.bis.org": ["/media-releases/", "/press/"]
    };
    return (paths[parsed.hostname] || []).some(path => parsed.pathname.replace(/^[/]+/, "/").startsWith(path));
  } catch {
    return false;
  }
}

function visiblePoints(asset, forecast) {
  const horizon = horizonView(asset);
  const minute = horizon.minute;
  const last = asset.bars.at(-1)?.[0];
  const recentMinutes = asset.minuteChart || [];
  const hours = ({ "1H": 1, "2H": 2, "4H": 4 })[range] || 1;
  const regularRange = ({ "1D": 1, "1W": 7, "1M": 30, "6M": 183, "1Y": 366, "3Y": 1098 })[range] ||
    (horizon.daily || (asset.kind === "stock" && horizon.bars >= 10) ? 183 : 1);
  const dates = asset.dailyChart || [];
  let result = minute ? recentMinutes.filter(([at]) => at >= recentMinutes.at(-1)[0] - hours * 3_600_000) :
    horizon.daily ? dates.filter(([at]) => at >= dates.at(-1)[0] - regularRange * day) :
    (regularRange === 1 && asset.kind === "stock" && asset.intraday.length ?
    [...asset.intraday] : asset.bars.filter((point) => point[0] >= last - regularRange * day));
  if (asset.kind === "stock" && regularRange === 1 && result.length < 2) result = asset.bars.slice(-2);
  if (!minute && !horizon.daily && asset.kind === "crypto" && asset.quote && asset.fresh && asset.quote.time > last) {
    result.push([asset.quote.time, asset.quote.price]);
  }
  if (forecast) {
    result = result.filter(([at]) => at !== forecast.reference);
    result.push([forecast.reference, forecast.price]);
    result.sort((a, b) => a[0] - b[0]);
  }
  return result;
}

function canvasContext(canvas) {
  const { width, height } = canvas.getBoundingClientRect();
  const scale = Math.min(window.devicePixelRatio || 1, 2.5);
  canvas.width = Math.round(width * scale);
  canvas.height = Math.round(height * scale);
  const context = canvas.getContext("2d");
  context.scale(scale, scale);
  return { context, width, height };
}

function trace(context, points) {
  context.moveTo(points[0][0], points[0][1]);
  for (let i = 1; i < points.length; i++) {
    const [previousX, previousY] = points[i - 1];
    const [x, y] = points[i];
    const mid = (x + previousX) / 2;
    context.bezierCurveTo(mid, previousY, mid, y, x, y);
  }
}

function sparkline(canvas, item) {
  const { context, width, height } = canvasContext(canvas);
  let source = item.kind === "stock" ? item.intraday : item.bars;
  if (source.length < 2) source = item.bars;
  const data = source.slice(-23).map((point) => point[1]);
  if (data.length < 2 || width < 4) return;
  const min = Math.min(...data);
  const max = Math.max(...data);
  const color = item.quote?.change < 0 ? "#d98195" : item.symbol === selected ? "#9d7df4" : "#63ba95";
  const points = data.map((price, index) => [1 + (width - 2) * index / (data.length - 1),
    height - 4 - (height - 8) * (price - min) / Math.max(.0001, max - min)]);
  const fill = context.createLinearGradient(0, 0, 0, height);
  fill.addColorStop(0, color + "39");
  fill.addColorStop(1, color + "04");
  context.beginPath();
  trace(context, points);
  context.lineTo(width - 1, height);
  context.lineTo(1, height);
  context.closePath();
  context.fillStyle = fill;
  context.fill();
  context.beginPath();
  trace(context, points);
  context.strokeStyle = color;
  context.lineWidth = 1.35;
  context.lineJoin = "round";
  context.stroke();
}

function prepareCharts(asset) {
  const canvas = byId("main-chart");
  const tip = byId("chart-tip");
  const frame = canvas.parentElement;
  const forecast = chartForecast(asset);
  const data = visiblePoints(asset, forecast);
  let active = -1;
  let drawn = [];
  const draw = () => {
    drawn = mainChart(canvas, data, active, forecast);
    if (active < 0 || !drawn[active]) {
      tip.hidden = true;
      return;
    }
    const [x, y] = drawn[active];
    if (active === data.length && forecast) {
      tip.textContent = `${Number.isFinite(forecast.estimate) ? "Estimate" : "Reference"} ${money(forecast.estimate ?? forecast.price)} · ${confidence(forecast)}`;
    } else {
      const [at, price] = data[active];
      tip.textContent = `${range === "1D" || horizonView(asset).minute ? clock.format(at) : timestamp.format(at)} · ${money(price)}`;
    }
    tip.hidden = false;
    tip.style.left = `${Math.max(0, Math.min(x - tip.offsetWidth / 2, frame.clientWidth - tip.offsetWidth))}px`;
    tip.style.top = `${Math.max(0, y - 33)}px`;
  };
  const redraw = () => {
    draw();
    for (const ele of screen.querySelectorAll(".spark")) sparkline(ele, market(ele.dataset.symbol));
  };
  chartObserver = new ResizeObserver(redraw);
  chartObserver.observe(frame);
  requestAnimationFrame(redraw);
  canvas.addEventListener("pointermove", (event) => {
    if (!drawn.length) return;
    const x = event.clientX - canvas.getBoundingClientRect().left;
    const closest = drawn.reduce((best, point, index) => Math.abs(point[0] - x) < Math.abs(drawn[best][0] - x) ? index : best, 0);
    if (active !== closest) {
      active = closest;
      draw();
    }
  });
  const clear = () => { active = -1; draw(); };
  canvas.addEventListener("pointerleave", clear);
  canvas.addEventListener("blur", clear);
  canvas.addEventListener("keydown", (event) => {
    if (!drawn.length || !["ArrowLeft", "ArrowRight"].includes(event.key)) return;
    event.preventDefault();
    active = Math.max(0, Math.min(drawn.length - 1, active + (event.key === "ArrowLeft" ? -1 : 1)));
    draw();
  });
}

function tickStep(span, target) {
  const rough = span / target;
  const magnitude = 10 ** Math.floor(Math.log10(rough));
  const ratio = rough / magnitude;
  return (ratio >= 5 ? 5 : ratio >= 2 ? 2 : 1) * magnitude;
}

function axisPrice(value) {
  if (value >= 10_000) return `$${Number((value / 1000).toFixed(1))}k`;
  return `$${Number(value.toFixed(2)).toLocaleString("en-US")}`;
}

function mainChart(canvas, data, active, forecast) {
  const { context, width, height } = canvasContext(canvas);
  context.font = "700 10px Manrope, sans-serif";
  if (data.length < 2 && !forecast) {
    context.fillStyle = "#777a8e";
    context.textAlign = "center";
    context.fillText("Waiting for chart data", width / 2, height / 2);
    return [];
  }
  const values = data.map((point) => point[1]);
  const estimated = forecast?.estimate ?? forecast?.price;
  if (forecast) {
    values.push(estimated);
    if (Number.isFinite(forecast.lower) && Number.isFinite(forecast.upper)) values.push(forecast.lower, forecast.upper);
  }
  const rawMin = Math.min(...values);
  const rawMax = Math.max(...values);
  const span = Math.max(rawMax - rawMin, rawMax * .00025);
  const step = tickStep(span * 1.15, 4);
  const min = Math.floor((rawMin - span * .08) / step) * step;
  const max = Math.ceil((rawMax + span * .08) / step) * step;
  const x0 = 2;
  const x1 = width - (width < 430 ? 43 : 52);
  const top = 13;
  const floor = height - 24;
  const start = data[0][0];
  const windowSize = Math.max(1, data.at(-1)[0] - start);
  const observedEnd = forecast ? x1 - Math.max(76, (x1 - x0) * .29) : x1;
  const xFor = (at) => x0 + (observedEnd - x0) * ((at - start) / windowSize);
  const yFor = (price) => top + (floor - top) * (1 - (price - min) / (max - min));
  const points = data.map(([at, price]) => [xFor(at), yFor(price)]);
  if (forecast) {
    context.fillStyle = neutralForecast(forecast) ? "#f4f2fa" : forecast.probability >= .5 ? "#eaf7f0" : "#fdf0f3";
    context.fillRect(observedEnd, top, x1 - observedEnd + 4, floor - top);
  }
  context.lineWidth = 1;
  context.textAlign = "left";
  context.textBaseline = "middle";
  const gridStep = (max - min) / step > 6.5 ? step * 2 : step;
  for (let value = min; value <= max + gridStep * .01; value += gridStep) {
    const y = yFor(value);
    context.strokeStyle = "#eeedf5";
    context.beginPath();
    context.moveTo(x0, y);
    context.lineTo(x1 + 3, y);
    context.stroke();
    context.fillStyle = "#777b8e";
    context.fillText(axisPrice(value), x1 + 8, y);
  }
  const gradient = context.createLinearGradient(0, top, 0, floor);
  gradient.addColorStop(0, "#a58afb55");
  gradient.addColorStop(1, "#af9af606");
  context.beginPath();
  trace(context, points);
  context.lineTo(points.at(-1)[0], floor);
  context.lineTo(x0, floor);
  context.closePath();
  context.fillStyle = gradient;
  context.fill();
  context.beginPath();
  trace(context, points);
  context.lineWidth = 2.4;
  context.lineCap = "round";
  context.strokeStyle = "#7859ee";
  context.stroke();
  const [lastX, lastY] = points.at(-1);
  context.beginPath();
  context.fillStyle = "#e7dcff";
  context.arc(lastX, lastY, 6.4, 0, Math.PI * 2);
  context.fill();
  context.beginPath();
  context.fillStyle = "#7859ee";
  context.arc(lastX, lastY, 3.8, 0, Math.PI * 2);
  context.fill();
  context.fillStyle = "#73778c";
  const sections = width < 430 ? (forecast ? 2 : 4) : (forecast ? 3 : 5);
  for (let i = 0; i <= sections; i++) {
    const at = start + windowSize * i / sections;
    const label = (range === "1D" || range.endsWith("H") ? axisTime : monthDay).format(at);
    context.textAlign = i === 0 ? "left" : i === sections ? "right" : "center";
    context.fillText(label, xFor(at), height - 9);
  }
  if (forecast) {
    const marker = [x1, yFor(estimated)];
    if (Number.isFinite(forecast.lower) && Number.isFinite(forecast.upper)) {
      context.beginPath();
      context.moveTo(xFor(forecast.reference), yFor(forecast.price));
      context.lineTo(x1, yFor(forecast.upper));
      context.lineTo(x1, yFor(forecast.lower));
      context.closePath();
      context.fillStyle = "#8060e733";
      context.fill();
    }
    forecastMark(context, forecast, xFor(forecast.reference), yFor(forecast.price), marker, observedEnd, top, floor);
    context.fillStyle = "#667187";
    context.textAlign = "right";
    const sameDay = new Date(forecast.target).toDateString() === new Date(data.at(-1)[0]).toDateString();
    const targetLabel = sameDay && (range === "1D" || range.endsWith("H")) ?
      clock.format(forecast.target) : monthDay.format(forecast.target);
    context.fillText(targetLabel, x1, height - 9);
    points.push(marker);
  }
  if (active >= 0 && points[active]) {
    const [x, y] = points[active];
    context.beginPath();
    context.setLineDash([3, 4]);
    context.strokeStyle = "#a48aeb";
    context.lineWidth = 1;
    context.moveTo(x, top);
    context.lineTo(x, floor);
    context.stroke();
    context.setLineDash([]);
    context.beginPath();
    context.fillStyle = "#6d4deb";
    context.arc(x, y, 4.5, 0, Math.PI * 2);
    context.fill();
  }
  return points;
}

function forecastMark(context, forecast, x, y, [targetX, targetY], divider, top, floor) {
  const up = forecast.probability >= .5;
  const tone = neutralForecast(forecast) ? "#63559b" : up ? "#19835e" : "#c34f69";
  context.save();
  context.beginPath();
  context.setLineDash([3, 4]);
  context.lineWidth = 1;
  context.strokeStyle = "#9a9bb1";
  context.moveTo(divider, top);
  context.lineTo(divider, floor);
  context.stroke();

  context.beginPath();
  context.setLineDash([5, 5]);
  context.lineWidth = 2;
  context.strokeStyle = tone;
  context.moveTo(x, y);
  context.lineTo(targetX, targetY);
  context.stroke();
  context.setLineDash([]);
  context.beginPath();
  context.fillStyle = tone;
  context.strokeStyle = "white";
  context.lineWidth = 2;
  context.arc(targetX, targetY, 5.5, 0, Math.PI * 2);
  context.fill();
  context.stroke();

  const label = oddsLabel(forecast);
  context.font = "800 10px Manrope, sans-serif";
  const pillWidth = context.measureText(label).width + 16;
  const pillX = targetX - pillWidth;
  const pillY = targetY - 26 >= top ? targetY - 26 : Math.min(floor - 19, targetY + 9);
  context.fillRect(pillX, pillY, pillWidth, 19);
  context.fillStyle = "#fff";
  context.textAlign = "center";
  context.textBaseline = "middle";
  context.fillText(label, pillX + pillWidth / 2, pillY + 10);
  context.restore();
}

function renderTrainingProgress() {
  const monitor = byId("batch-monitor");
  if (!monitor) return;
  const progress = trainingProgress;
  const phase = progress?.phase || "idle";
  const active = trainingIsActive(progress);
  const focus = [progress?.market, progress?.horizon].filter(Boolean).join(" · ");
  const labels = {
    idle: "Waiting for a batch", preparing: "Preparing saved data",
    replaying: focus ? `Training ${focus}` : "Preparing saved data",
    auditing: focus ? `Testing a frozen model for ${focus}` : "Testing a frozen model",
    returns: focus ? `Learning after-cost returns for ${focus}` : "Learning after-cost returns",
    paperAudit: "Testing the full paper portfolio",
    saving: "Saving updated models", complete: "Batch saved", empty: "No new complete windows in this check",
    failed: "The batch could not be saved", superseded: "Saved data changed during this batch"
  };
  byId("batch-stage").textContent = labels[phase] || labels.idle;
  byId("batch-count").textContent = progress?.total ? `${progress.completed} of ${progress.total} horizons checked` : "—";
  byId("batch-trained").textContent = (progress?.trained || 0).toLocaleString();
  byId("batch-returns").textContent = (progress?.returnLabels || 0).toLocaleString();
  byId("batch-scored").textContent = (progress?.scored || 0).toLocaleString();
  byId("batch-skipped").textContent = (progress?.skipped || 0).toLocaleString();
  byId("batch-timing").textContent = progress?.total ?
    `${progress.examples.toLocaleString()} trial windows · ${progress.checkpoints || 0} markets saved · ${((progress.elapsed || 0) / 1000).toFixed(1)} s` : "";
  byId("batch-progress").max = progress?.total || 1;
  byId("batch-progress").value = progress?.completed || 0;
  const error = value => Number.isFinite(value) ? value.toFixed(3) : "—";
  byId("batch-error").textContent = error(progress?.meanError);
  byId("batch-legacy").textContent = error(progress?.legacyError);
  byId("batch-baseline").textContent = error(progress?.baselineError);
  const button = monitor.closest(".training-card").querySelector('[data-action="train"]');
  if (button) button.disabled = active;
  drawTrainingTrace(byId("batch-chart"), (progress?.trace || []).filter(Array.isArray), phase === "empty" ?
    "No new trials were scored in this check" : "Waiting for scored direction trials");
  const trials = progress?.recentTrials || [];
  const key = trial => `${trial.market}/${trial.horizon}/${trial.referenceAt}`;
  const previous = trials.find(item => key(item) === trialChoice);
  if (!previous) trialChoice = "";
  const select = byId("training-trial");
  if (select !== document.activeElement || !select.value) {
    select.innerHTML = '<option value="">Follow live</option>' + [...trials].reverse().map(item =>
      `<option value="${escapeText(key(item))}"${key(item) === trialChoice ? " selected" : ""}>${escapeText(item.market)} · ${escapeText(item.horizon)} · ${monthDay.format(item.referenceAt)}</option>`).join("");
  }
  renderTrial(previous || progress?.trial);
  byId("batch-activity").hidden = !progress?.activity?.length;
  byId("batch-runs").innerHTML = (progress?.activity || []).map(run =>
    `<div class="training-market"><strong>${escapeText(run.market)} · ${escapeText(run.horizon)}</strong>
      <span>${run.trained ? `${run.trained.toLocaleString()} charts learned · ${run.scored} scored` : readinessLabel(run.status)}</span>
      <span>${run.scored ? error(run.error) : "—"}</span></div>`).join("");
}

function trainingIsActive(progress) {
  return ["preparing", "replaying", "auditing", "returns", "paperAudit", "saving"].includes(progress?.phase);
}

function renderTrial(trial) {
  const card = byId("replay-trial");
  if (!card) return;
  card.hidden = !trial;
  if (!trial) return;
  byId("trial-market").textContent = `${trial.market} · ${trial.horizon}`;
  byId("trial-inputs").textContent = timestamp.format(trial.referenceAt);
  byId("trial-news").textContent = `${trial.news} headlines available to the news model`;
  const up = trial.up >= 0.5;
  byId("trial-guess").textContent = `${percent(up ? trial.up : 1 - trial.up)} ${up ? "up" : "down"}`;
  byId("trial-change").textContent = Number.isFinite(trial.updated) ? `${percent(trial.updated)} up after learning` : "";
  byId("trial-answer").textContent = trial.revealed ? money(trial.revealed) : "Hidden";
  byId("trial-target").textContent = timestamp.format(trial.target);
  drawTrialGraph(byId("trial-chart"), trial);
  const votes = trainingProgress?.models || ["Slow model", "Fast model", "Recent up rate", "Even odds"];
  byId("trial-votes").innerHTML = votes.map((label, i) => `<div class="trial-detail-row"><span>${label}</span>
    <strong>${Number.isFinite(trial.parts?.[i]) ? `${percent(trial.parts[i])} up · ${percent(trial.shares[i])} weight` : "—"}</strong></div>`).join("");
  const factors = [["Momentum", 1], ["Trend", 2], ["Relative strength", 3], ["Volume pressure", 4],
    ["Trading range", 5], ["Lagged market input", 10]];
  byId("trial-factors").innerHTML = factors.map(([label, index]) => {
    const input = trial.inputs?.[index];
    return `<div class="trial-detail-row"><span>${label}</span><strong>${Number.isFinite(input) ? input.toFixed(2) : "—"}</strong></div>`;
  }).join("");
  const result = trial.revealed > trial.reference ? "Closed higher" : trial.revealed < trial.reference ? "Closed lower" : "Closed flat";
  byId("trial-update").textContent = Number.isFinite(trial.updated) ?
    `${result}. On this same chart, the model’s up probability changed from ${(100 * trial.up).toFixed(1)}% to ${(100 * trial.updated).toFixed(1)}% after learning.` :
    "The model will update once the target close is revealed.";
}

function drawTrialGraph(canvas, trial) {
  const { context, width, height } = canvasContext(canvas);
  if (width < 18 || !trial.graph?.length) return;
  const revealed = trial.revealed ? ((trial.revealed / trial.reference) - 1) * 100 : 0;
  const min = Math.min(0, revealed, ...trial.graph);
  const max = Math.max(0, revealed, ...trial.graph);
  const span = Math.max(0.05, max - min);
  const top = 7, floor = height - 8, right = width - 6;
  const split = width * 0.76;
  const y = value => floor - ((value - min + span * .12) / (span * 1.24)) * (floor - top);
  const points = trial.graph.map((value, i) => [4 + (split - 4) * i / Math.max(1, trial.graph.length - 1), y(value)]);
  context.fillStyle = "#f1ecfc";
  context.fillRect(split, top, right - split, floor - top);
  context.beginPath();
  context.setLineDash([3, 4]);
  context.moveTo(4, y(0));
  context.lineTo(right, y(0));
  context.strokeStyle = "#c0b7d2";
  context.stroke();
  context.setLineDash([]);
  context.beginPath();
  trace(context, points);
  context.lineWidth = 2;
  context.strokeStyle = "#7954e7";
  context.stroke();
  if (trial.revealed) {
    const tone = revealed < 0 ? "#bf5567" : "#287d60";
    context.beginPath();
    context.setLineDash([4, 4]);
    context.moveTo(split, y(0));
    context.lineTo(right, y(revealed));
    context.strokeStyle = tone;
    context.stroke();
    context.setLineDash([]);
    context.beginPath();
    context.arc(right, y(revealed), 3.5, 0, Math.PI * 2);
    context.fillStyle = tone;
    context.fill();
  }
}

function drawTrainingTrace(canvas, traceData, emptyMessage) {
  const { context, width, height } = canvasContext(canvas);
  const start = 29;
  const end = width - 11;
  const top = 8;
  const floor = height - 19;
  const values = traceData.flat();
  const low = Math.max(0, Math.floor((Math.min(.23, ...values) - .005) * 40) / 40);
  const high = Math.min(1, Math.ceil((Math.max(.27, ...values) + .005) * 40) / 40);
  const yFor = error => floor - (error - low) / (high - low) * (floor - top);
  context.font = "700 9px Manrope, sans-serif";
  context.textBaseline = "middle";
  context.fillStyle = "#76798c";
  for (const error of [low, .25, high]) {
    const y = yFor(error);
    context.beginPath();
    context.strokeStyle = error === .25 ? "#a4a1ba" : "#e9e7ef";
    context.setLineDash(error === .25 ? [4, 4] : []);
    context.moveTo(start, y);
    context.lineTo(end, y);
    context.stroke();
    context.fillText(error.toFixed(2), 2, y);
  }
  context.setLineDash([]);
  if (!traceData.length) {
    context.textAlign = "center";
    context.fillText(emptyMessage, width / 2, height / 2);
    return;
  }
  const colors = ["#7954e7", "#346f87", "#9b5a24"];
  for (const i of [2, 1, 0]) {
    const points = traceData.map((row, index) => [
      start + (end - start) * index / Math.max(1, traceData.length - 1), yFor(row[i])
    ]);
    context.beginPath();
    context.moveTo(points[0][0], points[0][1]);
    for (const [x, y] of points.slice(1)) context.lineTo(x, y);
    context.strokeStyle = colors[i];
    context.lineWidth = i === 0 ? 2.4 : 1.5;
    context.stroke();
    const [x, y] = points.at(-1);
    context.beginPath();
    context.arc(x, y, 2.6, 0, Math.PI * 2);
    context.fillStyle = colors[i];
    context.fill();
  }
  context.fillStyle = "#686b80";
  context.textAlign = "right";
  context.fillText("Latest scored windows", end, height - 7);
}

async function batchRequest(start, rebuild = false) {
  if (native) return JSON.parse(start ? (rebuild ? native.replayHistory() : native.train()) : native.trainingProgress());
  const response = await fetch(start ? (rebuild ? "api/train?rebuild=1" : "api/train") : "api/training-progress", {
    method: start ? "POST" : "GET", cache: "no-store",
    headers: start ? { "Content-Type": "application/json" } : undefined
  });
  if (!response.ok) throw new Error("Could not reach training");
  return response.json();
}

function showBatch(batch) {
  trainingProgress = batch;
  renderTrainingProgress();
  if (batch.started && batch.started !== observedBatch && ["complete", "empty", "failed", "superseded"].includes(batch.phase)) {
    observedBatch = batch.started;
    if (mode === "live" && route === "model") load("snapshot", true);
  }
}

function scheduleTrainingPoll(delay = 0) {
  clearTimeout(trainingPoll);
  if (mode !== "live" || route !== "model" || modelTab !== "training" || document.hidden || !native && !connected) return;
  trainingPoll = setTimeout(async () => {
    if (mode !== "live" || route !== "model" || modelTab !== "training" || document.hidden) return;
    try {
      if (!progressRequest) {
        const batch = await batchRequest(false);
        if (!progressRequest) showBatch(batch);
      }
    } catch {
      // The latest available trace remains visible while the preview reconnects.
    }
    const active = trainingIsActive(trainingProgress);
    scheduleTrainingPoll(active ? 300 : 1800);
  }, delay);
}

async function startTraining(rebuild = false) {
  if (progressRequest || trainingIsActive(trainingProgress)) return;
  progressRequest = true;
  showBatch({ phase: "preparing" });
  try {
    showBatch(await batchRequest(true, rebuild));
  } catch {
    showBatch({ phase: "failed" });
    showToast("Couldn’t start training. Try again.");
  } finally {
    progressRequest = false;
    scheduleTrainingPoll(250);
  }
}

async function api(operation, symbol = "") {
  const focus = route === "model" && modelFilter !== "all" ? modelFilter :
    route === "news" && newsFilter !== "all" ? newsFilter : selected;
  if (native) {
    if (operation === "refresh") return JSON.parse(native.refresh(focus));
    if (operation === "quotes") return JSON.parse(native.pollQuotes(focus));
    if (operation === "news") return JSON.parse(native.refreshNews(focus));
    if (operation === "minutes") return JSON.parse(native.refreshMinutes(symbol, focus));
    return JSON.parse(native.snapshot(mode === "demo", focus));
  }
  const snapshot = operation === "snapshot";
  const query = new URLSearchParams({focus});
  if (snapshot) query.set("mode", mode);
  if (operation === "minutes" && symbol) query.set("market", symbol);
  const endpoint = `api/${snapshot ? "state" : operation}?${query}`;
  const response = await fetch(endpoint, {
    method: snapshot ? "GET" : "POST",
    cache: "no-store"
  });
  if (!response.ok) throw new Error("The workspace could not be reached.");
  return response.json();
}

async function load(operation = "snapshot", quiet = false, symbol = "") {
  const request = ++version;
  clearTimeout(poll);
  try {
    if (!connected && operation !== "snapshot") operation = "snapshot";
    const next = await api(operation, symbol);
    if (request !== version || next.mode !== mode) return;
    unreachable = false;
    state = next;
    if (document.activeElement?.id === "watch-query" && route === "watchlist") {
      syncHeader();
      byId("watch-rows").innerHTML = renderWatchRows();
    } else if (document.activeElement?.matches(".saved-note, #forward-group, #recap-market, #recap-side, #recap-result")) {
      syncHeader();
    } else {
      render();
    }
    syncSavedForecasts();
    if (next.refreshing || next.training || next.newsRefreshing || next.minuteRefreshing) {
      poll = setTimeout(() => load("snapshot", true), next.minuteRefreshing ? 650 : 1200);
    }
  } catch (error) {
    if (request !== version) return;
    if (!native && connected) unreachable = true;
    syncHeader();
    if (state && route === "overview") render();
    if (!quiet || !state) showToast(connected ? "Couldn’t reach the workspace. Try refreshing." : "Offline. Market updates are paused.");
    if (!state) screen.innerHTML = `<section class="panel">${blank("Workspace unavailable", "Use the refresh button to try again.")}</section>`;
  }
}

function selectAsset(symbol, horizonId) {
  const asset = market(symbol);
  if (!asset) return;
  selected = symbol;
  remember("asset", symbol);
  if (horizonId && horizonChoices(asset).some(item => item.id === horizonId)) {
    chosenHorizons[asset.kind] = horizonId;
    remember(`horizon-${asset.kind}`, horizonId);
  }
  const horizon = horizonView(asset);
  range = horizon.minute ? "1H" : (horizon.daily || horizon.bars >= 10 && asset.kind === "stock") ? "6M" : "1D";
  if (route !== "overview") location.hash = "overview";
  else {
    render();
    if (horizon.minute) refreshMinuteChart();
    else load("snapshot", true);
  }
}

function refreshMinuteChart() {
  const asset = market(selected);
  if (route !== "overview" || document.hidden || !asset || !horizonView(asset).minute) return;
  if (mode === "live" && connected) load("minutes", true, selected);
  else if (mode === "demo") load("snapshot", true);
}

async function importBrowserTraining(file) {
  if (!file) return;
  if (file.size > 8 * 1024 * 1024) {
    showToast("Choose a training file under 8 MiB.");
    return;
  }
  try {
    const response = await fetch("api/training-data", {
      method: "POST", body: file, headers: { "Content-Type": "application/json" }
    });
    if (!response.ok) throw new Error("Import failed");
    showToast("Training candles added.");
    if (mode === "live") load("snapshot");
  } catch {
    showToast("Couldn’t import the selected training file.");
  }
}

function updateConnection() {
  const previouslyConnected = connected;
  connected = networkOnline();
  if (previouslyConnected === connected) return;
  unreachable = false;
  if (!connected) render();
  else if (mode === "live") load("quotes", true);
  else render();
}

function modeMenu(open) {
  byId("mode-menu").hidden = !open;
  byId("mode-button").setAttribute("aria-expanded", String(open));
}

function showToast(message) {
  const toast = byId("toast");
  toast.textContent = message;
  toast.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { toast.hidden = true; }, 3100);
}

function selectMode(next) {
  modeMenu(false);
  if (!["live", "demo"].includes(next)) return;
  if (mode !== next) {
    mode = next;
    challenge = null;
    paperState = null;
    remember("mode", mode);
    state = null;
    render();
  }
  load(mode === "live" ? "refresh" : "snapshot");
  if (route === "paper") readPaper();
}

document.addEventListener("click", (event) => {
  if (!event.target.closest(".mode-control")) modeMenu(false);
  const button = event.target.closest("[data-action]");
  if (!button) return;
  const { action, symbol } = button.dataset;
  switch (action) {
    case "mode-menu":
      modeMenu(byId("mode-menu").hidden);
      break;
    case "mode":
      selectMode(button.dataset.mode);
      break;
    case "refresh":
      if (mode === "live" && route === "overview" && market(selected) && horizonView(market(selected)).minute) {
        load("minutes", false, selected);
      } else {
        load(mode === "live" ? "refresh" : "snapshot");
      }
      showToast(mode === "demo" ? "Sample workspace refreshed" : connected ? "Checking the market feeds" : "Offline. Showing cached data.");
      break;
    case "range":
      range = button.dataset.range;
      render();
      screen.querySelector(`[data-range="${range}"]`)?.focus({ preventScroll: true });
      break;
    case "horizon": {
      const asset = market(selected);
      const choice = asset && horizonChoices(asset).find((item) => item.id === button.dataset.horizon);
      if (!choice) break;
      chosenHorizons[asset.kind] = choice.id;
      range = choice.minute ? "1H" : (choice.daily || choice.bars >= 10 && asset.kind === "stock") ? "6M" : "1D";
      remember(`horizon-${asset.kind}`, choice.id);
      render();
      refreshMinuteChart();
      screen.querySelector('[data-action="horizon"][aria-pressed="true"]')?.focus({ preventScroll: true });
      break;
    }
    case "asset":
      selectAsset(symbol);
      break;
    case "open-forecast-market":
      selectAsset(symbol, button.dataset.horizon);
      break;
    case "save-forecast":
      saveForecast(button.dataset.key);
      break;
    case "remove-saved":
      savedForecasts[mode] = savedForecasts[mode].filter(item => forecastKey(item) !== button.dataset.key);
      remember(`bookmarks-${mode}`, savedForecasts[mode]);
      render();
      screen.querySelector('.model-tabs [aria-pressed="true"]')?.focus({preventScroll:true});
      break;
    case "clear-watch":
      watchQuery = "";
      watchPinned = false;
      watchCall = "all";
      marketKind = "all";
      remember("watch-pinned", watchPinned);
      remember("watch-call", watchCall);
      remember("market-kind", marketKind);
      render();
      byId("watch-query")?.focus();
      break;
    case "challenge-start":
      startChallenge();
      break;
    case "challenge-answer":
      answerChallenge(button.dataset.answer);
      break;
    case "paper-csv":
      exportPaperCsv();
      break;
    case "pin":
      if (!market(symbol)) break;
      pins = pins.includes(symbol) ? pins.filter((item) => item !== symbol) : [...pins, symbol];
      remember("pins", pins);
      render();
      screen.querySelector(`[data-action="pin"][data-symbol="${symbol}"]`)?.focus({ preventScroll: true });
      break;
    case "asset-model":
      modelFilter = selected;
      modelHorizon = market(selected) ? horizonView(market(selected)).id : "all";
      outcomeFilter = "all";
      modelTab = "validation";
      location.hash = "model";
      break;
    case "model-tab":
      if (["training", "validation", "history", "saved", "challenge"].includes(button.dataset.tab)) {
        modelTab = button.dataset.tab;
        render();
        screen.querySelector('.model-tabs [aria-pressed="true"]')?.focus({preventScroll:true});
        syncSavedForecasts();
      }
      break;
    case "paper-view":
      paperView = button.dataset.view === "forward" ? "forward" : "account";
      render();
      byId("screen").querySelector(`[data-view="${paperView}"]`)?.focus({preventScroll:true});
      break;
    case "paper-period":
      if (["1d", "7d", "all"].includes(button.dataset.period)) {
        paperPeriod = button.dataset.period;
        render();
      }
      break;
    case "paper-toggle":
      if (mode === "live" && paperState) readPaper(!paperState.enabled);
      break;
    case "all-news":
      newsFilter = selected;
      location.hash = "news";
      break;
    case "refresh-news":
      if (mode === "demo") load("snapshot");
      else if (connected) load("news");
      break;
    case "shuffle":
      randomOrder = shuffledSymbols();
      render();
      screen.querySelector('[data-action="shuffle"]')?.focus({ preventScroll: true });
      break;
    case "train":
      if (mode === "live") startTraining();
      break;
    case "replay-history":
      if (mode === "live") startTraining(true);
      break;
    case "sync-training":
      if (mode === "live" && connected) {
        api("minutes").catch(() => {});
        load("refresh");
      }
      break;
    case "continuous":
      if (!native) break;
      native.setContinuousTraining(!native.keepTraining());
      setTimeout(() => load("snapshot", true), 700);
      break;
    case "export-training":
      if (native) native.trainingData(true);
      break;
    case "import-training":
      if (native) native.trainingData(false);
      else byId("training-file")?.click();
      break;
    case "export-learning":
    case "restore-learning":
      if (native) native.learningBackup(action === "export-learning");
      break;
    case "article":
      if (!safeArticle(button.dataset.url)) break;
      if (native) native.openArticle(button.dataset.url);
      else window.open(button.dataset.url, "_blank", "noopener,noreferrer");
      break;
  }
});

document.addEventListener("input", (event) => {
  if (event.target.id === "watch-query") {
    watchQuery = event.target.value;
    byId("watch-rows").innerHTML = renderWatchRows();
  } else if (event.target.matches(".saved-note")) {
    const item = savedForecasts[mode].find(row => forecastKey(row) === event.target.dataset.key);
    if (!item) return;
    item.note = event.target.value.slice(0, 240);
    remember(`bookmarks-${mode}`, savedForecasts[mode]);
  }
});

document.addEventListener("change", (event) => {
  const id = event.target.id;
  const value = event.target.value;
  if (id === "training-trial") {
    trialChoice = value;
    renderTrainingProgress();
    return;
  }
  if (id === "validation-horizon") modelHorizon = value;
  else if (id === "model-filter" || id === "validation-market") {
    modelFilter = value;
    modelHorizon = "all";
  }
  else if (id === "model-horizon") modelHorizon = value;
  else if (id === "outcome-filter") outcomeFilter = event.target.value;
  else if (id === "news-filter") newsFilter = event.target.value;
  else if (id === "news-source") newsSource = value;
  else if (id === "market-kind" && ["all", "stock", "crypto"].includes(value)) {
    marketKind = value;
    remember("market-kind", value);
  } else if (id === "market-order" && Object.hasOwn(sortOptions, value)) {
    marketOrder = value;
    remember("market-order", value);
    if (value === "random") randomOrder = shuffledSymbols();
  } else if (id === "watch-pinned") {
    watchPinned = event.target.checked;
    remember("watch-pinned", watchPinned);
  } else if (id === "watch-call" && Object.hasOwn(callFilters, value)) {
    watchCall = value;
    remember("watch-call", watchCall);
  } else if (id === "challenge-market" && market(value)) {
    challengeMarket = value;
    challenge = null;
  } else if (id === "recap-market") {
    recapMarket = value;
  } else if (id === "recap-side") {
    recapSide = value;
  } else if (id === "recap-result") {
    recapResult = value;
  } else if (id === "forward-group") {
    forwardGroup = value;
  } else if (id === "forecast-market") {
    selectAsset(value);
    byId(id)?.focus({ preventScroll: true });
    return;
  } else if (id === "training-interval" && native) {
    const interval = native.setBackgroundMinutes(Number(value));
    showToast(interval === Number(value) ? (interval ? "Training schedule saved" : "Scheduled training paused") :
      "Android could not change the schedule");
  } else if (id === "metered-history" && native) {
    native.setMeteredHistory(event.target.checked);
  } else if (id === "signal-alerts" && native) {
    native.setSignalAlerts(event.target.checked);
  } else if (id === "training-file") {
    importBrowserTraining(event.target.files[0]);
    event.target.value = "";
    return;
  }
  else return;
  render();
  if (id === "model-filter" || id === "news-filter" || id === "validation-market") load("snapshot", true);
  byId(id)?.focus({ preventScroll: true });
});

document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !byId("mode-menu").hidden) {
    modeMenu(false);
    byId("mode-button").focus();
  }
});

window.addEventListener("hashchange", () => {
  route = resolveRoute();
  render();
  if (route === "paper") readPaper();
  if (route === "overview" && market(selected) && horizonView(market(selected)).minute) refreshMinuteChart();
  else if (state && (route === "overview" || route === "model" || route === "news")) load("snapshot", true);
  window.scrollTo(0, 0);
});

window.addEventListener("signal-lab-restored", () => load("snapshot"));
window.addEventListener("signal-lab-connectivity", updateConnection);
window.addEventListener("online", updateConnection);
window.addEventListener("offline", updateConnection);
screen.addEventListener("toggle", (event) => {
  if (event.target.id === "confidence-details") explanationOpen = event.target.open;
  if (event.target.id.startsWith("training-") || event.target.id === "batch-activity") {
    if (event.target.open) openedDetails.add(event.target.id);
    else openedDetails.delete(event.target.id);
  }
}, true);

document.addEventListener("visibilitychange", () => {
  if (document.hidden) return;
  updateConnection();
  if (mode === "live") load(connected ? "quotes" : "snapshot", true);
  else if (native) syncHeader();
});

setInterval(() => {
  if (!document.hidden && mode === "live") load(connected ? "quotes" : "snapshot", true);
}, 60_000);

setInterval(refreshMinuteChart, 20_000);
setInterval(() => {
  if (route === "paper" && !document.hidden && mode === "live") readPaper();
}, 6000);
window.addEventListener("resize", () => {
  if (route === "paper") renderPaperChart();
  if (route === "model" && modelTab === "validation") renderCalibrationChart();
  if (route === "model" && modelTab === "challenge") renderChallengeChart();
});
setInterval(() => {
  if (document.hidden || route !== "overview") return;
  const countdowns = Array.from(screen.querySelectorAll("[data-countdown]"));
  if (countdowns.some(item => Number(item.dataset.countdown) <= Date.now())) {
    render();
    return;
  }
  for (const countdown of countdowns) countdown.textContent = forecastRemaining(Number(countdown.dataset.countdown));
}, 1000);

setInterval(() => {
  if (document.hidden || !native || (route !== "model" && route !== "settings")) return;
  if (!state?.training && !state?.refreshing && (document.activeElement === document.body || !screen.contains(document.activeElement))) {
    load("snapshot", true);
  }
}, 10_000);

syncHeader();
load(mode === "live" ? "refresh" : "snapshot");
if (route === "paper") readPaper();
