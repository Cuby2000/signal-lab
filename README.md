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
- Each horizon has its own logistic model. Its inputs include momentum, trend, relative strength, volume pressure, trading range, and recent headline sentiment. Historical training omits headlines because their point-in-time history is unavailable. The model filters price-prediction headlines from its current news inputs.
- Each forecast is scored once against its exact target close. Correct and incorrect outcomes update the matching model, and recent errors inform its confidence estimates. Overlapping forecasts receive less weight in confidence calibration. Flat closes and unavailable target prices are excluded from directional accuracy. **Model** lets you review outcomes by horizon with directional accuracy, Brier score, and average estimated-close error.
- Confidence is a directional probability adjusted toward 50% using historical and observed performance. **Why?** on the forecast card shows the original signal estimate, the calibration applied when the forecast was issued, and the strongest contributing signals.
- Coinbase Exchange provides crypto trades and candles. Nasdaq provides stock quotes and regular-session bars, with delays where applicable. Google News RSS provides recent headlines. Live mode refreshes quotes about once a minute while the dashboard is visible.
- The **Watchlist** can show stocks or crypto and sort by confidence, name, price movement, or random order. The connection indicator shows when cached data is in use.

## Train with saved history

- Use **Model → Train now** to replay a batch from saved price and volume, even while the phone is offline. The training monitor shows the current market and horizon, batch progress, and probability error measured before replay updates. Saved candle counts, examples, and passes remain available after the batch ends. Replay leaves the live forecast accuracy and historical validation counts separate.
- Use **Settings → Scheduled training** to choose off, about 15 minutes, or about 30 minutes. Scheduled checks replay saved data and check market feeds when connected. A **Continuous training** session attempts a batch about every two minutes and can be stopped in Settings or from its Android notification. Android battery management, Samsung sleep settings, and foreground service time limits affect timing. Reopen Signal Lab after a force stop to resume scheduled training.
- **Model → Download data** exports the historical candles as JSON. **Import data** merges a compatible file by market and candle close time. The archive keeps up to 3,000 hourly candles per crypto market and 900 daily closes per stock. Imported candles are used for historical replay. Live prices and forecast outcomes use the market feeds.
- The data format is `{"format":"signal-lab-training","version":1,"markets":{"BTC":[[closeTimeMs,open,high,low,close,volume]]}}`. Use the market symbols from the watchlist. Crypto candle times are hourly closes in Unix milliseconds. Stock candle times correspond to U.S. regular-session closes. The complete learning backup under Settings also contains the model weights, forecast ledger, and replay progress.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the local HTTP service on port 3000. The Java model in `core/` is shared between the preview and APK.
