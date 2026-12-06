# Signal Lab

Signal Lab is a Samsung-compatible Android market research app. It covers Bitcoin, Ethereum, Solana, Apple, NVIDIA, and SPY. Live mode runs the forecasting model on the phone and uses public price and headline feeds as inputs.

## Install

Download [SignalLab.apk](dist/SignalLab.apk) onto an Android phone running Android 8 or later with an up-to-date Android System WebView. Open the APK and follow Android's prompts to install it. Open Signal Lab once to start live data and schedule background learning.

The browser preview opens in **Sample data** so the interface can be explored immediately. Switch to **Live feeds** to see current inputs. Preview learning and Android learning use separate saved records.

## Update without losing learning

Open the newer APK and choose **Update** while Signal Lab is still installed. Android retains the model weights, forecasts, and outcomes when the replacement APK has the same package ID and signing key. Each release needs a higher Android version code.

Use **Settings → Learning backup → Export** to save a JSON copy outside the app. Use **Restore** to carry that learning to a different phone or a fresh installation. Restoring replaces the current learning and forecast history with the file you select.

## Forecasts and learning

- Crypto forecasts predict direction from the latest completed hourly candle to the candle four hours later. Equity forecasts compare the last completed U.S. regular-session close with the next regular-session close.
- A logistic model learns initially from chronological price and volume history. Inputs include momentum, trend, relative strength, volume pressure, trading range, and recent headline sentiment. Historical training omits headlines because their point-in-time history is unavailable. The model filters price-prediction headlines from its current news inputs.
- A forecast records its reference price, target time, probability, and input values. It is scored once against the exact target close. Correct and incorrect outcomes adjust weights. Flat closes and unavailable target prices are excluded from directional accuracy. The Model page shows the history, directional accuracy, and Brier score.
- Confidence is a directional probability adjusted toward 50% using historical and observed performance. Values near 50% reflect limited evidence.
- Coinbase Exchange provides crypto trades and candles. Nasdaq provides stock quotes and regular-session bars, with delays where applicable. Google News RSS provides recent headlines. Live mode refreshes quotes about once a minute while the dashboard is visible.
- The Android app schedules checks about every 30 minutes with a network connection and stores the model and history on the device. Android battery management, Samsung sleep settings, and network availability affect timing. A force-stopped app must be opened again before Android runs its jobs.

## Build locally

With Platform 35, Build-Tools 35.0.0, JDK 17 or later, and `zip` installed, set `ANDROID_HOME` and run `scripts/build-android.sh`. The output is `dist/SignalLab.apk`. The first build in a fresh checkout creates a local signing key. To release an update from a different checkout, reuse the existing key via `SIGNAL_KEYSTORE`, `SIGNAL_KEY_ALIAS`, and `SIGNAL_KEY_PASSWORD`. Keep the signing key and learning backups in private storage outside Git.

Set `SIGNAL_PREVIOUS_APK` to an older release APK to verify that the new build uses its signing certificate.

For the preview, set `JSON_JAR` to an `org.json:json:20250517` JAR and run `scripts/preview.sh 3000`, then open the local HTTP service on port 3000. The Java model in `core/` is shared between the preview and APK.
