# Signal Lab

Signal Lab is a Samsung-compatible Android market research app. It covers Bitcoin, Ethereum, Solana, Apple, NVIDIA, and SPY. Live mode runs the forecasting model on the phone and uses public price and headline feeds as inputs.

## Install

Download [SignalLab.apk](dist/SignalLab.apk) onto an Android phone running Android 8 or later with an up-to-date Android System WebView. Open the APK and follow Android's prompts to install it. Open Signal Lab once to start live data and schedule background learning.

The browser preview opens in **Sample data** so the interface can be explored immediately. Switch to **Live feeds** to see current inputs. Preview learning and Android learning use separate saved records.

## Update without losing learning

Open the newer APK and choose **Update** while Signal Lab is still installed. Android retains the model weights, forecasts, and outcomes when the replacement APK has the same package ID and signing key. Each release needs a higher Android version code.

Use **Settings → Learning backup → Export** to save a JSON copy outside the app. Use **Restore** to carry that learning to a different phone or a fresh installation. Restoring replaces the current learning and forecast history with the file you select.

## Forecasts and learning

- The price chart offers 1-, 4-, 12-, and 24-hour forecasts for crypto and one-, three-, and five-session forecasts for U.S. equities. Targets are measured from the latest completed hourly candle or regular-session close. The shaded forecast window separates the estimate from observed prices. Direction confidence estimates the chance of finishing above or below the reference close. The separate price estimate combines that signal with typical historical moves for the selected horizon.
- Each horizon has a price-and-volume model and a candidate that also uses headline sentiment. The candidate learns from outcomes, and the app tests both versions against the same settled forecasts. News influences issued forecasts only after enough independent outcomes favor the news-aware version. The **News** page shows both models’ probability errors and how much headline influence the app applies at each horizon.
- Each forecast is scored once against its exact target close. Correct and incorrect outcomes update the matching model, and recent errors inform its confidence estimates. Overlapping forecasts receive less weight in confidence calibration. Flat closes and unavailable target prices are excluded from directional accuracy. **Model** lets you review outcomes by horizon with directional accuracy, Brier score, and average estimated-close error.
- Confidence is a directional probability adjusted toward 50% using historical and observed performance. **Why?** on the forecast card shows the original signal estimate, the calibration applied when the forecast was issued, and the strongest contributing signals.
- Coinbase Exchange provides crypto trades and candles. Nasdaq provides stock quotes and regular-session bars, with delays where applicable. Signal Lab checks publisher headlines about once a minute when live and visible. It filters Google News RSS to selected publishers such as Reuters, AP, Bloomberg, CNBC, and CoinDesk, and checks releases from the Federal Reserve, SEC, and company newsrooms. Primary policy feeds are cached for ten minutes. Publishers control when material reaches their feeds.
- The app records the first time it captures a headline. The **News** reaction table measures observed close-to-close changes after capture at one hour and 24 hours for crypto and one and five regular closes for equities. Each horizon’s paired error comparison is measured separately. Some older price history has no captured headline records.
- The **Watchlist** can show stocks or crypto and sort by confidence, name, price movement, or random order. The connection indicator shows when cached data is in use.

## Train with saved history

- Use **Model → Train now** to replay a batch from saved history, even while the phone is offline. A chronological learner starts with earlier examples, guesses from the candle prefix and headlines already captured at the cutoff, then sees the target close and updates. The next trial starts after that revealed close. The monitor shows the latest input chart, guess, revealed close, and measured replay error. Technical features are shared across horizons to avoid recalculating the same candle window.
- Use **Settings → Scheduled training** to choose off, about 15 minutes, or about 30 minutes. Scheduled checks replay saved data and check feeds when connected. A **Continuous training** session attempts a batch and news check about once a minute and can be stopped in Settings or from its Android notification. Android battery management, Samsung sleep settings, and foreground service time limits affect timing. Reopen Signal Lab after a force stop to resume scheduled training.
- **Model → Download data** exports historical candles as JSON. **Import data** merges a compatible file by market and candle close time. Market refreshes gradually backfill up to 3,000 hourly candles per crypto market and 900 daily closes per stock. Imported candles are used for historical replay. Live prices, headline reaction measurements, and forecast outcomes use the market feeds. Full learning backups also retain the captured headline timeline.
- The data format is `{"format":"signal-lab-training","version":1,"markets":{"BTC":[[closeTimeMs,open,high,low,close,volume]]}}`. Use the market symbols from the watchlist. Crypto candle times are hourly closes in Unix milliseconds. Stock candle times correspond to U.S. regular-session closes. The complete learning backup under Settings also contains the model weights, forecast ledger, and replay progress.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the local HTTP service on port 3000. The Java model in `core/` is shared between the preview and APK.
