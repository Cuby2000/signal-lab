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

## Forecast quality safeguards

- Model promotion uses paired Brier-loss differences from nonoverlapping, previously issued predictions, with exponentially weighted variance and an effective sample-size threshold. The conservative lower-bound screen is a heuristic, not a formal statistical guarantee for serially dependent markets.
- Historical promotion needs 36 eligible paired checks; live promotion takes precedence after 24 new disjoint checks. Weak or inconsistent evidence leaves the original model in control. A validated alternative is blended with the original using a bounded convex mixture.
- All resolved outcomes remain visible, but only disjoint live windows contribute to confidence and news promotion. Overlapping live training examples are discounted by horizon length. Future reference candles and invalid comparison probabilities are rejected.
- Existing backups remain readable. Historical aggregate comparison scores and resolved outcome statistics are retained; paired promotion evidence and independent live calibration must accumulate under the new rules. Historical replay of newly available data continues to produce new paired checks.
- These changes are safeguards against false confidence, not a claim of improved market returns. Compare frozen old/new models on a separate, untouched chronological archive and forward live outcomes before release. Report Brier score, log loss, calibration by probability bucket, sample counts and directional coverage for each asset and horizon against neutral and recent-up-rate controls. Do not tune thresholds on the final holdout.

## Train with saved history

- Use **Model → Train now** to replay the available saved history, including offline. At each cutoff, the models predict the exact future close direction, reveal the answer, then learn. Extra overlapping windows supply discounted training labels once their closes are available. Scored checks use nonoverlapping windows. Checkpoints resume from the previous cutoff, and a materially earlier archive triggers a fresh chronological pass. Historical and live scores stay separate. [Rolling-origin validation](https://otexts.com/fpptr/tscv.html) · [Adaptive online gradients](https://jmlr.org/papers/v12/duchi11a.html) · [Probability scoring](https://stat.uw.edu/research/tech-reports/strictly-proper-scoring-rules-prediction-and-estimation)
- **Live training** counts the chart windows that update the model, the blind trials scored, and the markets checkpointed. Under the latest blind trial, **How the model made this guess** shows the learners’ probabilities and weights, price and volume inputs, and the probability for that same example after learning. **Data readiness** shows the archive dates and recent training cutoff for each horizon.
- **Settings → Keep training** enables a foreground session that can work with the screen off. The phone saves each market as it completes and falls back to a persistent, roughly 15-minute job if Android ends the session. Signal Lab attempts to resume the full session when the app opens. The notification can stop the active session. Android and Samsung control execution timing. [Android service timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout) · [Samsung sleeping apps](https://www.samsung.com/us/support/answer/ANS10003442/)
- **Model → Download data** exports candles as JSON, and **Import data** merges candles by market and close time. Market refreshes can backfill up to 10,080 minute candles, 18,000 hourly candles, and 2,190 daily candles per crypto market, plus 2,500 daily stock closes. Coverage builds over successive checks and depends on the provider. Deep downloads use unmetered connections by default.
- The training JSON format is `{"format":"signal-lab-training","version":1,"markets":{"BTC":[[closeTimeMs,open,high,low,close,volume]]}}`. The optional `minuteMarkets` and `dailyMarkets` fields use the same row format with minute or UTC daily close timestamps for the supported cryptocurrencies.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the local HTTP service on port 3000. The Java model in `core/` is shared between the preview and APK.

To check training checkpoints, future-price isolation, and score eligibility, compile `core/src` and `core/test` with the same JSON JAR and run `com.signallab.core.TrainingCheck` with JVM assertions enabled.
