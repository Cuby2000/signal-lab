# Signal Lab

Signal Lab is a Samsung-compatible Android market research app. It covers ten cryptocurrencies and ten U.S. stocks and ETFs. Live mode downloads public price and headline feeds, then calculates and trains its forecasts on the phone.

## Install

Download [SignalLab.apk](dist/SignalLab.apk) onto an Android phone running Android 8 or later with an up-to-date Android System WebView. Open the APK and follow Android's prompts to install it. Open Signal Lab once to start live data and schedule background learning.

The browser preview opens in **Sample data** so the interface can be explored immediately. Switch to **Live feeds** to see current inputs. Preview learning and Android learning use separate saved records.

## Update without losing learning

Open the newer APK and choose **Update** while Signal Lab is still installed. Android retains the model weights, forecasts, and outcomes when the replacement APK has the same package ID and signing key. Each release needs a higher Android version code.

Use **Settings → Learning backup → Export** to save a compressed backup outside the app. Use **Restore** to carry that learning to a different phone or a fresh installation. Earlier JSON backups are supported.

## Forecasts and learning

- Crypto covers BTC, ETH, SOL, XRP, DOGE, ADA, LINK, AVAX, LTC, and BCH. It has 1-, 5-, 15-, and 30-minute horizons, 1-, 4-, 12-, and 24-hour horizons, and 3-, 7-, and 30-day horizons. The minute feed is checked about every 20 seconds during an active session. Forecasts use completed candles from the matching time resolution. [Coinbase Exchange candles](https://docs.cdp.coinbase.com/api-reference/exchange-api/rest-api/products/get-product-candles)
- U.S. markets include AAPL, NVDA, SPY, MSFT, GOOGL, AMZN, META, TSLA, AMD, and QQQ. They have 1-, 3-, 5-, 10-, 20-, and 60-session forecasts. A forecast appears when the corresponding model has enough history and a regular-session close to use as a reference. [Nasdaq historical data](https://www.nasdaq.com/market-activity/quotes/historical)
- Each market and horizon compares the original price model, an adaptive ensemble, the recent up rate, and a 50–50 baseline. The ensemble combines fast and slow regularized logistic learners with simple baselines and adjusts their weights using prior errors. The app measures probability error on matching outcomes and gives a stronger alternative partial weight once it has enough evidence. Recent live results take precedence when enough nonoverlapping live checks are available.
- The news model learns a separate headline effect. The app tests it against the price-only result on the same settled forecasts and applies headline influence after enough independent results favor it. The **News** page shows both errors and the applied headline weight for each horizon.
- Each forecast is scored once against its exact target close. Correct and incorrect outcomes update the matching model, and recent errors inform its confidence estimates. Overlapping forecasts receive less weight in confidence calibration. Flat closes and unavailable target prices are excluded from directional accuracy. **Model** lets you review outcomes by horizon with directional accuracy, Brier score, and average estimated-close error.
- Confidence is a directional probability adjusted toward 50% using historical and observed performance. **Why?** on the forecast card shows the original signal estimate, the calibration applied when the forecast was issued, and the strongest contributing signals.
- Coinbase Exchange provides crypto trades and candles. Nasdaq provides stock quotes and regular-session bars, with delays where applicable. Yahoo Finance can extend the stock training archive when its recent overlapping closes agree with Nasdaq. Signal Lab checks publisher headlines about once a minute when live and visible. It filters Google News RSS to selected publishers such as Reuters, AP, Bloomberg, CNBC, and CoinDesk, and checks releases from the Federal Reserve, SEC, and company newsrooms. Primary policy feeds are cached for ten minutes. [Yahoo Finance historical data](https://help.yahoo.com/kb/SLN2311.html)
- Primary news feeds also cover labor and inflation releases from the Bureau of Labor Statistics, economic releases from the Bureau of Economic Analysis, policy releases from the European Central Bank, and market-relevant releases from the Bank for International Settlements. The news model learns a distinct economic release input alongside headline tone. The app records when it first captures each headline. The **News** reaction table measures observed changes after capture at 15 minutes, one hour, and 24 hours for crypto and one and five session closes for equities. [BLS RSS](https://www.bls.gov/feed/) · [ECB RSS](https://www.ecb.europa.eu/home/html/rss.en.html) · [BIS press releases](https://www.bis.org/doclist/all_pressrels.rss)
- The **Watchlist** can show stocks or crypto and sort by confidence, name, price movement, or random order. The connection indicator shows when cached data is in use.

## Train with saved history

- Use **Model → Train now** to replay the available saved history, including offline. At each cutoff, the models predict the exact future close direction, reveal the answer, then learn. Extra overlapping windows supply discounted training labels once their closes are available. Scored checks use nonoverlapping windows. Checkpoints resume from the previous cutoff, and a materially earlier archive triggers a fresh chronological pass. Historical and live scores stay separate. [Rolling-origin validation](https://otexts.com/fpptr/tscv.html) · [Adaptive online gradients](https://jmlr.org/papers/v12/duchi11a.html) · [Probability scoring](https://stat.uw.edu/research/tech-reports/strictly-proper-scoring-rules-prediction-and-estimation)
- **Live training** counts the chart windows that update the model, the blind trials scored, and the markets checkpointed. Under the latest blind trial, **How the model made this guess** shows the learners’ probabilities and weights, price and volume inputs, and the probability for that same example after learning. **Data readiness** shows the archive dates and recent training cutoff for each horizon.
- **Settings → Keep training** enables a foreground session that can work with the screen off. The phone saves each market as it completes and falls back to a persistent, roughly 15-minute job if Android ends the session. Signal Lab attempts to resume the full session when the app opens. The notification can stop the active session. Android and Samsung control execution timing. [Android service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout) · [Samsung sleeping apps](https://www.samsung.com/us/support/answer/ANS10003442/)
- **Model → Download data** exports candles as JSON, and **Import data** merges candles by market and close time. Market refreshes can backfill up to 10,080 minute candles, 18,000 hourly candles, and 2,190 daily candles per crypto market, plus 2,500 daily stock closes. Coverage builds over successive checks and depends on the provider. Deep downloads use unmetered connections by default.
- The training JSON format is `{"format":"signal-lab-training","version":1,"markets":{"BTC":[[closeTimeMs,open,high,low,close,volume]]}}`. The optional `minuteMarkets` and `dailyMarkets` fields use the same row format with minute or UTC daily close timestamps for the supported cryptocurrencies.

## Signal Lab 1.8 reliability upgrade

- The adaptive ensemble now uses nine trend/relative-volatility regimes and gradually blends regime-specific historical errors into global weights. Recent volatility and relative volume enter the adaptive learners; older model weights are padded on restore.
- Rebuilt models remain separate from the incumbent until at least 36 paired, nonoverlapping forward checks beyond the incumbent's training cutoff show a Brier improvement of at least 0.002. These are sequential predict-before-learn checks, not a permanently held-out dataset. Normal incremental learning is unchanged.
- Coinbase bid/ask spread and 24-hour volume are captured. Kraken supplies an independently captured best bid/ask midpoint and best-level volume imbalance, with a two-minute cache. Missing or stale secondary data does not replace Coinbase candles or create synthetic history. The chart shows spread, divergence, and imbalance as diagnostics, not trained predictors.
- Completed Coinbase candles must align with their interval and have valid OHLC bounds. Hourly backfill now attempts even a single missing interval.

## Signal Lab 1.9

- **Paper** starts with $100 in virtual cash. It opens a position when a qualified forecast has enough estimated edge to cover costs and a fresh price arrives after issuance. Crypto and stock commissions, bid/ask spread, and slippage affect the virtual fills. Shorts use full collateral. Each position uses at most 18% of equity, with at most five positions and one per market. The chart compares the account with starting cash and a Bitcoin reference. The ledger is saved across sessions and updates.
- **Settings → Keep training** runs the paper account and forecast training with the phone screen off when Android permits the foreground service. The existing scheduled fallback checks both when Android grants background execution. The paper account waits when fresh prices are unavailable. [Android foreground-service limits](https://developer.android.com/develop/background-work/services/fgs/timeout)
- The adaptive ensemble includes trend, range reversal, and cross-market specialists. Their weights respond to recent matched outcomes and the current regime. Altcoins use strictly earlier Bitcoin closes, technology and other U.S. markets use strictly earlier QQQ closes, and BTC and QQQ use ETH and SPY as their comparison feeds. The cross-market specialist drops out when a recent matching source window is missing.
- Directional calls need a qualifying threshold chosen on earlier calls and checked on a later block. A price-and-volume anomaly can also trigger an abstention. The shaded 80% estimate uses quantiles of prior forecast errors. **Model → Validation** shows realized coverage, reliability by probability, recent Brier error, and a frozen test whose later outcomes never update its test model.
- **Model → Live training** lets you follow the latest trial or inspect a completed one. The trial shows specialist votes and weights, the observed result, and the probability after the model learned from that example. Optional **Forecast notifications** appear for qualified signals of 60% confidence or higher, at most once per hour.
- Updates to the regular Android package retain saved data. The separately installed **1.8 Preview** uses another package ID. Transfer its learning through **Settings → Learning backup** before restoring it in 1.9.

## Signal Lab 2.0

- A separate return model learns the size of a move from completed, fillable chart windows. Trade labels use the first eligible archived price after issuance and the target close. Commissions, spread, and modeled slippage affect both the training labels and the paper account. The model uses price, volume, earlier cross-market data, and headlines available at the reference time.
- **Model → Validation** reports mean absolute return error against a flat-price baseline, observed range coverage, and separate live price errors. The main chart uses the learned price estimate when it has held up against the baseline. The current model learns from newly settled windows. When two fresh evaluation blocks accumulate, qualification and verification can run again with no reuse of the last test period.
- Automatic paper entries require an earlier qualification block and a separate later portfolio test. The portfolio test applies position limits and costs to orders that qualified before that period. New entries require at least 16 completed paper test trades and a balance above cash and the applicable SPY or BTC buy-and-hold benchmark. A frozen model supplies the paper orders. The **Paper** tab shows the dates, balances, order counts, and drawdown for the historical test.
- The one-minute directional forecast is available. Minute candles cannot verify an entry between the issue and close of a one-minute trade. That horizon requires finer data before the simulator can qualify it. Long periods or sparse feeds may need more saved history.
- Existing forecasts, training archives and paper balances survive an update signed with the same key. The learning backup also includes the fitted return model and its test results. [Rolling-origin evaluation](https://otexts.com/fpp3/tscv.html)

## Signal Lab 2.1

- **Paper → Forward test** watches new live return forecasts as they are issued. It freezes the original estimate and a five-candle momentum forecast, then scores both against the same target close alongside a flat-price baseline. It tests nonoverlapping windows per market and horizon and reports missing closes and missing entry prices.
- Two independent virtual books compare Signal Lab and momentum against $100 in cash. They use the same fresh observed prices, costs, risk limits and uncertainty margin. Each book shows balance, realized profit or loss after costs, closed trades, and drawdown. The test runs during normal foreground and background market updates, including while regular paper entries are paused or pending qualification.
- Forward results, pending forecasts, captured prices and virtual positions persist across app restarts and in-place updates. The dashboard starts fresh on first use in 2.1 and collects evidence from subsequent live forecasts.

## Signal Lab 2.1.1

- The Watchlist shows the model's directional odds when it withholds a directional call. Confidence sorting uses the odds from every active forecast.
- **Model → Validation** distinguishes a horizon that needs more evidence from one whose results have failed to qualify a confidence threshold. **Live training** separates the latest check from cumulative replay activity.

## Signal Lab 2.2

- The adaptive specialists now learn from completed live forecasts. The app keeps their issued probabilities, scores them before learning from the close, and saves the live learner separately from historical replay checkpoints. Retained forecasts with outcomes beyond the historical model's training cutoff can supply initial lessons.
- **Model → Validation → Learning from live outcomes** shows lessons used, the change in the adaptive odds for the latest lesson, and matched Brier scores. The live-trained combination contributes to displayed odds after it beats the incumbent and 50–50 odds on enough separate live windows.
- The original directional learner discounts overlapping windows. A one-hour return lesson can wait for a late minute entry candle instead of losing the window.

## Signal Lab 2.3

- The Watchlist combines search, pinned markets, and forecast status filters. Overview shows the nearest forecast deadlines for pins and the selected market's quote, candle, and headline timestamps.
- **Model → Saved forecasts** keeps the original forecast and a private note on this device. Outcomes update from the retained forecast history. **Guess the close** uses cached prices to run a historical chart challenge and keep a local streak.
- **Paper → Paper trading recap** filters the latest 35 closed trades by market, direction, and result, then exports the matching rows as a spreadsheet-ready CSV.
- Pins, filters, bookmarks, and practice scores stay in the app's local workspace across in-place updates. Sample and live bookmarks and practice scores have separate records.

## Signal Lab 2.3.1

- Sample forecasts now score earlier generated outcomes before qualifying a directional call. The overview shows the model's odds and the call decision separately and explains a withheld call using the evidence recorded at issuance.
- Live forecasts continue to use their own validation evidence. Sample forecasts and their results stay in Sample data mode.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the loopback HTTP service at `http://127.0.0.1:3000`. The Java model in `core/` is shared between the preview and APK.

To check training checkpoints, future-price isolation, and score eligibility, compile `core/src` and `core/test` with the same JSON JAR and run `com.signallab.core.TrainingCheck` with JVM assertions enabled.
