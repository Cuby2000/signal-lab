package com.signallab.core;

import org.json.JSONException;
import org.json.JSONObject;

final class NewsScore {
    int total;
    double priceError;
    double newsError;

    void add(double price, double withNews, boolean up) {
        double target = up ? 1 : 0;
        total++;
        priceError += (price - target) * (price - target);
        newsError += (withNews - target) * (withNews - target);
    }

    double influence(Horizon horizon) {
        // Callers now score only disjoint forecast windows.
        double independent = total;
        if (independent < 8) return 0;
        double improvement = (priceError - newsError) / total;
        return Math.min(0.75, Math.max(0, (improvement - 0.001) / 0.025) * independent / (independent + 12));
    }

    JSONObject json() throws JSONException {
        return new JSONObject().put("total", total).put("priceError", priceError).put("newsError", newsError);
    }

    void read(JSONObject value) {
        if (value == null) return;
        total = value.optInt("total");
        priceError = value.optDouble("priceError", 0);
        newsError = value.optDouble("newsError", 0);
    }
}
