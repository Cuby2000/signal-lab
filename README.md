# Signal Lab

Signal Lab is a Samsung-compatible Android market research app. It covers Bitcoin, Ethereum, Solana, Apple, NVIDIA, and SPY. Live mode runs the forecasting model on the phone and uses public price and headline feeds as inputs.

## Install

Download [SignalLab.apk](dist/SignalLab.apk) onto an Android phone running Android 8 or later with an up-to-date Android System WebView. Open the APK and follow Android's prompts to install it. Open Signal Lab once to start live data and schedule background learning.

The browser preview opens in **Sample data** so the interface can be explored immediately. Switch to **Live feeds** to see current inputs. Preview learning and Android learning use separate saved records.

## Update without losing learning

Open the newer APK and choose **Update** while Signal Lab is still installed. Android retains the model weights, forecasts, and outcomes when the replacement APK has the same package ID and signing key. Each release needs a higher Android version code.

Use **Settings → Learning backup → Export** to save a JSON copy outside the app. Use **Restore** to carry that learning to a different phone or a fresh installation. Restoring replaces the current learning and forecast history with the file you select.

## Forecasts and learning

- Bitcoin, Ethereum, and Solana have 1-minute, 15-minute, 1-hour, 4-hour, 12-hour, and 24-hour horizons. The two short horizons use completed Coinbase Exchange minute candles. They refresh about every 20 seconds while the minute chart is visible and during Android training cycles. U.S. equities have one-, three-, and five-session forecasts based on regular-session closes. Forecasts require a usable reference close and an upcoming target close. [Coinbase Exchange candle documentation](https://docs.cdp.coinbase.com/api-reference/exchange-api/rest-api/products/get-product-candles)
- Each market and horizon compares the original price model, an adaptive ensemble, the recent up rate, and a 50–50 baseline. The ensemble combines fast and slow regularized logistic learners with simple baselines and adjusts their weights using prior errors. The app measures probability error on matching outcomes and gives a stronger alternative partial weight once it has enough evidence. Recent live results take precedence when enough nonoverlapping live checks are available.
- The news model learns a separate headline effect. The app tests it against the price-only result on the same settled forecasts and applies headline influence after enough independent results favor it. The **News** page shows both errors and the applied headline weight for each horizon.
- Each forecast is scored once against its exact target close. Correct and incorrect outcomes update the matching model, and recent errors inform its confidence estimates. Overlapping forecasts receive less weight in confidence calibration. Flat closes and unavailable target prices are excluded from directional accuracy. **Model** lets you review outcomes by horizon with directional accuracy, Brier score, and average estimated-close error.
- Confidence is a directional probability adjusted toward 50% using historical and observed performance. **Why?** on the forecast card shows the original signal estimate, the calibration applied when the forecast was issued, and the strongest contributing signals.
- Coinbase Exchange provides crypto trades and candles. Nasdaq provides stock quotes and regular-session bars, with delays where applicable. Yahoo Finance can extend the stock training archive when its recent overlapping closes agree with Nasdaq. Signal Lab checks publisher headlines about once a minute when live and visible. It filters Google News RSS to selected publishers such as Reuters, AP, Bloomberg, CNBC, and CoinDesk, and checks releases from the Federal Reserve, SEC, and company newsrooms. Primary policy feeds are cached for ten minutes. [Yahoo Finance historical data](https://help.yahoo.com/kb/SLN2311.html)
- Primary news feeds also cover labor and inflation releases from the Bureau of Labor Statistics, economic releases from the Bureau of Economic Analysis, policy releases from the European Central Bank, and market-relevant releases from the Bank for International Settlements. The news model learns a distinct economic release input alongside headline tone. The app records when it first captures each headline. The **News** reaction table measures observed changes after capture at 15 minutes, one hour, and 24 hours for crypto and one and five session closes for equities. [BLS RSS](https://www.bls.gov/feed/) · [ECB RSS](https://www.ecb.europa.eu/home/html/rss.en.html) · [BIS press releases](https://www.bis.org/doclist/all_pressrels.rss)
- The **Watchlist** can show stocks or crypto and sort by confidence, name, price movement, or random order. The connection indicator shows when cached data is in use.

## Train with saved history

- Use **Model → Train now** to replay the available saved history, including offline. At each cutoff, the models predict the exact future close direction, reveal the answer, then learn. Extra overlapping windows supply discounted training labels once their closes are available. Scored checks use nonoverlapping windows. Checkpoints resume from the previous cutoff, and a materially earlier archive triggers a fresh chronological pass. Historical and live scores stay separate. [Rolling-origin validation](https://otexts.com/fpptr/tscv.html) · [Adaptive online gradients](https://jmlr.org/papers/v12/duchi11a.html) · [Probability scoring](https://stat.uw.edu/research/tech-reports/strictly-proper-scoring-rules-prediction-and-estimation)
- **Live training** counts each chart window that actually updates the adaptive model, alongside scored blind trials and skipped trial starts. A single price window can train multiple horizons. Expand **Data readiness** to see the number of saved candles, last learned cutoff, and whether each horizon is caught up, missing candles, or blocked by gaps. **Sync source data** checks for more candles and **Replay saved history** rebuilds the adaptive model from the available candles while retaining issued forecasts.
- Use **Settings → Scheduled training** to choose off, about 15 minutes, or about 30 minutes. Scheduled checks replay saved data and check feeds when connected. A **Continuous training** session attempts a batch and news check about once a minute and can be stopped in Settings or from its Android notification. Android battery management, Samsung sleep settings, and foreground service time limits affect timing. Reopen Signal Lab after a force stop to resume scheduled training.
- **Model → Download data** exports historical candles as JSON. **Import data** merges a compatible file by market and candle close time. Market refreshes can backfill up to 4,800 minute and 12,000 hourly candles per crypto market and 1,800 daily closes per stock. Imported and supplemental candles feed historical replay. Live prices, headline reactions, and forecast outcomes use the primary market feeds. Full learning backups also retain the captured headline timeline.
- The data format is `{"format":"signal-lab-training","version":1,"markets":{"BTC":[[closeTimeMs,open,high,low,close,volume]]}}`. The optional `minuteMarkets` field has the same structure with minute close timestamps and supports BTC, ETH, and SOL. Existing files still import. The complete learning backup under Settings also contains the model weights, forecast ledger, and replay progress.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the local HTTP service on port 3000. The Java model in `core/` is shared between the preview and APK.

To check training checkpoints, future-price isolation, and score eligibility, compile `core/src` and `core/test` with the same JSON JAR and run `com.signallab.core.TrainingCheck` with JVM assertions enabled.
