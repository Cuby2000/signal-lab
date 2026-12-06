"use strict";

const native = window.SignalLabNative;
const byId = (id) => document.getElementById(id);
const screen = byId("screen");
const routes = {
  overview: ["Market overview", "Independent forecasts for stocks and crypto."],
  watchlist: ["Watchlist", "Follow the markets you want on your overview."],
  model: ["Model performance", "See how forecasts resolve and how the model learns."],
  news: ["Market news", "Recent headlines that can inform the model."],
  settings: ["Settings", "Manage live data, background updates, and data sources."]
};
const symbols = ["BTC", "ETH", "AAPL", "NVDA", "SOL", "SPY"];
const assetGlyphs = { BTC: "₿", ETH: '<span class="eth-gem"></span>', AAPL: "A", NVDA: "N", SOL: "≋", SPY: "SP" };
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
const confidence = (forecast) => percent(Math.max(forecast.probability, 1 - forecast.probability));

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
let outcomeFilter = "all";
let newsFilter = selected;
let poll = 0;
let toastTimer;
let version = 0;
let chartObserver;

function resolveRoute() {
  const value = location.hash.slice(1);
  return Object.hasOwn(routes, value) ? value : "overview";
}

function market(symbol) {
  return state?.markets.find((item) => item.symbol === symbol);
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
  byId("mode-button").querySelector(".mode-dot").classList.toggle("live", mode === "live");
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
  const background = native ? native.backgroundEnabled() : false;
  byId("side-title").textContent = mode === "demo" ? "Sample workspace" : native ? "On-device model" : "Forecasting model";
  byId("side-description").textContent = mode === "demo" ? "Simulated markets" :
    native ? (background ? "Background checks on" : "Background checks off") : "Live market inputs";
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
    case "model": screen.innerHTML = renderModel(); break;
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
    <section aria-label="Watchlist snapshot">
      <div class="section-heading"><h2>Watchlist</h2><a class="text-button" href="#watchlist">View watchlist ${icon("chevron_right")}</a></div>
      <div class="ticker-grid">${tickers.length ? tickers.map(ticker).join("") : '<p class="section-note">Pin a market to see its price here.</p>'}</div>
    </section>
    <div class="trade-grid">${renderChart(asset)}${renderForecast(asset)}</div>
    <div class="detail-grid">${renderNewsCard(asset)}${renderLearning(asset)}</div>
    <p class="section-note">${icon("info")}${mode === "demo" ? "Sample prices, headlines, and outcomes illustrate how Signal Lab works." :
      "Stocks follow U.S. trading sessions. Crypto trades around the clock. Confidence is a model estimate."}</p>`;
}

function quoteStatus(asset) {
  if (mode === "demo") return ["Sample market data", ""];
  if (!asset.quote) return [state.refreshing ? "Connecting to feed" : "Waiting for prices", "idle"];
  if (!asset.fresh) return ["Cached price", "idle"];
  if (asset.kind === "crypto") return ["Live quote", "good"];
  if (!asset.quote.open) return ["Market closed", "idle"];
  return asset.quote.realTime ? ["Real-time quote", "good"] : ["Delayed quote", "idle"];
}

function renderChart(asset) {
  const [status, dot] = quoteStatus(asset);
  const pair = asset.kind === "crypto" ? `${asset.symbol}/USD` : `${asset.symbol} · U.S. equity`;
  const when = asset.quote?.time ? ` · ${asset.quote.open ? clock.format(asset.quote.time) : monthDay.format(asset.quote.time)}` : "";
  const pointLabel = range === "1D" && asset.kind === "stock" ? "last trading session" : range;
  return `<section class="panel chart-panel" aria-label="${escapeText(asset.name)} price chart">
    <div class="chart-head">
      <div class="chart-asset">${assetMark(asset.symbol)}<div><h2 class="chart-title">${escapeText(asset.name)}</h2><p class="chart-pair">${pair}</p></div></div>
      <div class="segment" aria-label="Chart time range">${["1D", "1W", "1M"].map((value) =>
        `<button type="button" data-action="range" data-range="${value}" aria-pressed="${range === value}">${value}</button>`).join("")}</div>
    </div>
    <div class="chart-quote"><strong class="chart-price">${money(asset.quote?.price)}</strong>${changeBadge(asset.quote?.change, true)}</div>
    <div class="chart-frame"><canvas id="main-chart" tabindex="0" role="img" aria-label="${escapeText(asset.name)} price during ${pointLabel}. Use arrow keys to inspect points."></canvas><div class="chart-tip" id="chart-tip" hidden></div></div>
    <div class="chart-footer"><span><i class="feed-dot ${dot}"></i>${status}</span><span>${mode === "demo" ? "USD" : escapeText(asset.source)}${when}</span></div>
  </section>`;
}

function renderForecast(asset) {
  const forecast = asset.forecast;
  const horizon = asset.kind === "crypto" ? "4-hour horizon" : "Next close";
  const header = `<div class="forecast-head"><div class="forecast-label"><span class="forecast-icon">${icon("stars")}</span>Model forecast</div><span class="horizon">${horizon}</span></div>`;
  if (!forecast) {
    const detail = state.refreshing ? "Gathering price history and recent headlines." : "A forecast will appear when fresh price history is available.";
    return `<section class="forecast-card" aria-label="Model forecast">${header}${blank("Waiting for a forecast", detail, "insights")}</section>`;
  }
  const up = forecast.probability >= .5;
  const likelihood = Math.max(forecast.probability, 1 - forecast.probability);
  const expired = forecast.target <= state.now;
  const direction = up ? "Upside" : "Downside";
  const strength = likelihood < .535 ? "Weak signal" : likelihood < .63 ? "Moderate signal" : "Stronger signal";
  const targetTime = asset.kind === "crypto" && forecast.target - state.now < day && !expired ?
    clock.format(forecast.target) : timestamp.format(forecast.target);
  const top = forecast.factors.slice().sort((a, b) => Math.abs(b.value) - Math.abs(a.value))
    .filter((factor) => Math.abs(factor.value) >= .013);
  const drivers = top.slice(0, 2).map((factor) =>
    `<span class="driver ${factor.value < 0 ? "down" : ""}">${icon(factor.value >= 0 ? "arrow_upward" : "arrow_downward")}${escapeText(factor.label)}</span>`);
  if (forecast.headlines > 0 && !top.slice(0, 2).some((item) => item.label === "News sentiment")) {
    drivers.push(`<span class="driver">${icon("article")}${forecast.headlines} headlines</span>`);
  }
  const targetLine = expired ? `Target close · ${targetTime}` : `Evaluates at ${targetTime}`;
  const pending = forecast.status === "pending";
  return `<section class="forecast-card" aria-label="Model forecast">
    ${header}
    <div class="outlook"><h2>${direction} bias</h2>${icon(up ? "trending_up" : "trending_down", up ? "outlook-arrow" : "outlook-arrow down")}</div>
    <p class="outlook-caption">${up ? "Above" : "Below"} ${money(forecast.price)} at the target close</p>
    <div class="confidence-row">
      <div class="confidence-ring" style="--meter:${confidence(forecast)}" aria-label="${confidence(forecast)} confidence"><span>${confidence(forecast)}</span></div>
      <div class="confidence-copy"><h3>Model confidence</h3><p>${strength} · ${pending && !expired ? "Outcome pending" : expired && pending ? "Awaiting price" : resultText(forecast.status)}</p></div>
    </div>
    <div class="driver-area"><h3>Contributing signals</h3><div class="drivers">${drivers.length ? drivers.join("") : '<span class="driver">No strong contributors</span>'}</div></div>
    <p class="forecast-footer">${icon("schedule")}${targetLine}</p>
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
      <span><span class="headline-title">${escapeText(item.title)}</span><span class="headline-meta">${escapeText(item.source)} · ${relative(item.at)}${item.symbol ? ` · ${item.symbol}` : ""}</span></span>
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
  const score = asset.stats.resolved;
  const recent = asset.history.slice(0, 12).reverse();
  const bars = Array.from({ length: 12 }, (_, index) => {
    const item = recent[index - (12 - recent.length)];
    const status = item?.status || "";
    return `<span class="${status}" title="${item ? resultText(status) : "No forecast"}"></span>`;
  });
  return `<section class="panel detail-panel">
    <div class="panel-head"><div><h2>Model learning</h2><p>${escapeText(asset.name)} forecast outcomes</p></div>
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

function renderWatchlist() {
  const rows = state.markets.map((asset) => {
    const pinned = pins.includes(asset.symbol);
    return `<div class="watch-row">
      <button type="button" class="asset-button" data-action="asset" data-symbol="${asset.symbol}">${assetMark(asset.symbol)}
        <span><span class="ticker-symbol">${asset.symbol}</span><span class="ticker-name">${escapeText(asset.name)}</span></span></button>
      <span class="watch-price">${money(asset.quote?.price)}</span>
      <span>${changeBadge(asset.quote?.change)}</span>
      <span class="watch-type">${asset.kind === "crypto" ? "Crypto" : "U.S. equity"}</span>
      <button class="pin-button" type="button" data-action="pin" data-symbol="${asset.symbol}" aria-label="${pinned ? "Unpin" : "Pin"} ${asset.symbol}" aria-pressed="${pinned}">${icon(pinned ? "check" : "add")}</button>
    </div>`;
  });
  return `<section class="panel large-panel"><div class="toolbar"><h2>Markets</h2><span class="tag neutral">${pins.length} pinned</span></div>
    <div class="watch-table">${rows.join("")}</div></section>`;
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

function renderModel() {
  const assets = state.markets.filter((asset) => modelFilter === "all" || asset.symbol === modelFilter);
  const summary = assets.reduce((acc, asset) => {
    const score = asset.stats.resolved;
    acc.total += score.total;
    acc.hits += score.hits;
    acc.error += score.error;
    return acc;
  }, { total: 0, hits: 0, error: 0 });
  const history = assets.flatMap((asset) => asset.history.map((item) => ({ ...item, symbol: asset.symbol })))
    .sort((a, b) => b.issued - a.issued || a.symbol.localeCompare(b.symbol));
  const visible = history.filter((item) => outcomeFilter === "all" || item.status === outcomeFilter);
  const options = [["all", "All outcomes"], ["pending", "Pending"], ["correct", "Correct"], ["missed", "Incorrect"], ["flat", "Flat"], ["unavailable", "Unscored"]];
  return `<div class="model-summary">
    ${metric("insights", summary.total ? percent(summary.hits / summary.total) : "—", "Directional accuracy", "Share of scored forecasts that got the direction right")}
    ${metric("check", summary.total, "Scored forecasts", "Settled forecasts that updated the model")}
    ${metric("psychology", summary.total ? (summary.error / summary.total).toFixed(3) : "—", "Brier score", "Probability error from 0 to 1. Lower is better.")}
  </div>
  <section class="panel large-panel"><div class="toolbar"><h2>Forecast history</h2><div class="filters">
    ${selectMarkets("model-filter", modelFilter)}
    <select class="filter" id="outcome-filter" aria-label="Filter by outcome">${options.map(([value, label]) =>
      `<option value="${value}"${value === outcomeFilter ? " selected" : ""}>${label}</option>`).join("")}</select>
  </div></div>
  <div class="history-list">${visible.length ? visible.map(historyRow).join("") : blank("No matching forecasts", "New forecasts will appear here.", "schedule")}</div>
  </section>
  <section class="panel large-panel settings-panel"><h2>Historical model training</h2>
    <p class="learn-note">The model learns from price and volume first. New forecasts also use eligible headlines and are scored when their target price arrives.</p>
    ${assets.map((asset) => {
      const validation = asset.stats.validation;
      const accuracy = validation.total ? `${percent(validation.hits / validation.total)} walk-forward accuracy` : "Waiting for sufficient history";
      return `<div class="setting-row"><div><strong>${asset.symbol}</strong><p>${accuracy}</p></div><span class="tag neutral">${validation.total} checks</span></div>`;
    }).join("")}
  </section>`;
}

function metric(glyph, value, label, detail) {
  return `<section class="panel metric">${icon(glyph)}<strong>${value}</strong><h2>${label}</h2><p>${detail}</p></section>`;
}

function historyRow(item) {
  const direction = item.probability >= .5 ? "Upside" : "Downside";
  const outcome = item.status === "correct" ? "positive" : item.status === "missed" ? "negative" : "neutral";
  return `<div class="history-row">
    <div class="watch-asset">${assetMark(item.symbol)}<div><strong>${item.symbol}</strong><small>${timestamp.format(item.issued)}</small></div></div>
    <div><strong>${direction} · ${confidence(item)}</strong><small>From ${money(item.price)}</small></div>
    <div><strong>${item.actual ? money(item.actual) : "—"}</strong><small>${timestamp.format(item.target)}</small></div>
    <span class="result-chip ${outcome}">${resultText(item.status)}</span>
  </div>`;
}

function renderNews() {
  const assets = state.markets.filter((asset) => newsFilter === "all" || asset.symbol === newsFilter);
  const unique = new Map();
  assets.flatMap((asset) => asset.news.map((item) => ({ ...item, symbol: asset.symbol })))
    .sort((a, b) => b.at - a.at).forEach((item) => {
      if (!unique.has(item.title)) unique.set(item.title, item);
    });
  const items = Array.from(unique.values());
  return `<section class="panel large-panel feed-panel">
    <div class="toolbar"><h2>Latest headlines</h2>${selectMarkets("news-filter", newsFilter)}</div>
    ${items.length ? headlines(items) : blank("No headlines available", "Check a different market or refresh the feed.", "article")}
  </section>`;
}

function renderSettings() {
  const enabled = native ? native.backgroundEnabled() : false;
  const feeds = mode === "live" ? state.markets.flatMap((item) => item.issues.map((issue) => `${item.symbol} · ${issue}`)) : [];
  return `<div class="settings-grid">
    <section class="panel settings-panel large-panel">
      <h2>Data &amp; learning</h2>
      <div class="setting-row"><div><strong>Market data</strong><p>${mode === "demo" ? "Simulated prices and sample forecasts" : "Current prices and recent headlines"}</p></div>
        <button class="primary-button" type="button" data-action="mode" data-mode="${mode === "demo" ? "live" : "demo"}">
          ${icon("language")}${mode === "demo" ? "Use live feeds" : "Use sample data"}</button>
      </div>
      <div class="setting-row"><div><strong>Background learning</strong><p>${native ? "Android checks live markets about every 30 minutes when network and battery conditions allow." : "Install the Android app for background checks on your phone."}</p></div>
        <button class="toggle" type="button" role="switch" data-action="background" aria-label="Background learning" aria-checked="${enabled}"${native ? "" : " disabled"}><span></span></button>
      </div>
      <div class="setting-row"><div><strong>Last live check</strong><p>${mode === "live" && state.checkedAt ? timestamp.format(state.checkedAt) : "Switch to live feeds to see the last check."}</p></div></div>
      ${native ? `<div class="setting-row backup-row"><div><strong>Learning backup</strong><p>Save or restore your model and forecast history.</p></div>
        <div class="backup-actions"><button class="primary-button" type="button" data-action="export-learning">Export</button>
          <button class="primary-button backup-restore" type="button" data-action="restore-learning">Restore</button></div></div>` : ""}
      ${native ? "" : '<div class="setting-row"><div><strong>Android app</strong><p>Install Signal Lab on a Samsung phone running Android 8 or later.</p></div><a class="primary-button" href="downloads/SignalLab.apk" download>Download APK</a></div>'}
      ${feeds.length ? `<details><summary>Feed availability</summary>${feeds.map((issue) => `<p>${escapeText(issue)}</p>`).join("")}</details>` : ""}
    </section>
    <section class="panel settings-panel large-panel">
      <h2>About the forecasts</h2>
      <details open><summary>Inputs and data sources</summary><p>Coinbase Exchange supplies crypto trades and hourly candles. Nasdaq supplies U.S. equity quotes and regular-session prices, which may be delayed. Recent headlines come from Google News RSS.</p></details>
      <details><summary>How the model learns</summary><p>The model fits patterns in momentum, trend, relative strength, volume, trading ranges, and headline tone. Each new forecast is scored against the matching closing price. Correct and incorrect outcomes both update the model. Flat closes and missing prices are excluded from accuracy.</p></details>
      <details><summary>What confidence means</summary><p>The percentage estimates the chance of the displayed direction. It is adjusted toward 50% when past forecasts offer little evidence. Percentages near 50% indicate a weak signal.</p></details>
      <details><summary>Why checks can run late</summary><p>Android allows checks while the app is closed. Sleep modes, network access, and power settings can delay them. Reopen Signal Lab after a force stop to resume background checks.</p></details>
    </section>
  </div>`;
}

function safeArticle(url) {
  if (typeof url !== "string") return false;
  return url.startsWith("https://news.google.com/rss/articles/");
}

function visiblePoints(asset) {
  if (range === "1D" && asset.kind === "stock") return asset.intraday;
  if (!asset.bars.length) return [];
  const result = asset.bars.filter((point) => point[0] >= asset.bars.at(-1)[0] - ({ "1D": 1, "1W": 7, "1M": 30 })[range] * day);
  if (asset.kind === "crypto" && asset.quote && asset.fresh && asset.quote.time > asset.bars.at(-1)[0]) {
    result.push([asset.quote.time, asset.quote.price]);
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
  const data = visiblePoints(asset);
  let active = -1;
  let drawn = [];
  const draw = () => {
    drawn = mainChart(canvas, data, active);
    if (active < 0 || !drawn[active]) {
      tip.hidden = true;
      return;
    }
    const [x, y] = drawn[active];
    const [at, price] = data[active];
    tip.textContent = `${range === "1D" ? clock.format(at) : timestamp.format(at)} · ${money(price)}`;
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

function mainChart(canvas, data, active) {
  const { context, width, height } = canvasContext(canvas);
  context.font = "700 10px Manrope, sans-serif";
  if (data.length < 2) {
    context.fillStyle = "#777a8e";
    context.textAlign = "center";
    context.fillText("Waiting for chart data", width / 2, height / 2);
    return [];
  }
  const values = data.map((point) => point[1]);
  const rawMin = Math.min(...values);
  const rawMax = Math.max(...values);
  const span = Math.max(rawMax - rawMin, rawMax * .00025);
  const step = tickStep(span * 1.15, 4);
  const min = Math.floor((rawMin - span * .08) / step) * step;
  const max = Math.ceil((rawMax + span * .08) / step) * step;
  const x0 = 2;
  const x1 = width - (width < 430 ? 45 : 51);
  const top = 13;
  const floor = height - 24;
  const start = data[0][0];
  const windowSize = Math.max(1, data.at(-1)[0] - start);
  const xFor = (at) => x0 + (x1 - x0) * ((at - start) / windowSize);
  const yFor = (price) => top + (floor - top) * (1 - (price - min) / (max - min));
  const points = data.map(([at, price]) => [xFor(at), yFor(price)]);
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
  context.lineTo(x1, floor);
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
  const sections = width < 430 ? 4 : 5;
  for (let i = 0; i <= sections; i++) {
    const at = start + windowSize * i / sections;
    const label = (range === "1D" ? axisTime : monthDay).format(at);
    context.textAlign = i === 0 ? "left" : i === sections ? "right" : "center";
    context.fillText(label, xFor(at), height - 9);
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

async function api(operation) {
  if (native) {
    if (operation === "refresh") return JSON.parse(native.refresh());
    if (operation === "quotes") return JSON.parse(native.pollQuotes());
    return JSON.parse(native.snapshot(mode === "demo"));
  }
  const snapshot = operation === "snapshot";
  const response = await fetch(snapshot ? `api/state?mode=${mode}` : `api/${operation}`, {
    method: snapshot ? "GET" : "POST",
    cache: "no-store"
  });
  if (!response.ok) throw new Error("The workspace could not be reached.");
  return response.json();
}

async function load(operation = "snapshot", quiet = false) {
  const request = ++version;
  clearTimeout(poll);
  try {
    const next = await api(operation);
    if (request !== version || next.mode !== mode) return;
    state = next;
    render();
    if (next.refreshing) poll = setTimeout(() => load("snapshot", true), 1700);
  } catch (error) {
    if (request !== version) return;
    if (!quiet || !state) showToast("Couldn’t reach the workspace. Try refreshing.");
    if (!state) screen.innerHTML = `<section class="panel">${blank("Workspace unavailable", "Use the refresh button to try again.")}</section>`;
  }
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
    remember("mode", mode);
    state = null;
    render();
  }
  load(mode === "live" ? "refresh" : "snapshot");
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
      load(mode === "live" ? "refresh" : "snapshot");
      showToast(mode === "demo" ? "Sample workspace refreshed" : "Checking the market feeds");
      break;
    case "range":
      range = button.dataset.range;
      render();
      screen.querySelector(`[data-range="${range}"]`)?.focus({ preventScroll: true });
      break;
    case "asset":
      if (!market(symbol)) break;
      selected = symbol;
      remember("asset", symbol);
      range = "1D";
      if (route !== "overview") location.hash = "overview";
      else render();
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
      outcomeFilter = "all";
      location.hash = "model";
      break;
    case "all-news":
      newsFilter = selected;
      location.hash = "news";
      break;
    case "background":
      if (native) {
        const on = native.setBackground(!native.backgroundEnabled());
        render();
        showToast(on ? "Background learning enabled" : "Background learning paused");
      }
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

document.addEventListener("change", (event) => {
  const id = event.target.id;
  if (id === "model-filter") modelFilter = event.target.value;
  else if (id === "outcome-filter") outcomeFilter = event.target.value;
  else if (id === "news-filter") newsFilter = event.target.value;
  else return;
  render();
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
  window.scrollTo(0, 0);
});

window.addEventListener("signal-lab-restored", () => load("snapshot"));

document.addEventListener("visibilitychange", () => {
  if (!document.hidden && mode === "live") load("quotes", true);
});

setInterval(() => {
  if (!document.hidden && mode === "live") load("quotes", true);
}, 60_000);

syncHeader();
load(mode === "live" ? "refresh" : "snapshot");
